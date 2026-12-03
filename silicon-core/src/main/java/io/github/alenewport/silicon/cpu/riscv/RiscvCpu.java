package io.github.alenewport.silicon.cpu.riscv;

import static io.github.alenewport.silicon.cpu.riscv.Csr.*;

import io.github.alenewport.silicon.machine.Cpu;
import io.github.alenewport.silicon.machine.ExecutionListener;
import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.MemoryAccessException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * A single RISC-V hart: RV32/RV64 IMA + Zicsr + Zifencei with M, S and U modes and Sv32/Sv39.
 * Functional, instruction-level model; see {@code docs/riscv.md} for the cycle model and
 * documented implementation choices.
 *
 * <p>On RV32 registers and CSRs are kept sign-extended from bit 31 so that most 64-bit Java
 * arithmetic yields the right low 32 bits; addresses and the pc are zero-extended with {@code mask}.
 * The CPU never ticks devices: the integrator (e.g. {@link RiscvMachine}) advances the bus by the
 * cycles each {@link #step()} consumed.
 */
public final class RiscvCpu implements Cpu, Stateful {
    public static final int DEFAULT_TLB_ENTRIES = 64;

    /**
     * A trap entry or an MRET/SRET. For entries {@code cause} is the exception or interrupt code and
     * {@code epc} the saved pc; for returns {@code cause} is -1 and {@code epc} the address of the
     * xRET instruction. {@code target} is the pc execution continues at.
     */
    public record TrapEvent(boolean interrupt, int cause, long epc, long tval, int fromPriv, int toPriv, long target) { }

    /** Notified of every trap entry and return, for trap traces and debuggers. */
    @FunctionalInterface
    public interface TrapListener {
        void trap(TrapEvent e);
    }

    /** Notified of every data access that reached the bus (not fetches or page-table walks), by physical address. */
    @FunctionalInterface
    public interface MemoryObserver {
        void access(long physicalAddress, int size, boolean write);
    }

    /** Cycle model: every step costs 1, plus these extras. */
    static final int MEM_EXTRA = 1, AMO_EXTRA = 2, MUL_EXTRA = 2, DIV_EXTRA = 32;

    private static final String[] ABI = {"zero", "ra", "sp", "gp", "tp", "t0", "t1", "t2", "s0", "s1", "a0", "a1", "a2", "a3",
            "a4", "a5", "a6", "a7", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9", "s10", "s11", "t3", "t4", "t5", "t6"};
    private static final int[] INTERRUPT_PRIORITY = {Cause.MACHINE_EXTERNAL, Cause.MACHINE_SOFTWARE, Cause.MACHINE_TIMER,
            Cause.SUPERVISOR_EXTERNAL, Cause.SUPERVISOR_SOFTWARE, Cause.SUPERVISOR_TIMER};

    private static final long MSTATUS_WRITABLE = SIE_BIT | MIE_BIT | SPIE | MPIE | SPP | MPP | MPRV | SUM | MXR | TVM | TW | TSR;
    private static final long SSTATUS_WRITABLE = SIE_BIT | SPIE | SPP | SUM | MXR;
    private static final long SSTATUS_VISIBLE = SSTATUS_WRITABLE | UXL;
    private static final long MEDELEG_WRITABLE = 0xB3FF; // causes 0-9, 12, 13, 15 (never ecall-from-M)
    private static final long DELEGABLE_INTERRUPTS = SSIP | STIP | SEIP;
    private static final long MIE_WRITABLE = SSIP | MSIP | STIP | MTIP | SEIP | MEIP;

    private final int xlen;
    private final boolean rv32;
    private final long mask;     // XLEN bits set
    private final int shiftMask; // XLEN - 1
    private final long interruptBit;
    private final Bus bus;
    private final Mmu mmu;
    private LongSupplier timeSource;
    private ExecutionListener[] listeners = new ExecutionListener[0];
    private TrapListener trapListener;
    private MemoryObserver memoryObserver;

    private final long[] x = new long[32];
    private long pc;
    private int priv;
    private long cycles, instret;
    private boolean halted, waiting;
    private int cost;
    private long memAddr;
    private int memSize;
    private boolean memWrite;
    private boolean reservationValid;
    private long reservationAddr;
    private int hartId;

    // CSR state.
    private long mstatus, medeleg, mideleg, mie, mtvec, mscratch, mepc, mcause, mtval;
    private long stvec, sscratch, sepc, scause, stval, satp;
    private long mcounteren, scounteren;
    private long cycleOffset, instretOffset;
    private long mip;              // effective pending bits, including hardware lines
    private boolean seipSoftware, seipExternal;

    public RiscvCpu(int xlen, Bus bus) { this(xlen, bus, DEFAULT_TLB_ENTRIES); }

    public RiscvCpu(int xlen, Bus bus, int tlbEntries) {
        if (xlen != 32 && xlen != 64) throw new IllegalArgumentException("XLEN must be 32 or 64");
        this.xlen = xlen;
        this.rv32 = xlen == 32;
        this.mask = rv32 ? 0xFFFF_FFFFL : -1L;
        this.shiftMask = xlen - 1;
        this.interruptBit = rv32 ? 0x8000_0000L : Long.MIN_VALUE;
        this.bus = bus;
        this.mmu = new Mmu(bus, rv32, tlbEntries);
        this.timeSource = () -> cycles;
        reset(0);
    }

    // ---- Cpu contract ----

    @Override public String isa() { return "rv" + xlen + "ima_zicsr_zifencei"; }
    @Override public int xlen() { return xlen; }
    @Override public long pc() { return pc; }
    @Override public void setPc(long pc) { this.pc = pc & mask; }
    @Override public long cycles() { return cycles; }
    @Override public long instret() { return instret; }

    /** True after {@link #halt()} (e.g. power-off through the syscon device). WFI is reported separately. */
    @Override public boolean isHalted() { return halted; }

    @Override
    public List<Register> registers() {
        List<Register> regs = new ArrayList<>(34);
        for (int i = 0; i < 32; i++) regs.add(new Register(ABI[i], x[i] & mask, xlen));
        regs.add(new Register("pc", pc, xlen));
        regs.add(new Register("priv", priv, 2));
        return regs;
    }

    @Override
    public void reset(long pc) {
        Arrays.fill(x, 0);
        this.pc = pc & mask;
        priv = PRV_M;
        cycles = instret = 0;
        halted = waiting = false;
        reservationValid = false;
        mstatus = rv32 ? 0 : (2L << 32) | (2L << 34); // UXL = SXL = 64-bit
        medeleg = mideleg = mie = mtvec = mscratch = mepc = mcause = mtval = 0;
        stvec = sscratch = sepc = scause = stval = satp = 0;
        mcounteren = scounteren = cycleOffset = instretOffset = 0;
        mip &= MTIP | MSIP | MEIP; // interrupt wires keep their level across a CPU reset
        seipSoftware = false;
        updateSeip();
        mmu.setRoot(false, 0);
        mmu.hits = mmu.misses = 0;
    }

    @Override
    public synchronized void addListener(ExecutionListener l) {
        listeners = Arrays.copyOf(listeners, listeners.length + 1);
        listeners[listeners.length - 1] = l;
    }

    @Override
    public synchronized void removeListener(ExecutionListener l) {
        List<ExecutionListener> list = new ArrayList<>(Arrays.asList(listeners));
        list.remove(l);
        listeners = list.toArray(new ExecutionListener[0]);
    }

    // ---- integration API ----

    public long reg(int i) { return x[i] & mask; }

    public void setReg(int i, long value) { if (i != 0) x[i] = rv32 ? (int) value : value; }

    /** Current privilege level ({@link Csr#PRV_U}, {@link Csr#PRV_S} or {@link Csr#PRV_M}). */
    public int privilege() { return priv; }

    public void halt() { halted = true; }

    /** True while stalled in WFI with no enabled interrupt pending. */
    public boolean isWaitingForInterrupt() { return waiting; }

    /** Consumes {@code n} idle cycles while waiting in WFI (used to fast-forward to the next timer event). */
    public void advanceIdle(long n) {
        if (!waiting) throw new IllegalStateException("not waiting for an interrupt");
        cycles += n;
    }

    /** Source of the {@code time} CSR; defaults to the cycle counter. {@link RiscvMachine} wires the CLINT's mtime. */
    public void setTimeSource(LongSupplier source) { timeSource = source; }

    public void setMachineTimerInterrupt(boolean level) { mip = level ? mip | MTIP : mip & ~MTIP; }

    public void setMachineSoftwareInterrupt(boolean level) { mip = level ? mip | MSIP : mip & ~MSIP; }

    /** External interrupt lines, intended to be driven by a PLIC. */
    public void setExternalInterrupt(boolean machine, boolean supervisor) {
        mip = machine ? mip | MEIP : mip & ~MEIP;
        seipExternal = supervisor;
        updateSeip();
    }

    /** The value mhartid reads (0 unless a multi-hart machine numbers its harts); configuration, not state. */
    public void setHartId(int id) { hartId = id; }

    public int hartId() { return hartId; }

    /**
     * Tells this hart that another agent stored to {@code [pa, pa + size)}. A store touching the
     * aligned 8-byte reservation granule of an outstanding LR invalidates it, so the matching SC fails.
     */
    public void snoopStore(long pa, int size) {
        long granule = reservationAddr & ~7L;
        if (reservationValid && Long.compareUnsigned(pa, granule + 8) < 0 && Long.compareUnsigned(granule, pa + size) < 0)
            reservationValid = false;
    }

    /** Sets the single trap listener (null removes it). */
    public void setTrapListener(TrapListener l) { trapListener = l; }

    /** Sets the single data-access observer (null removes it). An AMO reports a read and then a write. */
    public void setMemoryObserver(MemoryObserver o) { memoryObserver = o; }

    public long tlbHits() { return mmu.hits; }
    public long tlbMisses() { return mmu.misses; }
    public int tlbEntries() { return mmu.tlbEntries(); }

    /** Debugger read of a CSR without privilege checks; throws IllegalArgumentException for unknown CSRs. */
    public long readCsr(int addr) {
        try {
            return csrRead(addr) & mask;
        } catch (Trap t) {
            throw new IllegalArgumentException("no CSR 0x" + Integer.toHexString(addr));
        }
    }

    /** Debugger write of a CSR without privilege checks (WARL rules still apply). */
    public void writeCsr(int addr, long value) {
        readCsr(addr); // existence check
        csrWrite(addr, rv32 ? (int) value : value);
    }

    // ---- snapshots ----

    private record CpuState(int xlen, long[] x, long[] csrs, long pc, int priv, long cycles, long instret, boolean halted, boolean waiting,
                            boolean reservationValid, long reservationAddr, boolean seipSoftware, boolean seipExternal,
                            Mmu.Saved mmu) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 64 + 8L * (x.length + csrs.length) + 18L * mmu.tagVpn().length; }
    }

    /** Registers, pc, privilege, every CSR, the LR reservation, counters and the TLB. Listeners and the time source are wiring, not state. */
    @Override
    public State saveState(State previous) {
        long[] csrs = {mstatus, medeleg, mideleg, mie, mtvec, mscratch, mepc, mcause, mtval, stvec, sscratch, sepc, scause, stval, satp,
                mcounteren, scounteren, cycleOffset, instretOffset, mip};
        return new CpuState(xlen, x.clone(), csrs, pc, priv, cycles, instret, halted, waiting, reservationValid, reservationAddr,
                seipSoftware, seipExternal, mmu.save());
    }

    @Override
    public void restoreState(State state) {
        CpuState s = Stateful.cast(state, CpuState.class);
        if (s.xlen != xlen) throw new IllegalArgumentException("state is for an RV" + s.xlen + " hart");
        System.arraycopy(s.x, 0, x, 0, 32);
        long[] c = s.csrs;
        mstatus = c[0]; medeleg = c[1]; mideleg = c[2]; mie = c[3]; mtvec = c[4]; mscratch = c[5]; mepc = c[6]; mcause = c[7];
        mtval = c[8]; stvec = c[9]; sscratch = c[10]; sepc = c[11]; scause = c[12]; stval = c[13]; satp = c[14];
        mcounteren = c[15]; scounteren = c[16]; cycleOffset = c[17]; instretOffset = c[18]; mip = c[19];
        pc = s.pc;
        priv = s.priv;
        cycles = s.cycles;
        instret = s.instret;
        halted = s.halted;
        waiting = s.waiting;
        reservationValid = s.reservationValid;
        reservationAddr = s.reservationAddr;
        seipSoftware = s.seipSoftware;
        seipExternal = s.seipExternal;
        mmu.restore(s.mmu);
    }

    // ---- execution ----

    @Override
    public void step() {
        if (halted) return;
        long pending = mip & mie;
        if (waiting) {
            if (pending == 0) {
                cycles++;
                return;
            }
            waiting = false; // any enabled-in-mie pending interrupt wakes WFI, even if globally disabled
        }
        if (pending != 0 && takeInterrupt(pending)) {
            cycles++;
            return;
        }
        long startPc = pc;
        cost = 1;
        memSize = 0;
        int inst = 0;
        try {
            inst = fetch();
            execute(inst);
            instret++;
            cycles += cost;
        } catch (Trap t) {
            cycles++;
            enterTrap(t.cause, false, t.tval, startPc);
            return;
        }
        ExecutionListener[] ls = listeners;
        if (ls.length != 0) {
            var r = new ExecutionListener.Retired(startPc, inst & 0xFFFF_FFFFL, pc, memSize == 0 ? -1 : memAddr, memSize, memWrite);
            for (ExecutionListener l : ls) l.retired(r);
        }
    }

    private int fetch() {
        if ((pc & 3) != 0) throw new Trap(Cause.INSTRUCTION_MISALIGNED, pc);
        long pa = mmu.enabled() && priv != PRV_M ? mmu.translate(pc, Mmu.FETCH, priv, false, false) : pc;
        try {
            return (int) bus.load(pa, 4);
        } catch (MemoryAccessException e) {
            throw new Trap(Cause.INSTRUCTION_ACCESS_FAULT, pc);
        }
    }

    private void set(int rd, long v) { if (rd != 0) x[rd] = rv32 ? (int) v : v; }

    private Trap illegal(int inst) { return new Trap(Cause.ILLEGAL_INSTRUCTION, inst & 0xFFFF_FFFFL); }

    private long jumpTarget(long target) {
        target &= mask;
        if ((target & 3) != 0) throw new Trap(Cause.INSTRUCTION_MISALIGNED, target);
        return target;
    }

    private void execute(int inst) {
        int opcode = inst & 0x7F, rd = (inst >>> 7) & 31, f3 = (inst >>> 12) & 7, rs1 = (inst >>> 15) & 31, rs2 = (inst >>> 20) & 31;
        int f7 = inst >>> 25;
        long next = (pc + 4) & mask;
        switch (opcode) {
            case 0x37 -> set(rd, inst & 0xFFFF_F000); // LUI
            case 0x17 -> set(rd, pc + (inst & 0xFFFF_F000)); // AUIPC
            case 0x6F -> { // JAL
                int imm = ((inst >> 31) << 20) | (((inst >>> 12) & 0xFF) << 12) | (((inst >>> 20) & 1) << 11) | (((inst >>> 21) & 0x3FF) << 1);
                long t = jumpTarget(pc + imm);
                set(rd, next);
                next = t;
            }
            case 0x67 -> { // JALR
                if (f3 != 0) throw illegal(inst);
                long t = jumpTarget((x[rs1] + (inst >> 20)) & ~1L);
                set(rd, next);
                next = t;
            }
            case 0x63 -> { // branches
                long a = x[rs1], b = x[rs2];
                boolean taken = switch (f3) {
                    case 0 -> a == b;
                    case 1 -> a != b;
                    case 4 -> a < b;
                    case 5 -> a >= b;
                    case 6 -> Long.compareUnsigned(a, b) < 0;
                    case 7 -> Long.compareUnsigned(a, b) >= 0;
                    default -> throw illegal(inst);
                };
                if (taken) {
                    int imm = ((inst >> 31) << 12) | (((inst >>> 7) & 1) << 11) | (((inst >>> 25) & 0x3F) << 5) | (((inst >>> 8) & 0xF) << 1);
                    next = jumpTarget(pc + imm);
                }
            }
            case 0x03 -> load(inst, rd, f3, (x[rs1] + (inst >> 20)) & mask);
            case 0x23 -> store(inst, f3, (x[rs1] + (((inst >> 25) << 5) | rd)) & mask, x[rs2]);
            case 0x13 -> set(rd, opImm(inst, f3, x[rs1]));
            case 0x33 -> set(rd, op(inst, f3, f7, x[rs1], x[rs2]));
            case 0x1B -> { if (rv32) throw illegal(inst); set(rd, opImm32(inst, f3, f7, (int) x[rs1])); }
            case 0x3B -> { if (rv32) throw illegal(inst); set(rd, op32(inst, f3, f7, (int) x[rs1], (int) x[rs2])); }
            case 0x0F -> {
                // FENCE orders nothing on a single in-order hart. FENCE.I is also a no-op because every
                // fetch reads memory (no decoded-instruction cache), so code is always coherent with stores.
                if (f3 > 1) throw illegal(inst);
            }
            case 0x2F -> atomic(inst, rd, f3, rs1, rs2);
            case 0x73 -> next = system(inst, rd, f3, rs1, rs2, f7, next);
            default -> throw illegal(inst);
        }
        pc = next;
    }

    private long opImm(int inst, int f3, long a) {
        int imm = inst >> 20;
        int sh = imm & shiftMask;
        int shiftHigh = rv32 ? inst >>> 25 : inst >>> 26; // bits above the shamt field
        int sraHigh = rv32 ? 0x20 : 0x10;
        return switch (f3) {
            case 0 -> a + imm;
            case 1 -> { if (shiftHigh != 0) throw illegal(inst); yield a << sh; }
            case 2 -> a < imm ? 1 : 0;
            case 3 -> Long.compareUnsigned(a, imm) < 0 ? 1 : 0;
            case 4 -> a ^ imm;
            case 5 -> {
                if (shiftHigh == 0) yield (a & mask) >>> sh;
                if (shiftHigh == sraHigh) yield a >> sh;
                throw illegal(inst);
            }
            case 6 -> a | imm;
            default -> a & imm;
        };
    }

    private long op(int inst, int f3, int f7, long a, long b) {
        int sh = (int) b & shiftMask;
        if (f7 == 0) return switch (f3) {
            case 0 -> a + b;
            case 1 -> a << sh;
            case 2 -> a < b ? 1 : 0;
            case 3 -> Long.compareUnsigned(a, b) < 0 ? 1 : 0;
            case 4 -> a ^ b;
            case 5 -> (a & mask) >>> sh;
            case 6 -> a | b;
            default -> a & b;
        };
        if (f7 == 0x20) {
            if (f3 == 0) return a - b;
            if (f3 == 5) return a >> sh;
            throw illegal(inst);
        }
        if (f7 != 1) throw illegal(inst);
        if (f3 < 4) {
            cost += MUL_EXTRA;
            if (rv32) return switch (f3) {
                case 0 -> a * b;
                case 1 -> (a * b) >> 32;
                case 2 -> (a * (b & mask)) >> 32;
                default -> ((a & mask) * (b & mask)) >>> 32;
            };
            return switch (f3) {
                case 0 -> a * b;
                case 1 -> Math.multiplyHigh(a, b);
                case 2 -> Math.multiplyHigh(a, b) + ((b >> 63) & a); // b is unsigned: add a * 2^64 back when b < 0
                default -> Math.unsignedMultiplyHigh(a, b);
            };
        }
        // Registers are canonical (sign-extended on RV32), so 64-bit signed division also gives the RV32
        // results, including MIN / -1 = MIN and MIN % -1 = 0. Division by zero never throws.
        cost += DIV_EXTRA;
        return switch (f3) {
            case 4 -> b == 0 ? -1 : a / b;
            case 5 -> b == 0 ? -1 : Long.divideUnsigned(a & mask, b & mask);
            case 6 -> b == 0 ? a : a % b;
            default -> b == 0 ? a : Long.remainderUnsigned(a & mask, b & mask);
        };
    }

    private long opImm32(int inst, int f3, int f7, int a) {
        int sh = (inst >>> 20) & 31;
        return switch (f3) {
            case 0 -> a + (inst >> 20);
            case 1 -> { if (f7 != 0) throw illegal(inst); yield a << sh; }
            case 5 -> {
                if (f7 == 0) yield a >>> sh;
                if (f7 == 0x20) yield a >> sh;
                throw illegal(inst);
            }
            default -> throw illegal(inst);
        };
    }

    private long op32(int inst, int f3, int f7, int a, int b) {
        int sh = b & 31;
        if (f7 == 0) return switch (f3) {
            case 0 -> a + b;
            case 1 -> a << sh;
            case 5 -> a >>> sh;
            default -> throw illegal(inst);
        };
        if (f7 == 0x20) {
            if (f3 == 0) return a - b;
            if (f3 == 5) return a >> sh;
            throw illegal(inst);
        }
        if (f7 != 1 || (f3 != 0 && f3 < 4)) throw illegal(inst);
        if (f3 == 0) {
            cost += MUL_EXTRA;
            return (long) (a * b); // MULW: 32-bit wrap-around, then sign-extend
        }
        cost += DIV_EXTRA;
        return switch (f3) {
            case 4 -> b == 0 ? -1 : a / b;
            case 5 -> b == 0 ? -1 : Integer.divideUnsigned(a, b);
            case 6 -> b == 0 ? a : a % b;
            default -> b == 0 ? a : Integer.remainderUnsigned(a, b);
        };
    }

    // ---- memory ----

    private int dataPriv() { return priv == PRV_M && (mstatus & MPRV) != 0 ? (int) ((mstatus & MPP) >>> MPP_SHIFT) : priv; }

    private long translateData(long va, int access) {
        int p = dataPriv();
        if (!mmu.enabled() || p == PRV_M) return va;
        return mmu.translate(va, access, p, (mstatus & SUM) != 0, (mstatus & MXR) != 0);
    }

    private void observe(long pa, int size, boolean write) {
        MemoryObserver o = memoryObserver;
        if (o != null) o.access(pa, size, write);
    }

    private void record(long va, int size, boolean write) {
        memAddr = va;
        memSize = size;
        memWrite = write;
    }

    private void load(int inst, int rd, int f3, long va) {
        int size = 1 << (f3 & 3);
        if (f3 == 7 || (rv32 && (f3 == 3 || f3 == 6))) throw illegal(inst);
        if ((va & (size - 1)) != 0) throw new Trap(Cause.LOAD_MISALIGNED, va);
        long pa = translateData(va, Mmu.LOAD);
        long v;
        try {
            v = bus.load(pa, size);
        } catch (MemoryAccessException e) {
            throw new Trap(Cause.LOAD_ACCESS_FAULT, va);
        }
        observe(pa, size, false);
        cost += MEM_EXTRA;
        record(va, size, false);
        set(rd, switch (f3) {
            case 0 -> (byte) v;
            case 1 -> (short) v;
            case 2 -> (int) v;
            default -> v; // ld and the zero-extending forms
        });
    }

    private void store(int inst, int f3, long va, long value) {
        if (f3 > 3 || (rv32 && f3 == 3)) throw illegal(inst);
        int size = 1 << f3;
        if ((va & (size - 1)) != 0) throw new Trap(Cause.STORE_MISALIGNED, va);
        long pa = translateData(va, Mmu.STORE);
        try {
            bus.store(pa, size, value);
        } catch (MemoryAccessException e) {
            throw new Trap(Cause.STORE_ACCESS_FAULT, va);
        }
        observe(pa, size, true);
        cost += MEM_EXTRA;
        record(va, size, true);
    }

    /**
     * A extension: aq/rl are ignored (execution is sequentially consistent). The reservation is one
     * physical address, cleared by every SC, by trap entry and by another hart's store to its 8-byte
     * granule ({@link #snoopStore}).
     */
    private void atomic(int inst, int rd, int f3, int rs1, int rs2) {
        if (f3 != 2 && (f3 != 3 || rv32)) throw illegal(inst);
        int size = f3 == 2 ? 4 : 8;
        int f5 = inst >>> 27;
        long va = x[rs1] & mask;
        if (f5 == 0b00010) { // LR
            if (rs2 != 0) throw illegal(inst);
            if ((va & (size - 1)) != 0) throw new Trap(Cause.LOAD_MISALIGNED, va);
            long pa = translateData(va, Mmu.LOAD);
            long v;
            try {
                v = bus.load(pa, size);
            } catch (MemoryAccessException e) {
                throw new Trap(Cause.LOAD_ACCESS_FAULT, va);
            }
            observe(pa, size, false);
            reservationValid = true;
            reservationAddr = pa;
            cost += AMO_EXTRA;
            record(va, size, false);
            set(rd, size == 4 ? (int) v : v);
            return;
        }
        boolean known = switch (f5) {
            case 0b00011, 0b00001, 0b00000, 0b00100, 0b01100, 0b01000, 0b10000, 0b10100, 0b11000, 0b11100 -> true;
            default -> false;
        };
        if (!known) throw illegal(inst);
        if ((va & (size - 1)) != 0) throw new Trap(Cause.STORE_MISALIGNED, va);
        long pa = translateData(va, Mmu.STORE);
        long b = size == 4 ? (int) x[rs2] : x[rs2];
        cost += AMO_EXTRA;
        try {
            if (f5 == 0b00011) { // SC
                boolean ok = reservationValid && reservationAddr == pa;
                reservationValid = false;
                if (ok) {
                    bus.store(pa, size, b);
                    observe(pa, size, true);
                    record(va, size, true);
                }
                set(rd, ok ? 0 : 1);
                return;
            }
            long raw = bus.load(pa, size);
            observe(pa, size, false);
            long old = size == 4 ? (int) raw : raw;
            // Operands are sign-extended, so signed and unsigned 64-bit comparisons also order 32-bit values correctly.
            long result = switch (f5) {
                case 0b00001 -> b;
                case 0b00000 -> old + b;
                case 0b00100 -> old ^ b;
                case 0b01100 -> old & b;
                case 0b01000 -> old | b;
                case 0b10000 -> Math.min(old, b);
                case 0b10100 -> Math.max(old, b);
                case 0b11000 -> Long.compareUnsigned(old, b) <= 0 ? old : b;
                default -> Long.compareUnsigned(old, b) >= 0 ? old : b;
            };
            bus.store(pa, size, result);
            observe(pa, size, true);
            record(va, size, true);
            set(rd, old);
        } catch (MemoryAccessException e) {
            throw new Trap(Cause.STORE_ACCESS_FAULT, va);
        }
    }

    // ---- SYSTEM ----

    private long system(int inst, int rd, int f3, int rs1, int rs2, int f7, long next) {
        if (f3 == 0) {
            switch (inst) {
                case 0x0000_0073 -> throw new Trap(priv == PRV_U ? Cause.ECALL_FROM_U : priv == PRV_S ? Cause.ECALL_FROM_S : Cause.ECALL_FROM_M, 0);
                case 0x0010_0073 -> throw new Trap(Cause.BREAKPOINT, pc);
                case 0x3020_0073 -> { // MRET
                    if (priv != PRV_M) throw illegal(inst);
                    int mpp = (int) ((mstatus & MPP) >>> MPP_SHIFT);
                    mstatus = (mstatus & ~(MIE_BIT | MPP)) | ((mstatus & MPIE) != 0 ? MIE_BIT : 0) | MPIE;
                    if (mpp != PRV_M) mstatus &= ~MPRV;
                    notifyReturn(mpp, mepc & mask);
                    priv = mpp;
                    return mepc & mask;
                }
                case 0x1020_0073 -> { // SRET
                    if (priv == PRV_U || (priv == PRV_S && (mstatus & TSR) != 0)) throw illegal(inst);
                    int spp = (mstatus & SPP) != 0 ? PRV_S : PRV_U;
                    mstatus = (mstatus & ~(SIE_BIT | SPP | MPRV)) | ((mstatus & SPIE) != 0 ? SIE_BIT : 0) | SPIE;
                    notifyReturn(spp, sepc & mask);
                    priv = spp;
                    return sepc & mask;
                }
                case 0x1050_0073 -> { // WFI
                    if (priv == PRV_U || (priv == PRV_S && (mstatus & TW) != 0)) throw illegal(inst);
                    waiting = (mip & mie) == 0;
                    return next;
                }
                default -> {
                    if (f7 != 0x09 || rd != 0) throw illegal(inst);
                    if (priv == PRV_U || (priv == PRV_S && (mstatus & TVM) != 0)) throw illegal(inst);
                    if (rs1 == 0) mmu.flush(); // rs2 (ASID) is ignored: ASIDLEN is 0
                    else mmu.flush(x[rs1] & mask);
                    return next;
                }
            }
        }
        if (f3 == 4) throw illegal(inst);
        int addr = inst >>> 20;
        int kind = f3 & 3; // 1 = RW, 2 = RS, 3 = RC
        boolean write = kind == 1 || rs1 != 0;
        checkCsrAccess(inst, addr, write);
        long old = csrRead(addr);
        if (write) {
            long src = f3 >= 5 ? rs1 : x[rs1];
            // Only the software-writable SEIP bit takes part in a read-modify-write of mip.
            long base = addr == MIP ? (old & ~SEIP) | (seipSoftware ? SEIP : 0) : old;
            long value = kind == 1 ? src : kind == 2 ? base | src : base & ~src;
            csrWrite(addr, rv32 ? (int) value : value);
            // The writing instruction's own retirement must not show up in the written value.
            if (addr == MINSTRET || addr == MINSTRETH) instretOffset--;
        }
        set(rd, old);
        return next;
    }

    private void checkCsrAccess(int inst, int addr, boolean write) {
        if (priv < ((addr >>> 8) & 3)) throw illegal(inst);
        if (write && (addr >>> 10) == 3) throw illegal(inst);
        if (addr == SATP && priv == PRV_S && (mstatus & TVM) != 0) throw illegal(inst);
        if ((addr & ~0x9F) == 0xC00) { // user counters and their high halves
            int bit = addr & 31;
            if (priv < PRV_M && (mcounteren >>> bit & 1) == 0) throw illegal(inst);
            if (priv == PRV_U && (scounteren >>> bit & 1) == 0) throw illegal(inst);
        }
        try {
            csrRead(addr);
        } catch (Trap t) {
            throw illegal(inst);
        }
    }

    private long csrRead(int addr) {
        long v = switch (addr) {
            case CYCLE, MCYCLE -> cycles + cycleOffset;
            case TIME -> timeSource.getAsLong();
            case INSTRET, MINSTRET -> instret + instretOffset;
            case CYCLEH, MCYCLEH -> rv32Only((cycles + cycleOffset) >>> 32);
            case TIMEH -> rv32Only(timeSource.getAsLong() >>> 32);
            case INSTRETH, MINSTRETH -> rv32Only((instret + instretOffset) >>> 32);
            case SSTATUS -> mstatus & SSTATUS_VISIBLE;
            case SIE -> mie & mideleg;
            case STVEC -> stvec;
            case SCOUNTEREN -> scounteren;
            case SENVCFG, MENVCFG, MCONFIGPTR, MVENDORID, MARCHID, MIMPID, MCOUNTINHIBIT -> 0;
            case MHARTID -> hartId;
            case SSCRATCH -> sscratch;
            case SEPC -> sepc;
            case SCAUSE -> scause;
            case STVAL -> stval;
            case SIP -> mip & mideleg;
            case SATP -> satp;
            case MSTATUS -> mstatus;
            case MISA -> (rv32 ? 1L << 30 : 2L << 62) | 1 /*A*/ | 1 << 8 /*I*/ | 1 << 12 /*M*/ | 1 << 18 /*S*/ | 1 << 20 /*U*/;
            case MEDELEG -> medeleg;
            case MIDELEG -> mideleg;
            case MIE -> mie;
            case MTVEC -> mtvec;
            case MCOUNTEREN -> mcounteren;
            case MSTATUSH, MENVCFGH -> rv32Only(0);
            case MSCRATCH -> mscratch;
            case MEPC -> mepc;
            case MCAUSE -> mcause;
            case MTVAL -> mtval;
            case MIP -> mip;
            default -> {
                boolean zeroCounter = (addr >= 0xC03 && addr <= 0xC1F) || (addr >= 0xB03 && addr <= 0xB1F) || (addr >= 0x323 && addr <= 0x33F);
                boolean zeroCounterHigh = (addr >= 0xC83 && addr <= 0xC9F) || (addr >= 0xB83 && addr <= 0xB9F);
                // No PMP entries are implemented, so all PMP CSRs are read-only zero.
                boolean pmp = (addr >= PMPCFG0 && addr <= PMPCFG0 + 15 && (rv32 || (addr & 1) == 0)) || (addr >= PMPADDR0 && addr <= PMPADDR0 + 63);
                if (zeroCounter || pmp) yield 0;
                if (zeroCounterHigh) yield rv32Only(0);
                throw new Trap(Cause.ILLEGAL_INSTRUCTION, 0);
            }
        };
        return rv32 ? (int) v : v;
    }

    private long rv32Only(long v) {
        if (!rv32) throw new Trap(Cause.ILLEGAL_INSTRUCTION, 0);
        return v;
    }

    private void csrWrite(int addr, long v) {
        switch (addr) {
            case SSTATUS -> mstatus = (mstatus & ~SSTATUS_WRITABLE) | (v & SSTATUS_WRITABLE);
            case MSTATUS -> {
                long nv = (mstatus & ~MSTATUS_WRITABLE) | (v & MSTATUS_WRITABLE);
                if ((nv & MPP) == 2L << MPP_SHIFT) nv = (nv & ~MPP) | (mstatus & MPP); // reserved MPP: keep old (WARL)
                mstatus = nv;
            }
            case SIE -> mie = (mie & ~mideleg) | (v & mideleg & MIE_WRITABLE);
            case MIE -> mie = v & MIE_WRITABLE;
            case SIP -> {
                if ((mideleg & SSIP) != 0) mip = (mip & ~SSIP) | (v & SSIP);
            }
            case MIP -> {
                mip = (mip & ~(SSIP | STIP)) | (v & (SSIP | STIP));
                seipSoftware = (v & SEIP) != 0;
                updateSeip();
            }
            case STVEC -> { if ((v & 3) < 2) stvec = v; }
            case MTVEC -> { if ((v & 3) < 2) mtvec = v; }
            case SCOUNTEREN -> scounteren = v & 0xFFFF_FFFFL;
            case MCOUNTEREN -> mcounteren = v & 0xFFFF_FFFFL;
            case SSCRATCH -> sscratch = v;
            case MSCRATCH -> mscratch = v;
            case SEPC -> sepc = v & ~3L;
            case MEPC -> mepc = v & ~3L;
            case SCAUSE -> scause = v;
            case MCAUSE -> mcause = v;
            case STVAL -> stval = v;
            case MTVAL -> mtval = v;
            case MEDELEG -> medeleg = v & MEDELEG_WRITABLE;
            case MIDELEG -> mideleg = v & DELEGABLE_INTERRUPTS;
            case SATP -> writeSatp(v);
            case MCYCLE -> cycleOffset = rv32 ? withLow(cycles + cycleOffset, v) - cycles : v - cycles;
            case MCYCLEH -> cycleOffset = withHigh(cycles + cycleOffset, v) - cycles;
            case MINSTRET -> instretOffset = (rv32 ? withLow(instret + instretOffset, v) : v) - instret;
            case MINSTRETH -> instretOffset = withHigh(instret + instretOffset, v) - instret;
            default -> { } // read-only-zero CSRs ignore writes (WARL)
        }
    }

    private static long withLow(long full, long low) { return (full & ~0xFFFF_FFFFL) | (low & 0xFFFF_FFFFL); }
    private static long withHigh(long full, long high) { return (high << 32) | (full & 0xFFFF_FFFFL); }

    private void writeSatp(long v) {
        long mode = rv32 ? (v >>> 31) & 1 : v >>> 60;
        if (!rv32 && mode != 0 && mode != 8) return; // unsupported mode: the whole write is ignored
        long ppn = rv32 ? v & 0x3F_FFFF : v & ((1L << 44) - 1);
        satp = rv32 ? (mode << 31) | ppn : (mode << 60) | ppn; // ASIDLEN = 0
        mmu.setRoot(mode != 0, ppn);
    }

    private void updateSeip() { mip = seipSoftware || seipExternal ? mip | SEIP : mip & ~SEIP; }

    // ---- traps ----

    private boolean takeInterrupt(long pending) {
        boolean machineEnabled = priv < PRV_M || (mstatus & MIE_BIT) != 0;
        boolean supervisorEnabled = priv < PRV_S || (priv == PRV_S && (mstatus & SIE_BIT) != 0);
        long take = machineEnabled ? pending & ~mideleg : 0;
        if (take == 0 && supervisorEnabled) take = pending & mideleg;
        if (take == 0) return false;
        for (int cause : INTERRUPT_PRIORITY)
            if ((take >>> cause & 1) != 0) {
                enterTrap(cause, true, 0, pc);
                return true;
            }
        return false;
    }

    private void notifyReturn(int to, long target) {
        TrapListener l = trapListener;
        if (l != null) l.trap(new TrapEvent(false, -1, pc, 0, priv, to, target));
    }

    private void enterTrap(int cause, boolean interrupt, long tval, long epc) {
        int from = priv;
        enterTrapUnobserved(cause, interrupt, tval, epc);
        TrapListener l = trapListener;
        if (l != null) l.trap(new TrapEvent(interrupt, cause, epc & mask, tval & mask, from, priv, pc));
    }

    private void enterTrapUnobserved(int cause, boolean interrupt, long tval, long epc) {
        long deleg = interrupt ? mideleg : medeleg;
        long causeValue = interrupt ? interruptBit | cause : cause;
        reservationValid = false;
        waiting = false;
        if (priv <= PRV_S && (deleg >>> cause & 1) != 0) {
            scause = rv32 ? (int) causeValue : causeValue;
            sepc = epc;
            stval = rv32 ? (int) tval : tval;
            mstatus = (mstatus & ~(SPIE | SIE_BIT | SPP)) | ((mstatus & SIE_BIT) != 0 ? SPIE : 0) | (priv == PRV_S ? SPP : 0);
            priv = PRV_S;
            pc = vector(stvec, cause, interrupt);
        } else {
            mcause = rv32 ? (int) causeValue : causeValue;
            mepc = epc;
            mtval = rv32 ? (int) tval : tval;
            mstatus = (mstatus & ~(MPIE | MIE_BIT | MPP)) | ((mstatus & MIE_BIT) != 0 ? MPIE : 0) | ((long) priv << MPP_SHIFT);
            priv = PRV_M;
            pc = vector(mtvec, cause, interrupt);
        }
    }

    private long vector(long tvec, int cause, boolean interrupt) {
        long base = tvec & ~3L;
        return (interrupt && (tvec & 3) == 1 ? base + 4L * cause : base) & mask;
    }
}
