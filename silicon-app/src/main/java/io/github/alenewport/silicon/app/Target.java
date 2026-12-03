package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.asm.riscv.Disassembler;
import io.github.alenewport.silicon.cc.Pos;
import io.github.alenewport.silicon.cpu.riscv.Csr;
import io.github.alenewport.silicon.cpu.riscv.RiscvCpu;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.elf.LinkedImage;
import io.github.alenewport.silicon.isa.IsaCpu;
import io.github.alenewport.silicon.machine.Cpu;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A program loaded into a CPU, ready to run under the debugger. Only one thread may use a target
 * (the {@link ProgramEngine} worker, or a test). Runs are bounded by the step count passed in.
 */
interface Target {
    /** Why a run stopped: its step budget ended (still runnable), or one of the other reasons. */
    enum Stop { BUDGET, BREAKPOINT, HALTED, WAITING_INPUT, FAULT }

    /** One disassembled instruction; {@code source} is null when no source line produced it. */
    record Line(long address, String label, String text, Pos source) { }

    /** Runs at most {@code maxSteps} instructions, stopping before a breakpoint (except at the first one). */
    Stop run(long maxSteps);

    /** Executes one instruction. */
    Stop step();

    void setBreakpoints(Set<Long> addresses);

    long pc();

    /** Instructions executed so far. */
    long instret();

    List<Cpu.Register> registers();

    /** Bits per memory cell (8 for RISC-V bytes). */
    int cellBits();

    /** First and one-past-last address the memory view may show. */
    long memoryStart();

    long memoryEnd();

    /** The cell at {@code addr}, or -1 outside memory. Reading never has side effects. */
    long cell(long addr);

    /** Instructions around {@code addr}: up to {@code before} earlier ones, it, and up to {@code after} later ones. */
    List<Line> disassembly(long addr, int before, int after);

    /** The source position of the instruction at {@code addr}, or null. */
    Pos source(long addr);

    /** Exit code once {@link Stop#HALTED}. */
    int exitCode();

    /** What went wrong once {@link Stop#FAULT}. */
    String fault();

    /** Queues console input for the guest (ignored by CPUs without a console). */
    void input(byte[] bytes);

    /** Console output since the last call. */
    String takeOutput();

    /** Address of a label, or -1. */
    long symbol(String name);

    /** Writes values at a symbol (32-bit words on RISC-V, cells on ISA CPUs); throws IllegalArgumentException if there is no such symbol. */
    default void poke(String symbol, long[] words) {
        long at = symbol(symbol);
        if (at < 0) throw new IllegalArgumentException("the program has no symbol '" + symbol + "'");
        for (int i = 0; i < words.length; i++) write(at, i, words[i]);
    }

    /** Writes the {@code index}-th value from {@code at} (see {@link #poke}). */
    void write(long at, int index, long value);

    static Target load(Toolchain.Program p) {
        return switch (p) {
            case Toolchain.RiscvProgram r -> new Riscv(r);
            case Toolchain.IsaProgram i -> new Isa(i);
            case Toolchain.VerilogProgram v -> throw new IllegalArgumentException("Verilog runs as a testbench, not on a CPU");
        };
    }

    /** Runs to completion within {@code budget} instructions, feeding {@code input} (for checks and tests). */
    static Stop runToEnd(Target t, String input, long budget) {
        if (input != null) t.input(input.getBytes(StandardCharsets.UTF_8));
        Stop s;
        long done = 0;
        do {
            long before = t.instret();
            s = t.run(Math.min(1_000_000, budget - done));
            done += Math.max(1, t.instret() - before);
        } while ((s == Stop.BUDGET || s == Stop.BREAKPOINT) && done < budget);
        return s;
    }

    // ---- RISC-V -------------------------------------------------------------------------------

    final class Riscv implements Target {
        private static final String[] CAUSES = {"instruction address misaligned", "instruction access fault", "illegal instruction",
            "breakpoint (ebreak)", "load address misaligned", "load access fault", "store address misaligned", "store access fault",
            "ecall from U-mode", "ecall from S-mode", "cause 10", "ecall from M-mode", "instruction page fault", "load page fault",
            "cause 14", "store page fault"};

        private final Toolchain.RiscvProgram program;
        private final RiscvMachine m = new RiscvMachine(32, Toolchain.RAM_SIZE);
        private final Disassembler dis;
        private final ArrayDeque<Byte> pending = new ArrayDeque<>();
        private final Set<Long> breakpoints = new HashSet<>();
        private String fault;

        Riscv(Toolchain.RiscvProgram program) {
            this.program = program;
            LinkedImage img = program.image();
            dis = new Disassembler(32, true, img.labels());
            m.cpu().reset(img.loadInto(m.bus()));
            m.addBreakpoint(program.trapHandler());
            // The UART interrupt goes straight to the hart's external interrupt line, so getchar's WFI wakes up.
            m.setTickHook(() -> {
                while (!pending.isEmpty() && m.uart().rxFree() > 0) m.uart().receive(pending.poll());
                m.cpu().setExternalInterrupt(m.uart().interruptPending(), false);
            });
        }

        RiscvMachine machine() { return m; }

        @Override
        public Stop run(long maxSteps) {
            if (fault != null) return Stop.FAULT;
            feed();
            return classify(m.run(maxSteps));
        }

        @Override
        public Stop step() {
            if (fault != null) return Stop.FAULT;
            if (m.cpu().isHalted()) return Stop.HALTED;
            feed();
            RiscvCpu c = m.cpu();
            if (c.isWaitingForInterrupt() && (c.readCsr(Csr.MIP) & c.readCsr(Csr.MIE)) == 0) return Stop.WAITING_INPUT;
            m.step();
            return classify(m.cpu().isHalted() ? RiscvMachine.StopReason.HALTED : RiscvMachine.StopReason.BUDGET_EXHAUSTED);
        }

        private void feed() {
            while (!pending.isEmpty() && m.uart().rxFree() > 0) m.uart().receive(pending.poll());
            m.cpu().setExternalInterrupt(m.uart().interruptPending(), false);
        }

        private Stop classify(RiscvMachine.StopReason r) {
            RiscvCpu c = m.cpu();
            if (r == RiscvMachine.StopReason.HALTED) return Stop.HALTED;
            if (c.pc() == program.trapHandler() || !inRam(c.pc())) {
                int cause = (int) c.readCsr(Csr.MCAUSE);
                String name = cause >= 0 && cause < CAUSES.length ? CAUSES[cause] : "cause " + cause;
                fault = "trap: " + name + " at 0x" + Long.toHexString(c.readCsr(Csr.MEPC)) + " (mtval 0x" + Long.toHexString(c.readCsr(Csr.MTVAL)) + ")";
                return Stop.FAULT;
            }
            return switch (r) {
                case BREAKPOINT -> Stop.BREAKPOINT;
                case WFI_IDLE -> Stop.WAITING_INPUT;
                default -> Stop.BUDGET;
            };
        }

        private static boolean inRam(long a) { return a >= RiscvMachine.RAM_BASE && a < Toolchain.STACK_TOP; }

        @Override
        public void setBreakpoints(Set<Long> addresses) {
            for (long a : breakpoints) if (!addresses.contains(a)) m.removeBreakpoint(a);
            for (long a : addresses) m.addBreakpoint(a);
            breakpoints.clear();
            breakpoints.addAll(addresses);
            m.addBreakpoint(program.trapHandler());
        }

        @Override public long pc() { return m.cpu().pc(); }
        @Override public long instret() { return m.cpu().instret(); }

        @Override
        public List<Cpu.Register> registers() {
            List<Cpu.Register> out = new ArrayList<>(m.cpu().registers().subList(0, 33));
            out.add(new Cpu.Register("instret", m.cpu().instret(), 64));
            return out;
        }

        @Override public int cellBits() { return 8; }
        @Override public long memoryStart() { return RiscvMachine.RAM_BASE; }
        @Override public long memoryEnd() { return Toolchain.STACK_TOP; }

        @Override
        public long cell(long addr) {
            return inRam(addr) ? m.ram().data()[(int) (addr - RiscvMachine.RAM_BASE)] & 0xFF : -1;
        }

        private int word(long addr) {
            int w = 0;
            for (int i = 3; i >= 0; i--) w = w << 8 | (int) cell(addr + i);
            return w;
        }

        @Override
        public List<Line> disassembly(long addr, int before, int after) {
            long a = addr & ~3L;
            long from = Math.max(RiscvMachine.RAM_BASE, a - 4L * before), to = Math.min(Toolchain.STACK_TOP - 4, a + 4L * after);
            List<Line> out = new ArrayList<>();
            var labels = program.image().labels();
            for (long x = from; x <= to; x += 4) out.add(new Line(x, labels.apply(x), dis.disassemble(word(x), x), source(x)));
            return out;
        }

        @Override public Pos source(long addr) { return program.sourceLines().get(addr); }
        @Override public int exitCode() { return m.exitCode(); }
        @Override public String fault() { return fault; }

        @Override
        public void input(byte[] bytes) {
            for (byte b : bytes) pending.add(b);
        }

        @Override
        public String takeOutput() {
            byte[] b = m.uart().takeOutput();
            return b.length == 0 ? "" : new String(b, StandardCharsets.UTF_8);
        }

        @Override
        public long symbol(String name) {
            long at = -1;
            for (LinkedImage.SymbolInfo s : program.image().symbols()) if (s.name().equals(name) && (at < 0 || s.global())) at = s.address();
            return at;
        }

        @Override
        public void write(long at, int index, long value) { m.bus().store(at + 4L * index, 4, value); }
    }

    // ---- ISA designer CPUs ---------------------------------------------------------------------

    final class Isa implements Target {
        private final Toolchain.IsaProgram program;
        private final IsaCpu cpu;
        private final io.github.alenewport.silicon.isa.Disassembler dis;
        private final Set<Long> breakpoints = new HashSet<>();
        private final List<Long> starts = new ArrayList<>();

        Isa(Toolchain.IsaProgram program) {
            this.program = program;
            var p = program.program();
            cpu = new IsaCpu(p.spec());
            cpu.load(p);
            cpu.reset(p.entry());
            dis = new io.github.alenewport.silicon.isa.Disassembler(p.spec());
            for (var e : p.sourceMap()) if (e.instruction()) starts.add(e.address());
        }

        IsaCpu cpu() { return cpu; }

        @Override
        public Stop run(long maxSteps) {
            for (long n = 0; n < maxSteps; n++) {
                if (cpu.fault() != null) return Stop.FAULT;
                if (cpu.isHalted()) return Stop.HALTED;
                if (n > 0 && breakpoints.contains(cpu.pc())) return Stop.BREAKPOINT;
                cpu.step();
            }
            return cpu.fault() != null ? Stop.FAULT : cpu.isHalted() ? Stop.HALTED : Stop.BUDGET;
        }

        @Override
        public Stop step() { return run(1); }

        @Override
        public void setBreakpoints(Set<Long> addresses) {
            breakpoints.clear();
            breakpoints.addAll(addresses);
        }

        @Override public long pc() { return cpu.pc(); }
        @Override public long instret() { return cpu.instret(); }

        @Override
        public List<Cpu.Register> registers() {
            List<Cpu.Register> out = new ArrayList<>(cpu.registers());
            out.add(new Cpu.Register("cycles", cpu.cycles(), 64));
            out.add(new Cpu.Register("instret", cpu.instret(), 64));
            return out;
        }

        @Override public int cellBits() { return program.program().spec().cellBits(); }
        @Override public long memoryStart() { return 0; }
        @Override public long memoryEnd() { return cpu.memory().length; }

        @Override
        public long cell(long addr) { return addr >= 0 && addr < cpu.memory().length ? cpu.memory()[(int) addr] : -1; }

        @Override
        public List<Line> disassembly(long addr, int before, int after) {
            long[] mem = cpu.memory();
            List<Line> out = new ArrayList<>();
            int i = starts.indexOf(addr);
            if (i < 0) { // not a known instruction start (a jump into data?): decode forward from it
                for (long a = addr; out.size() <= after && a < mem.length; ) {
                    var l = dis.line(mem, a);
                    out.add(line(l));
                    a += l.cells();
                }
                return out;
            }
            for (int k = Math.max(0, i - before); k <= Math.min(starts.size() - 1, i + after); k++) out.add(line(dis.line(mem, starts.get(k))));
            return out;
        }

        private Line line(io.github.alenewport.silicon.isa.Disassembler.Line l) {
            String label = null;
            for (var e : program.program().symbols().entrySet()) if (e.getValue() == l.address() && starts.contains(l.address())) label = e.getKey();
            return new Line(l.address(), label, l.text(), source(l.address()));
        }

        @Override
        public Pos source(long addr) {
            int line = program.program().lineAt(addr);
            return line < 0 ? null : new Pos(program.file(), line, 1);
        }

        @Override public int exitCode() { return 0; }
        @Override public String fault() { return cpu.fault(); }
        @Override public void input(byte[] bytes) { }
        @Override public String takeOutput() { return ""; }

        @Override
        public long symbol(String name) { return program.program().symbols().getOrDefault(name, -1L); }

        @Override
        public void write(long at, int index, long value) { cpu.writeMemory(at + index, value); }
    }
}
