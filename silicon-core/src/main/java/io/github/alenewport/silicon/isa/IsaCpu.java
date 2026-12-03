package io.github.alenewport.silicon.isa;

import io.github.alenewport.silicon.isa.IsaSpec.Instruction;
import io.github.alenewport.silicon.machine.Cpu;
import io.github.alenewport.silicon.machine.ExecutionListener;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Generic processor that runs any {@link IsaSpec}. Semantics were compiled to closures when the
 * schema was loaded, so a step is decode + a few virtual calls.
 *
 * <p>During an instruction's semantics, {@code PC} already holds the address of the next
 * sequential instruction; assigning it branches. Memory is the ISA's own array of
 * {@code memory.cells} cells of {@code cellBits} bits (not the shared byte {@code Bus}).
 *
 * <p>Faults (illegal instruction, access outside memory, bad register index) halt the CPU with
 * {@link #fault()} set and PC pointing at the faulting instruction; registers written earlier in
 * that instruction keep their new values.
 */
public final class IsaCpu implements Cpu {
    /** Why {@link #run} returned. */
    public enum Stop { HALTED, FAULT, LIMIT }

    /** Raised inside semantics; turned into a halt with {@link #fault()} set. */
    static final class Fault extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Fault(String msg) { super(msg, null, false, false); }
    }

    private final IsaSpec spec;
    private final Decoder decoder;
    private final long[] mem;
    private final List<ExecutionListener> listeners = new CopyOnWriteArrayList<>();
    final long[] regs;
    long[] fv = new long[0];
    long[] tmp = new long[0];
    boolean haltRequested;
    private final int pcSlot;
    private final long addrMask;
    private boolean halted;
    private String fault;
    private long cycles, instret;
    private long memAddr;
    private int memCells;
    private boolean memWrite;

    public IsaCpu(IsaSpec spec) {
        this.spec = spec;
        this.decoder = new Decoder(spec);
        this.mem = new long[(int) spec.memoryCells];
        this.regs = new long[spec.slotCount()];
        this.pcSlot = spec.pcSlot;
        this.addrMask = IsaSpec.mask(spec.addressWidth);
        int maxTemps = 0, maxFields = 0;
        for (Instruction i : spec.instructions) {
            maxTemps = Math.max(maxTemps, i.temps);
            maxFields = Math.max(maxFields, i.format.fields().size());
        }
        tmp = new long[maxTemps];
        fv = new long[maxFields];
    }

    public IsaSpec spec() { return spec; }

    @Override public String isa() { return spec.id; }
    @Override public int xlen() { return spec.wordSize; }
    @Override public long pc() { return regs[pcSlot]; }
    @Override public void setPc(long pc) { regs[pcSlot] = pc & addrMask; }
    @Override public long cycles() { return cycles; }
    @Override public long instret() { return instret; }
    @Override public boolean isHalted() { return halted; }

    /** Fault message when the CPU stopped on an error, else null. */
    public String fault() { return fault; }

    /** Live view of memory, one cell per element; writes through it bypass nothing but listeners. */
    public long[] memory() { return mem; }

    public long readMemory(long addr) {
        checkAddr(addr);
        return mem[(int) addr];
    }

    public void writeMemory(long addr, long value) {
        checkAddr(addr);
        mem[(int) addr] = value & IsaSpec.mask(spec.cellBits);
    }

    private void checkAddr(long addr) {
        if (addr < 0 || addr >= mem.length) throw new IllegalArgumentException("address 0x" + Long.toHexString(addr) + " outside memory");
    }

    /** Copies an assembled program into memory (cells it does not define are left alone). */
    public void load(Program p) {
        if (p.spec() != spec) throw new IllegalArgumentException("program was assembled for " + p.spec().id);
        long[] img = p.image();
        boolean[] def = p.defined();
        for (int i = 0; i < img.length; i++) if (def[i]) mem[i] = img[i];
    }

    @Override
    public void reset(long pc) {
        Arrays.fill(regs, 0);
        setPc(pc);
        halted = false;
        fault = null;
        cycles = instret = 0;
    }

    /**
     * Reads a special register, flag or register-file entry by name (register-file names are
     * case-insensitive).
     */
    public long register(String name) {
        int s = slot(name);
        if (s >= 0) return regs[s];
        int[] f = flag(name);
        return (regs[f[0]] >>> f[1]) & 1;
    }

    public void setRegister(String name, long value) {
        int s = slot(name);
        if (s >= 0) {
            int w = s < spec.registers.size() ? spec.registers.get(s).width() : spec.registerFile.width();
            regs[s] = value & IsaSpec.mask(w);
            return;
        }
        int[] f = flag(name);
        regs[f[0]] = (regs[f[0]] & ~(1L << f[1])) | ((value & 1) << f[1]);
    }

    private int slot(String name) {
        int s = spec.specialSlot(name);
        if (s >= 0) return s;
        int r = spec.registerIndex(name);
        return r >= 0 ? spec.fileSlot(r) : -1;
    }

    private int[] flag(String name) {
        for (int i = 0; i < spec.registers.size(); i++) {
            Integer b = spec.registers.get(i).flags().get(name);
            if (b != null) return new int[]{i, b};
        }
        throw new IllegalArgumentException("no register or flag named '" + name + "'");
    }

    /** Special registers in schema order, then the register file. Flags appear inside their register. */
    @Override
    public List<Cpu.Register> registers() {
        List<Cpu.Register> out = new ArrayList<>(regs.length);
        for (int i = 0; i < spec.registers.size(); i++) {
            IsaSpec.Register r = spec.registers.get(i);
            out.add(new Cpu.Register(r.name(), regs[i], r.width()));
        }
        IsaSpec.RegisterFile rf = spec.registerFile;
        if (rf != null) for (int i = 0; i < rf.count(); i++) out.add(new Cpu.Register(rf.names().get(i), regs[spec.fileSlot(i)], rf.width()));
        return out;
    }

    @Override
    public void addListener(ExecutionListener l) { listeners.add(l); }

    @Override
    public void removeListener(ExecutionListener l) { listeners.remove(l); }

    /** Runs until halt or fault, or at most {@code maxInstructions} steps. */
    public Stop run(long maxInstructions) {
        for (long i = 0; i < maxInstructions && !halted; i++) step();
        return fault != null ? Stop.FAULT : halted ? Stop.HALTED : Stop.LIMIT;
    }

    @Override
    public void step() {
        if (halted) return;
        long pc = regs[pcSlot];
        Decoder.Decoded d = decoder.decode(mem, pc);
        if (d == null) {
            stop(pc >= mem.length ? "instruction fetch from 0x" + Long.toHexString(pc) + " outside memory"
                    : "illegal instruction at 0x" + Long.toHexString(pc));
            return;
        }
        Instruction ins = d.ins();
        long next = (pc + d.cells()) & addrMask;
        List<IsaSpec.Field> fields = ins.format.fields();
        for (int i = 0; i < fields.size(); i++) fv[i] = Decoder.fieldValue(spec, fields.get(i), d.word(), next);
        regs[pcSlot] = next;
        memAddr = -1;
        memCells = 0;
        memWrite = false;
        haltRequested = false;
        int ran = 0;
        try {
            for (Rtl.Ex op : ins.ops) {
                op.ex(this);
                ran++;
                if (haltRequested) break;
            }
        } catch (Fault f) {
            cycles += ins.microcoded ? ran + 1 : ins.cycles;
            regs[pcSlot] = pc;
            stop(f.getMessage() + " (instruction " + ins.mnemonic + " at 0x" + Long.toHexString(pc) + ")");
            return;
        }
        cycles += ins.microcoded ? ran : ins.cycles;
        instret++;
        if (haltRequested) halted = true;
        if (!listeners.isEmpty()) {
            int bytes = memCells == 0 ? 0 : Math.max(1, memCells * spec.cellBits / 8);
            ExecutionListener.Retired r = new ExecutionListener.Retired(pc, d.word(), regs[pcSlot], memAddr, bytes, memWrite);
            for (ExecutionListener l : listeners) l.retired(r);
        }
    }

    private void stop(String why) {
        halted = true;
        fault = why;
    }

    Fault fault(String msg) { return new Fault(msg); }

    long read(long addr, int n) {
        if (Long.compareUnsigned(addr, mem.length - n) > 0 || n > mem.length)
            throw new Fault("load from 0x" + Long.toHexString(addr) + " outside memory");
        track(addr, n, false);
        int a = (int) addr, cb = spec.cellBits;
        if (n == 1) return mem[a];
        long v = 0;
        if (spec.endian == IsaSpec.Endian.LITTLE) for (int k = n - 1; k >= 0; k--) v = v << cb | mem[a + k];
        else for (int k = 0; k < n; k++) v = v << cb | mem[a + k];
        return v;
    }

    void write(long addr, int n, long v) {
        if (Long.compareUnsigned(addr, mem.length - n) > 0 || n > mem.length)
            throw new Fault("store to 0x" + Long.toHexString(addr) + " outside memory");
        track(addr, n, true);
        int a = (int) addr, cb = spec.cellBits;
        long cm = IsaSpec.mask(cb);
        for (int k = 0; k < n; k++) {
            int shift = (spec.endian == IsaSpec.Endian.LITTLE ? k : n - 1 - k) * cb;
            mem[a + k] = (v >>> shift) & cm;
        }
    }

    private void track(long addr, int n, boolean write) {
        memAddr = addr;
        memCells = n;
        memWrite = write;
    }

    /** Decodes the instruction at {@code addr} for display, or returns null if illegal. */
    public String instructionAt(long addr) {
        Decoder.Decoded d = decoder.decode(mem, addr);
        return d == null ? null : d.ins().toString();
    }
}
