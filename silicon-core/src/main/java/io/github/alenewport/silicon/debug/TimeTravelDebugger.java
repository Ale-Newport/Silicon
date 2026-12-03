package io.github.alenewport.silicon.debug;

import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvCpu;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.machine.ExecutionListener;
import io.github.alenewport.silicon.machine.Stateful;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Record-and-replay debugger for a {@link RiscvComputer} or a plain {@link RiscvMachine}. While it
 * runs the machine it takes a checkpoint every {@code checkpointInterval} retired instructions
 * (sharing unchanged memory pages with the previous one), logs every host input with the time it
 * was delivered, and thins old checkpoints to stay within a memory budget. Going backwards restores
 * the nearest earlier checkpoint and replays forward, re-delivering logged input at the same
 * instants, so the result is bit-for-bit the state the machine had. See {@code docs/debugger.md}.
 *
 * <p>Rules for exact replay: the debugger must be the only thing that steps the machine, host input
 * must enter through {@link #pressKey} and friends, and other host changes to machine state must be
 * made inside {@link #edit}. The debugger owns the hart's trap listener and memory observer.
 *
 * <p>Positions are identified by retired-instruction count ({@code instret}). Several step
 * boundaries can share one count (trap entry, WFI waits); {@link #goTo} lands on the earliest.
 */
public final class TimeTravelDebugger {
    /**
     * @param checkpointInterval retired instructions between checkpoints
     * @param memoryBudget       bytes for checkpoints, the input log and the traces; the newest checkpoint is always kept
     * @param traceCapacity      instructions kept in the instruction trace (0 disables it)
     * @param trapTraceCapacity  trap entries and returns kept in the trap trace
     * @param operationStepLimit machine steps after which one operation gives up with {@link Reason#LIMIT}
     */
    public record Config(long checkpointInterval, long memoryBudget, int traceCapacity, int trapTraceCapacity, long operationStepLimit) {
        public static final Config DEFAULT = new Config(100_000, 256L << 20, 4096, 1024, 100_000_000);

        public Config {
            if (checkpointInterval < 1 || memoryBudget < 1 || traceCapacity < 0 || trapTraceCapacity < 0 || operationStepLimit < 1)
                throw new IllegalArgumentException("invalid debugger configuration");
        }

        public Config withCheckpoints(long interval, long budget) {
            return new Config(interval, budget, traceCapacity, trapTraceCapacity, operationStepLimit);
        }
    }

    public enum Access { READ, WRITE, READ_WRITE }

    /** A physical address range {@code [start, start + length)} watched for data accesses of the hart. */
    public record Watchpoint(long start, long length, Access access) {
        public Watchpoint {
            if (length < 1) throw new IllegalArgumentException("watchpoint length must be positive");
        }

        boolean matches(long addr, int size, boolean write) {
            boolean kind = access == Access.READ_WRITE || (access == Access.WRITE) == write;
            return kind && Long.compareUnsigned(addr, start + length) < 0 && Long.compareUnsigned(start, addr + size) < 0;
        }
    }

    /** The first watched access of a step: physical address, size, direction and the pc of the accessing instruction. */
    public record WatchHit(Watchpoint watchpoint, long address, int size, boolean write, long pc) { }

    public enum Reason { STEPPED, BREAKPOINT, WATCHPOINT, HALTED, IDLE, LIMIT, START_OF_HISTORY }

    /** Where and why an operation stopped; {@code hit} is set for {@link Reason#WATCHPOINT}. */
    public record Stop(Reason reason, long instret, long cycles, long pc, WatchHit hit) { }

    /** A retired instruction: the destination register and its new value ({@code rd} 0 if none), and the data access if any. */
    public record TraceEntry(long instret, long cycles, long pc, long raw, int rd, long rdValue, long memAddr, int memSize, boolean memWrite) { }

    /** A trap entry or return, stamped with the step boundary after it. */
    public record TrapEntry(long instret, long cycles, RiscvCpu.TrapEvent event) { }

    public enum InputKind { KEY_PRESS, KEY_RELEASE, MOUSE_MOVE, MOUSE_PRESS, MOUSE_RELEASE, UART_RX }

    /** A host input delivered at the step boundary with this cycle count. {@code b} is only used by mouse moves (y). */
    public record InputEvent(long cycles, long instret, InputKind kind, int a, int b) { }

    private record Checkpoint(long cycles, long instret, long events, Stateful.State state, boolean edit) { }

    private static final long EVENT_BYTES = 64, TRACE_ENTRY_BYTES = 120;

    private final RiscvMachine machine;
    private final RiscvComputer computer;
    private final RiscvCpu cpu;
    private final Config cfg;
    private final List<Checkpoint> checkpoints = new ArrayList<>();
    private final Map<Long, Checkpoint> edits = new HashMap<>(); // by cycles: replay switches to these states
    private long checkpointBytes;
    private final List<InputEvent> events = new ArrayList<>();
    private long eventBase, nextEvent; // absolute index of events.get(0); of the next event to deliver
    private final Set<Long> breakpoints = new HashSet<>();
    private final List<Watchpoint> watchpoints = new ArrayList<>();
    private final Ring<TraceEntry> trace;
    private final Ring<TrapEntry> traps;
    private final List<RiscvCpu.TrapEvent> pendingTraps = new ArrayList<>();
    private final ExecutionListener listener = this::retired;
    private WatchHit watchHit;
    private int callDepth;
    private boolean lastWasCall;

    public TimeTravelDebugger(RiscvComputer computer, Config cfg) { this(computer.machine(), computer, cfg); }

    public TimeTravelDebugger(RiscvMachine machine, Config cfg) { this(machine, null, cfg); }

    private TimeTravelDebugger(RiscvMachine machine, RiscvComputer computer, Config cfg) {
        this.machine = machine;
        this.computer = computer;
        this.cpu = machine.cpu();
        this.cfg = cfg;
        trace = new Ring<>(cfg.traceCapacity);
        traps = new Ring<>(cfg.trapTraceCapacity);
        if (traceBytes() >= cfg.memoryBudget) throw new IllegalArgumentException("memory budget does not even cover the traces");
        cpu.addListener(listener);
        cpu.setTrapListener(pendingTraps::add);
        cpu.setMemoryObserver(this::observe);
        addCheckpoint(false);
    }

    /** Removes the debugger's hooks from the hart; the debugger must not be used afterwards. */
    public void detach() {
        cpu.removeListener(listener);
        cpu.setTrapListener(null);
        cpu.setMemoryObserver(null);
    }

    public RiscvMachine machine() { return machine; }
    public long instret() { return cpu.instret(); }
    public long cycles() { return cpu.cycles(); }
    public long pc() { return cpu.pc(); }

    // ---- breakpoints and watchpoints ----

    public void addBreakpoint(long pc) { breakpoints.add(pc); }
    public void removeBreakpoint(long pc) { breakpoints.remove(pc); }

    public Watchpoint addWatchpoint(long start, long length, Access access) {
        Watchpoint w = new Watchpoint(start, length, access);
        watchpoints.add(w);
        return w;
    }

    public void removeWatchpoint(Watchpoint w) { watchpoints.remove(w); }

    // ---- forward execution ----

    /** Runs until a breakpoint or watchpoint hit, halt, idle wait with nothing to wake the hart, or {@code maxSteps} steps. */
    public Stop resume(long maxSteps) { return forward(maxSteps, true, () -> false); }

    /** Runs until one more instruction has retired (taking any trap on the way). */
    public Stop stepInstruction() {
        long start = cpu.instret();
        return forward(cfg.operationStepLimit, true, () -> cpu.instret() > start);
    }

    /** Steps one instruction; if it was a call ({@code jal}/{@code jalr} linking ra or t0), runs until the matching return. */
    public Stop stepOver() {
        Stop s = stepInstruction();
        if (s.reason != Reason.STEPPED || !lastWasCall) return s;
        int depth = callDepth - 1;
        return forward(cfg.operationStepLimit, true, () -> callDepth <= depth);
    }

    /** Runs until the current function returns (a {@code ret} that leaves the current call depth). */
    public Stop stepOut() {
        int depth = callDepth;
        return forward(cfg.operationStepLimit, true, () -> callDepth < depth);
    }

    // ---- backward execution ----

    /**
     * Moves to the earliest step boundary at which {@code target} instructions have retired, forwards
     * or backwards. Breakpoints are ignored. Stops early on halt or idle; before the oldest
     * checkpoint it stops at the oldest with {@link Reason#START_OF_HISTORY}.
     */
    public Stop goTo(long target) {
        if (target <= cpu.instret()) {
            int i = checkpoints.size() - 1;
            while (i > 0 && checkpoints.get(i).instret >= target) i--;
            restore(checkpoints.get(i));
            if (cpu.instret() > target) return stop(Reason.START_OF_HISTORY);
            if (cpu.instret() == target) return stop(Reason.STEPPED);
        }
        return forward(cfg.operationStepLimit, false, () -> cpu.instret() >= target);
    }

    /** Goes back {@code n} retired instructions: {@code goTo(instret() - n)}. */
    public Stop reverseStep(long n) {
        if (n < 0) throw new IllegalArgumentException("n must be >= 0");
        return goTo(Math.max(0, cpu.instret() - n));
    }

    /**
     * Moves back to the most recent earlier point where {@link #resume} would have stopped for a
     * breakpoint or watchpoint, or to the oldest checkpoint ({@link Reason#START_OF_HISTORY}).
     */
    public Stop reverseContinue() {
        long now = cpu.cycles();
        int i = checkpoints.size() - 1;
        while (i > 0 && checkpoints.get(i).cycles >= now) i--;
        for (; i >= 0; i--) {
            Checkpoint cp = checkpoints.get(i);
            if (cp.cycles >= now) continue;
            long end = i + 1 < checkpoints.size() ? Math.min(checkpoints.get(i + 1).cycles, now) : now;
            restore(cp);
            long found = -1;
            Reason why = null;
            WatchHit hit = null;
            while (cpu.cycles() < end) { // scans the boundaries in (cp, end], excluding now
                long pc0 = cpu.pc(), i0 = cpu.instret();
                watchHit = null;
                if (!stepOnce() || cpu.cycles() >= now) break;
                if (watchHit != null) {
                    found = cpu.cycles();
                    why = Reason.WATCHPOINT;
                    hit = watchHit;
                } else if (breakpointHit(pc0, i0)) {
                    found = cpu.cycles();
                    why = Reason.BREAKPOINT;
                    hit = null;
                }
            }
            if (found >= 0) {
                seekCycles(found);
                return new Stop(why, cpu.instret(), cpu.cycles(), cpu.pc(), hit);
            }
        }
        restore(checkpoints.getFirst());
        return stop(Reason.START_OF_HISTORY);
    }

    // ---- host input and edits ----

    public void pressKey(int code) { input(InputKind.KEY_PRESS, code, 0); }
    public void releaseKey(int code) { input(InputKind.KEY_RELEASE, code, 0); }
    public void moveMouse(int x, int y) { input(InputKind.MOUSE_MOVE, x, y); }
    public void pressMouseButton(int button) { input(InputKind.MOUSE_PRESS, button, 0); }
    public void releaseMouseButton(int button) { input(InputKind.MOUSE_RELEASE, button, 0); }

    /** Offers a byte to the UART receiver; false if its FIFO was full (the attempt is still logged). */
    public boolean uartReceive(int b) { return input(InputKind.UART_RX, b & 0xFF, 0); }

    /**
     * Applies a host change to machine state (registers, memory, devices) at the current point. Like
     * new input, this discards the recorded future. A checkpoint is taken right after the change;
     * replay switches to it when it reaches this point, and it is never thinned away.
     */
    public void edit(Runnable change) {
        truncateFuture();
        change.run();
        addCheckpoint(true);
    }

    private boolean input(InputKind kind, int a, int b) {
        if (kind != InputKind.UART_RX && computer == null) throw new IllegalStateException("a plain RiscvMachine has no keyboard or mouse");
        truncateFuture();
        InputEvent e = new InputEvent(cpu.cycles(), cpu.instret(), kind, a, b);
        boolean taken = apply(e);
        events.add(e);
        nextEvent++;
        enforceBudget();
        return taken;
    }

    private boolean apply(InputEvent e) {
        switch (e.kind) {
            case KEY_PRESS -> computer.keyboard().press(e.a);
            case KEY_RELEASE -> computer.keyboard().release(e.a);
            case MOUSE_MOVE -> computer.mouse().move(e.a, e.b);
            case MOUSE_PRESS -> computer.mouse().press(e.a);
            case MOUSE_RELEASE -> computer.mouse().release(e.a);
            case UART_RX -> { return machine.uart().receive(e.a); }
        }
        return true;
    }

    /** Forgets logged input not yet delivered and checkpoints after the current point. */
    private void truncateFuture() {
        long now = cpu.cycles();
        events.subList((int) (nextEvent - eventBase), events.size()).clear();
        while (checkpoints.size() > 1 && checkpoints.getLast().cycles > now) removeCheckpoint(checkpoints.size() - 1);
    }

    // ---- inspection ----

    /** Recently retired instructions, oldest first. */
    public List<TraceEntry> trace() { return trace.list(); }

    /** Recent trap entries and returns, oldest first. */
    public List<TrapEntry> trapTrace() { return traps.list(); }

    /** Logged host input from the oldest checkpoint on (including input ahead of the current point). */
    public List<InputEvent> inputLog() { return List.copyOf(events); }

    /** Instruction counts of the checkpoints, oldest first. */
    public List<Long> checkpointInstrets() { return checkpoints.stream().map(Checkpoint::instret).toList(); }

    /** The oldest instruction count still reachable. */
    public long historyStart() { return checkpoints.getFirst().instret; }

    /** Approximate heap bytes used by checkpoints (shared pages counted once), the input log and the trace buffers. */
    public long bytesUsed() { return checkpointBytes + EVENT_BYTES * events.size() + traceBytes(); }

    private long traceBytes() { return TRACE_ENTRY_BYTES * ((long) trace.capacity() + traps.capacity()); }

    // ---- machinery ----

    private Stop forward(long maxSteps, boolean honorStops, BooleanSupplier done) {
        for (long n = 0; n < maxSteps; n++) {
            long pc0 = cpu.pc(), i0 = cpu.instret();
            watchHit = null;
            if (!stepOnce()) return stop(cpu.isHalted() ? Reason.HALTED : Reason.IDLE);
            if (honorStops && watchHit != null) return stop(Reason.WATCHPOINT);
            if (honorStops && breakpointHit(pc0, i0)) return stop(Reason.BREAKPOINT);
            if (done.getAsBoolean()) return stop(Reason.STEPPED);
            if (cpu.isHalted()) return stop(Reason.HALTED);
        }
        return stop(Reason.LIMIT);
    }

    /** A breakpoint stops at its pc unless the last step neither moved the pc nor retired (an idle wait). */
    private boolean breakpointHit(long pc0, long instret0) {
        return !breakpoints.isEmpty() && breakpoints.contains(cpu.pc()) && (cpu.pc() != pc0 || cpu.instret() != instret0);
    }

    private Stop stop(Reason r) { return new Stop(r, cpu.instret(), cpu.cycles(), cpu.pc(), r == Reason.WATCHPOINT ? watchHit : null); }

    /** Delivers due input, then performs one machine step. Returns false if the machine could not advance. */
    private boolean stepOnce() {
        while (nextEvent < eventBase + events.size()) {
            InputEvent e = events.get((int) (nextEvent - eventBase));
            if (e.cycles > cpu.cycles()) break;
            apply(e);
            nextEvent++;
        }
        long before = cpu.cycles();
        if (computer != null) computer.run(1);
        else machine.run(1);
        for (RiscvCpu.TrapEvent e : pendingTraps) traps.add(new TrapEntry(cpu.instret(), cpu.cycles(), e));
        pendingTraps.clear();
        if (cpu.cycles() == before) return false;
        Checkpoint edited = edits.isEmpty() ? null : edits.get(cpu.cycles());
        if (edited != null) restore(edited); // replaying through a host edit: continue in the edited state
        Checkpoint last = checkpoints.getLast();
        if (cpu.cycles() > last.cycles && cpu.instret() - last.instret >= cfg.checkpointInterval) addCheckpoint(false);
        return true;
    }

    /** Goes to the step boundary with exactly {@code cycles} (one that lies in the recorded history). */
    private void seekCycles(long cycles) {
        int i = checkpoints.size() - 1;
        while (i > 0 && checkpoints.get(i).cycles > cycles) i--;
        restore(checkpoints.get(i));
        forward(cfg.operationStepLimit, false, () -> cpu.cycles() >= cycles);
    }

    private void restore(Checkpoint cp) {
        if (computer != null) computer.restore((RiscvComputer.Snapshot) cp.state);
        else machine.restore((RiscvMachine.Snapshot) cp.state);
        nextEvent = cp.events;
        pendingTraps.clear();
        trace.dropNewestWhile(e -> e.cycles > cp.cycles);
        traps.dropNewestWhile(e -> e.cycles > cp.cycles);
    }

    private void addCheckpoint(boolean edit) {
        Checkpoint prev = checkpoints.isEmpty() ? null : checkpoints.getLast();
        Stateful.State p = prev == null ? null : prev.state;
        Stateful.State s = computer != null ? computer.snapshot((RiscvComputer.Snapshot) p) : machine.snapshot((RiscvMachine.Snapshot) p);
        Checkpoint cp = new Checkpoint(cpu.cycles(), cpu.instret(), nextEvent, s, edit);
        checkpoints.add(cp);
        if (edit) edits.put(cp.cycles, cp);
        checkpointBytes += s.bytesExcluding(p, null);
        enforceBudget();
    }

    /** Pages are shared only between neighbours, so removing one frees exactly what neither neighbour shares. */
    private void removeCheckpoint(int i) {
        Stateful.State p = i > 0 ? checkpoints.get(i - 1).state : null;
        Stateful.State q = i + 1 < checkpoints.size() ? checkpoints.get(i + 1).state : null;
        Checkpoint cp = checkpoints.remove(i);
        checkpointBytes -= cp.state.bytesExcluding(p, q);
        if (cp.edit) edits.remove(cp.cycles, cp);
    }

    /**
     * Thins checkpoints so that spacing grows with age: removes the middle checkpoint whose removal
     * leaves the smallest gap relative to its age; edit checkpoints are kept. When nothing else can
     * go, the oldest checkpoint goes and history shrinks.
     */
    private void enforceBudget() {
        while (bytesUsed() > cfg.memoryBudget && checkpoints.size() > 1) {
            int best = -1;
            double bestScore = Double.MAX_VALUE;
            long now = cpu.instret();
            for (int i = 1; i < checkpoints.size() - 1; i++) {
                if (checkpoints.get(i).edit) continue;
                double gap = checkpoints.get(i + 1).instret - checkpoints.get(i - 1).instret;
                double score = gap / (now - checkpoints.get(i).instret + 1.0);
                if (score < bestScore) {
                    bestScore = score;
                    best = i;
                }
            }
            if (best < 0) {
                removeCheckpoint(0);
                long keep = checkpoints.getFirst().events;
                events.subList(0, (int) (keep - eventBase)).clear();
                eventBase = keep;
                continue;
            }
            removeCheckpoint(best);
        }
    }

    private void observe(long pa, int size, boolean write) {
        if (watchHit != null || watchpoints.isEmpty()) return;
        for (Watchpoint w : watchpoints)
            if (w.matches(pa, size, write)) {
                watchHit = new WatchHit(w, pa, size, write, cpu.pc());
                return;
            }
    }

    private void retired(ExecutionListener.Retired r) {
        int raw = (int) r.raw(), op = raw & 0x7F, rd = (raw >>> 7) & 31, rs1 = (raw >>> 15) & 31;
        lastWasCall = (op == 0x6F || op == 0x67) && (rd == 1 || rd == 5);
        if (lastWasCall) callDepth++;
        else if (op == 0x67 && rd == 0 && (rs1 == 1 || rs1 == 5)) callDepth--;
        if (trace.capacity() == 0) return;
        int dest = writesRd(raw) ? rd : 0;
        trace.add(new TraceEntry(cpu.instret(), cpu.cycles(), r.pc(), r.raw(), dest, dest == 0 ? 0 : cpu.reg(dest),
                r.memAddr(), r.memSize(), r.memWrite()));
    }

    private static boolean writesRd(int raw) {
        return switch (raw & 0x7F) {
            case 0x37, 0x17, 0x6F, 0x67, 0x03, 0x13, 0x33, 0x1B, 0x3B, 0x2F -> true;
            case 0x73 -> ((raw >>> 12) & 7) != 0; // CSR instructions
            default -> false;
        };
    }
}
