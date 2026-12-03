package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.cc.Pos;
import io.github.alenewport.silicon.hdl.HdlDesign;
import io.github.alenewport.silicon.hdl.HdlException;
import io.github.alenewport.silicon.hdl.HdlRunner;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.machine.Cpu;
import io.github.alenewport.silicon.schematic.Point;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Builds and runs workspace programs on one worker thread, like {@link SimEngine} does for
 * circuits. The UI sends commands and reads the latest immutable {@link Snapshot}; build and
 * testbench results come back through the {@code ui} executor. A run executes in slices so pause,
 * input and breakpoint commands get through, and each Run press is bounded by {@link #budget}
 * instructions.
 */
final class ProgramEngine implements AutoCloseable {
    static final long SLICE = 100_000;
    static final long DEFAULT_BUDGET = 200_000_000;
    static final int MEMORY_CELLS = 256, BEFORE = 12, AFTER = 24;
    static final int MAX_WAVES = 24;

    enum State {
        NONE("No program loaded"), RUNNING("Running"), PAUSED("Paused"), WAITING_INPUT("Waiting for console input"),
        HALTED("Finished"), FAULT("Stopped by a fault"), BUDGET("Stopped at the run budget");

        final String text;

        State(String text) { this.text = text; }
    }

    /** What the CPU view shows. {@code memory} holds cells from {@code memoryAddress} (-1 = outside memory). */
    record Snapshot(long serial, State state, String title, String message, long pc, long instret, List<Cpu.Register> registers,
                    List<Target.Line> disassembly, Pos source, long memoryAddress, long[] memory, int cellBits,
                    long memoryStart, long memoryEnd, Set<Long> breakpoints) {
        static final Snapshot EMPTY = new Snapshot(0, State.NONE, "", "Build and run a program from a code tab.", 0, 0, List.of(), List.of(),
                null, 0, new long[0], 8, 0, 0, Set.of());

        boolean loaded() { return state != State.NONE; }
    }

    /** A finished Verilog testbench run: printed lines, how it ended, and the top-level signals' waveforms. */
    record HdlRun(String file, String top, List<String> output, String summary, boolean error, Recorder waves, long time,
                  Toolchain.Diag diag) { }

    private final Executor ui;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "silicon-programs");
        t.setDaemon(true);
        return t;
    });
    private final StringBuilder console = new StringBuilder();
    private volatile Snapshot snapshot = Snapshot.EMPTY;
    private volatile long budget = DEFAULT_BUDGET;

    // Worker-thread state.
    private Target target;
    private String title = "";
    private State state = State.NONE;
    private String message = "";
    private long serial, generation, budgetLeft, memoryAddress = -1;
    private final Set<Long> breakpoints = new HashSet<>();

    ProgramEngine(Executor ui) { this.ui = ui; }

    Snapshot snapshot() { return snapshot; }

    long budget() { return budget; }

    void setBudget(long instructions) { budget = Math.max(1, instructions); }

    /** Console output (and echoed input) since the last call. */
    String takeConsole() {
        synchronized (console) {
            String s = console.toString();
            console.setLength(0);
            return s;
        }
    }

    private void print(String s) {
        if (s.isEmpty()) return;
        synchronized (console) {
            console.append(s);
        }
    }

    /** Builds {@code src}; {@code done} receives the result on the UI executor. */
    void build(Toolchain.SourceFile src, Consumer<Toolchain.Build> done) {
        worker.execute(() -> {
            Toolchain.Build b = safeBuild(src);
            ui.execute(() -> done.accept(b));
        });
    }

    /**
     * Builds {@code src} and, if that worked, loads it (replacing the current program) and either
     * runs it or stops at the first instruction. Verilog goes to {@link #runVerilog}.
     */
    void start(Toolchain.SourceFile src, boolean run, Consumer<Toolchain.Build> built, Consumer<HdlRun> hdlDone) {
        worker.execute(() -> {
            Toolchain.Build b = safeBuild(src);
            ui.execute(() -> built.accept(b));
            if (!b.ok()) return;
            if (b.program() instanceof Toolchain.VerilogProgram v) {
                HdlRun r = simulate(v);
                ui.execute(() -> hdlDone.accept(r));
                return;
            }
            target = Target.load(b.program());
            title = src.name() + (src.lang() == SourceLang.ISA_ASM ? " on " + src.target() : " on RV32IM");
            breakpoints.clear();
            memoryAddress = -1;
            synchronized (console) {
                console.setLength(0);
            }
            print("--- " + title + " ---\n");
            generation++; // drops any slice still queued for the previous program
            state = State.PAUSED; // a fresh program can run whatever the last one ended in
            if (run) resumeNow();
            else {
                // Skip the runtime's start-up code: stop at main when there is one.
                long main = target.symbol("main");
                if (main >= 0 && main != target.pc()) {
                    target.setBreakpoints(Set.of(main));
                    target.run(10_000);
                    target.setBreakpoints(breakpoints);
                }
                setState(State.PAUSED, "Ready at 0x" + Long.toHexString(target.pc()) + ". Step, or Run to continue.");
            }
        });
    }

    private static Toolchain.Build safeBuild(Toolchain.SourceFile src) {
        try {
            return Toolchain.build(src);
        } catch (RuntimeException e) { // a toolchain bug must not kill the worker
            return new Toolchain.Build(List.of(new Toolchain.Diag(src.name(), 0, 0, true, "internal error: " + e)), null);
        }
    }

    /** Runs other long work (such as a Verilog translation) off the UI thread; the result or failure comes back on {@code ui}. */
    <T> void background(Supplier<T> work, Consumer<T> done, Consumer<RuntimeException> failed) {
        worker.execute(() -> {
            try {
                T r = work.get();
                ui.execute(() -> done.accept(r));
            } catch (RuntimeException e) {
                ui.execute(() -> failed.accept(e));
            }
        });
    }

    void resume() { worker.execute(this::resumeNow); }

    void pause() {
        worker.execute(() -> {
            if (state == State.RUNNING || state == State.WAITING_INPUT) setState(State.PAUSED, "Paused.");
        });
    }

    void step() {
        worker.execute(() -> {
            if (target == null || state == State.HALTED || state == State.FAULT) return;
            generation++;
            Target.Stop s = target.step();
            drainOutput();
            finish(s, State.PAUSED, "Stepped one instruction.");
        });
    }

    /** Forgets the loaded program. */
    void unload() {
        worker.execute(() -> {
            target = null;
            generation++;
            setState(State.NONE, Snapshot.EMPTY.message());
        });
    }

    void toggleBreakpoint(long address) {
        worker.execute(() -> {
            if (target == null) return;
            if (!breakpoints.remove(address)) breakpoints.add(address);
            target.setBreakpoints(breakpoints);
            publish();
        });
    }

    /** Sends a line typed in the console to the guest, and wakes it if it was waiting for input. */
    void input(String text) {
        worker.execute(() -> {
            print(text);
            if (target == null) return;
            target.input(text.getBytes(StandardCharsets.UTF_8));
            if (state == State.WAITING_INPUT) {
                state = State.PAUSED;
                resumeNow();
            }
        });
    }

    /** Shows memory from {@code address} (rounded down to 16 cells); -1 follows the stack pointer. */
    void showMemory(long address) {
        worker.execute(() -> {
            memoryAddress = address < 0 ? -1 : address & ~15L;
            publish();
        });
    }

    /** Waits until every command sent so far has run (tests). */
    void sync() {
        try {
            worker.submit(() -> { }).get(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("program worker is not responding", e);
        }
    }

    @Override
    public void close() { worker.shutdownNow(); }

    // ---- worker side -----------------------------------------------------------------------------

    private void resumeNow() {
        if (target == null || state == State.RUNNING || state == State.HALTED || state == State.FAULT) return;
        budgetLeft = budget;
        long gen = ++generation;
        setState(State.RUNNING, "Running (at most " + budget + " instructions).");
        worker.execute(() -> slice(gen, false));
    }

    /** Runs one slice; {@code more} when it continues the previous one rather than starting a Run. */
    private void slice(long gen, boolean more) {
        if (gen != generation || state != State.RUNNING) return;
        if (more && breakpoints.contains(target.pc())) { // the last slice ended just before it, so run() would step over it
            finish(Target.Stop.BREAKPOINT, State.PAUSED, "");
            return;
        }
        long before = target.instret();
        Target.Stop s;
        try {
            s = target.run(Math.min(SLICE, budgetLeft));
        } catch (RuntimeException e) {
            drainOutput();
            setState(State.FAULT, "internal error: " + e);
            return;
        }
        budgetLeft -= Math.max(1, target.instret() - before);
        drainOutput();
        if (s == Target.Stop.BUDGET && budgetLeft > 0) {
            publish();
            worker.execute(() -> slice(gen, true));
            return;
        }
        finish(s, State.BUDGET, "Stopped after " + budget + " instructions (the run budget). Press Run to continue.");
    }

    private void finish(Target.Stop s, State ifBudget, String budgetMessage) {
        switch (s) {
            case HALTED -> {
                print("\n--- exit code " + target.exitCode() + " ---\n");
                setState(State.HALTED, "Finished with exit code " + target.exitCode() + " after " + target.instret() + " instructions.");
            }
            case FAULT -> {
                print("\n--- " + target.fault() + " ---\n");
                setState(State.FAULT, target.fault());
            }
            case BREAKPOINT -> setState(State.PAUSED, "Breakpoint at 0x" + Long.toHexString(target.pc()) + ".");
            case WAITING_INPUT -> setState(State.WAITING_INPUT, "Waiting for input: type in the console and press Enter.");
            case BUDGET -> setState(ifBudget, budgetMessage);
        }
    }

    private void drainOutput() { print(target.takeOutput()); }

    private void setState(State s, String msg) {
        state = s;
        message = msg;
        publish();
    }

    private void publish() {
        if (target == null) {
            snapshot = new Snapshot(++serial, State.NONE, "", message, 0, 0, List.of(), List.of(), null, 0, new long[0], 8, 0, 0, Set.of());
            return;
        }
        List<Cpu.Register> regs = target.registers();
        long pc = target.pc();
        long mem = memoryAddress;
        if (mem < 0) { // follow the stack pointer when there is one, else show the start of memory
            long sp = regs.stream().filter(r -> r.name().equalsIgnoreCase("sp")).mapToLong(Cpu.Register::value).findFirst().orElse(target.memoryStart());
            mem = sp >= target.memoryStart() && sp <= target.memoryEnd() ? Math.min(sp & ~15L, target.memoryEnd() - MEMORY_CELLS) : target.memoryStart();
            mem = Math.max(target.memoryStart(), mem);
        }
        long[] cells = new long[MEMORY_CELLS];
        for (int i = 0; i < cells.length; i++) cells[i] = target.cell(mem + i);
        snapshot = new Snapshot(++serial, state, title, message, pc, target.instret(), regs, target.disassembly(pc, BEFORE, AFTER),
                target.source(pc), mem, cells, target.cellBits(), target.memoryStart(), target.memoryEnd(), Set.copyOf(breakpoints));
    }

    // ---- Verilog ---------------------------------------------------------------------------------

    /** Runs the testbench, then replays it to record the top module's signals (the simulator is deterministic). */
    static HdlRun simulate(Toolchain.VerilogProgram v) {
        HdlRunner.Limits limits = HdlRunner.Limits.DEFAULT;
        HdlRunner.Result r;
        try {
            r = HdlRunner.run(v.file(), v.text(), v.top(), limits);
        } catch (HdlException e) {
            return new HdlRun(v.file(), v.top(), List.of(), e.getMessage(), true, new Recorder(), 0, Toolchain.diag(e));
        }
        String summary = switch (r.stop()) {
            case FINISH -> "$finish at time " + r.time();
            case IDLE -> "nothing left to simulate at time " + r.time();
            default -> r.message() + " (time " + r.time() + ")";
        };
        Recorder waves = new Recorder();
        try {
            HdlDesign d = HdlDesign.elaborate(v.file(), v.text(), v.top(), limits);
            List<String> names = new ArrayList<>();
            for (String name : d.values().keySet()) if (!name.contains("/") && d.net(name) != null && names.size() < MAX_WAVES) names.add(name);
            for (String name : names) {
                Net n = d.net(name);
                waves.add(new Recorder.Watch(name, name, new Point(0, 0)), n, 0);
            }
            Simulator sim = new Simulator(d.netlist());
            sim.setMaxDeltaCycles(limits.maxDeltaCycles());
            sim.addListener(waves::record);
            while (!d.finished() && !sim.isIdle() && sim.nextEventTime() <= r.time() && sim.eventsProcessed() < limits.maxEvents()) sim.step();
        } catch (HdlException | SimulationException e) {
            // The run above already reported the problem; keep whatever was recorded.
        }
        return new HdlRun(v.file(), v.top(), r.output(), summary, r.stop() == HdlRunner.Stop.ERROR, waves, r.time(), null);
    }
}
