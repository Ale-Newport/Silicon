package io.github.alenewport.silicon.perf.pipeline;

import io.github.alenewport.silicon.mem.cache.CacheHierarchy;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.branch.Btb;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.TreeMap;

/**
 * <b>Experimental</b> out-of-order model in the Tomasulo/ROB style, computed per instruction with a
 * reservation table rather than simulated cycle by cycle.
 *
 * <ul>
 *   <li>Dispatch (rename into ROB and issue window) is in order, {@code width} per cycle, starting
 *       in cycle {@code frontEndDepth}; it waits for a free ROB entry (freed the cycle after its
 *       instruction commits) and a free window entry (freed the cycle after its instruction issues).
 *   <li>Renaming removes WAR and WAW hazards; only true dependencies delay issue. An instruction
 *       issues at the earliest cycle after dispatch when its sources are ready, an appropriate unit
 *       is free and fewer than {@code width} instructions issued that cycle. Older instructions
 *       reserve units first, so selection is oldest-first.
 *   <li>Commit is in order, {@code width} per cycle, no earlier than the cycle the result is ready.
 *   <li>Memory disambiguation is perfect (loads never wait for older stores) and data cache misses
 *       are non-blocking with unlimited outstanding misses: they only lengthen the load.
 *   <li>A resolve-time redirect restarts dispatch {@code frontEndDepth} cycles after the
 *       instruction's result; wrong-path work is not modelled beyond that bubble.
 * </ul>
 *
 * Stall cycles count dispatch delays by cause (control, I-cache, ROB full, window full).
 */
public final class OutOfOrderPipeline extends PipelineModel {
    public record Config(int width, int frontEndDepth, int robSize, int windowSize, FunctionalUnits units) {
        public Config {
            if (width < 1 || width > 64) throw new IllegalArgumentException("width must be 1..64");
            if (frontEndDepth < 1) throw new IllegalArgumentException("frontEndDepth must be >= 1");
            if (robSize < 1 || windowSize < 1) throw new IllegalArgumentException("ROB and window sizes must be >= 1");
            Objects.requireNonNull(units, "units");
        }

        /** 2-wide, 32-entry ROB, 16-entry window, default units. */
        public static final Config DEFAULT = new Config(2, 2, 32, 16, FunctionalUnits.DEFAULT);
    }

    private static final int TOTAL = 4; // reservation slot counting issues per cycle

    private final Config cfg;
    private final long[] ready = new long[32], busy = new long[4];
    private final ArrayDeque<Long> rob = new ArrayDeque<>();
    private final PriorityQueue<Long> window = new PriorityQueue<>();
    private final TreeMap<Long, int[]> reserved = new TreeMap<>();
    private long lastDispatch = -1, lastCommit = -1, floor;
    private StallCause floorCause = StallCause.CONTROL;
    private int dispatched, committed;

    public OutOfOrderPipeline(Config cfg, BranchPredictor predictor, Btb btb, CacheHierarchy memory) {
        super(predictor, btb, memory);
        this.cfg = Objects.requireNonNull(cfg, "cfg");
    }

    @Override public String name() { return "out-of-order (experimental), " + cfg.width() + "-wide"; }
    @Override public long cycles() { return lastCommit + 1; }
    @Override protected Map<String, Double> fuUtilization() { return cfg.units().utilization(busy, cycles()); }

    @Override
    protected void step(Insn in, Retired r, Redirect redirect, int fetchStall, int dataStall) {
        FunctionalUnits.Type ty = FunctionalUnits.typeOf(in.kind());
        int lat = cfg.units().latency(in.kind()) + (in.isMemory() ? dataStall : 0);

        long d = lastDispatch < 0 ? cfg.frontEndDepth() : lastDispatch + (dispatched >= cfg.width() ? 1 : 0);
        if (floor > d) {
            stalls.merge(floorCause, floor - d, Long::sum);
            d = floor;
        }
        if (fetchStall > 0) {
            stalls.merge(StallCause.ICACHE, (long) fetchStall, Long::sum);
            d += fetchStall;
        }
        if (rob.size() == cfg.robSize()) d = delay(d, rob.pollFirst() + 1, StallCause.ROB_FULL);
        while (!window.isEmpty() && window.peek() < d) window.poll();
        while (window.size() >= cfg.windowSize()) {
            d = delay(d, window.poll() + 1, StallCause.WINDOW_FULL);
            while (!window.isEmpty() && window.peek() < d) window.poll();
        }
        if (d > lastDispatch) {
            lastDispatch = d;
            dispatched = 0;
        }
        dispatched++;
        reserved.headMap(d, true).clear(); // nothing can issue at or before this dispatch any more

        long t = d + 1;
        for (int src : new int[] {in.rs1(), in.rs2()}) if (src != 0) t = Math.max(t, ready[src]);
        int span = ty == FunctionalUnits.Type.DIV ? lat : 1;
        while (!free(ty, t, span)) t++;
        for (long c = t; c < t + span; c++) reserved.computeIfAbsent(c, k -> new int[5])[ty.ordinal()]++;
        reserved.get(t)[TOTAL]++;
        busy[ty.ordinal()] += span;
        window.add(t);

        long done = t + lat;
        if (in.rd() != 0) ready[in.rd()] = done;
        long c = Math.max(done, lastCommit);
        if (c == lastCommit && committed >= cfg.width()) c++;
        if (c > lastCommit) {
            lastCommit = c;
            committed = 0;
        }
        committed++;
        rob.addLast(c);

        switch (redirect) {
            case NONE -> { }
            case TAKEN -> raise(d + 1);
            case DECODE -> raise(d + 2);
            case RESOLVE -> raise(done + cfg.frontEndDepth());
        }
    }

    private long delay(long d, long until, StallCause c) {
        if (until <= d) return d;
        stalls.merge(c, until - d, Long::sum);
        return until;
    }

    private void raise(long f) {
        if (f > floor) {
            floor = f;
            floorCause = StallCause.CONTROL;
        }
    }

    private boolean free(FunctionalUnits.Type ty, long t, int span) {
        int[] first = reserved.get(t);
        if (first != null && first[TOTAL] >= cfg.width()) return false;
        for (long c = t; c < t + span; c++) {
            int[] r = reserved.get(c);
            if (r != null && r[ty.ordinal()] >= cfg.units().count(ty)) return false;
        }
        return true;
    }
}
