package io.github.alenewport.silicon.perf.pipeline;

import io.github.alenewport.silicon.mem.cache.CacheHierarchy;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.branch.Btb;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

/**
 * N-wide in-order issue model. Instructions issue in program order, up to {@code width} per cycle
 * and within functional-unit limits, once their sources are ready (full bypassing: a result can be
 * used {@code latency} cycles after its producer issued). The first instruction issues in cycle
 * {@code frontEndDepth}; the run ends one writeback cycle after the last result.
 *
 * <p>Front end: a correctly predicted taken transfer ends the issue group; a decode redirect costs
 * one bubble; a resolve-time redirect restarts issue {@code frontEndDepth} cycles after the
 * instruction's result. Cache misses are blocking: a data access stall holds all later issue, an
 * instruction fetch stall delays its instruction.
 *
 * <p>Stall cycles count how far each instruction's issue slipped past the earliest cycle its
 * in-order predecessor and the issue width allowed, by cause.
 */
public final class SuperscalarPipeline extends PipelineModel {
    public record Config(int width, int frontEndDepth, FunctionalUnits units) {
        public Config {
            if (width < 1 || width > 64) throw new IllegalArgumentException("width must be 1..64");
            if (frontEndDepth < 1) throw new IllegalArgumentException("frontEndDepth must be >= 1");
            Objects.requireNonNull(units, "units");
        }

        public static Config of(int width) { return new Config(width, 2, FunctionalUnits.DEFAULT); }
    }

    private final Config cfg;
    private final long[] ready = new long[32], busy = new long[4], divFree;
    private final boolean[] fromLoad = new boolean[32];
    private final int[] used = new int[4];
    private long cur = -1, floor, lastResult = -1;
    private StallCause floorCause = StallCause.CONTROL;
    private int slots;

    public SuperscalarPipeline(Config cfg, BranchPredictor predictor, Btb btb, CacheHierarchy memory) {
        super(predictor, btb, memory);
        this.cfg = Objects.requireNonNull(cfg, "cfg");
        divFree = new long[cfg.units().div()];
    }

    @Override public String name() { return cfg.width() + "-wide in-order superscalar"; }
    @Override public long cycles() { return lastResult + 1; }
    @Override protected Map<String, Double> fuUtilization() { return cfg.units().utilization(busy, cycles()); }

    @Override
    protected void step(Insn in, Retired r, Redirect redirect, int fetchStall, int dataStall) {
        FunctionalUnits.Type ty = FunctionalUnits.typeOf(in.kind());
        int lat = cfg.units().latency(in.kind()) + (in.isMemory() ? dataStall : 0);
        long t = cur < 0 ? cfg.frontEndDepth() : cur + (slots >= cfg.width() ? 1 : 0);
        if (floor > t) {
            stalls.merge(floorCause, floor - t, Long::sum);
            t = floor;
        }
        if (fetchStall > 0) {
            stalls.merge(StallCause.ICACHE, (long) fetchStall, Long::sum);
            t += fetchStall;
        }
        for (int src : new int[] {in.rs1(), in.rs2()})
            if (src != 0 && ready[src] > t) {
                stalls.merge(fromLoad[src] ? StallCause.LOAD_USE : StallCause.RAW, ready[src] - t, Long::sum);
                t = ready[src];
            }
        while (!fits(ty, t)) {
            stalls.merge(StallCause.STRUCTURAL, 1L, Long::sum);
            t++;
        }
        if (t > cur) {
            cur = t;
            slots = 0;
            Arrays.fill(used, 0);
        }
        slots++;
        used[ty.ordinal()]++;
        busy[ty.ordinal()] += ty == FunctionalUnits.Type.DIV ? lat : 1;
        if (ty == FunctionalUnits.Type.DIV)
            for (int u = 0; u < divFree.length; u++) if (divFree[u] <= t) { divFree[u] = t + lat; break; }
        long done = t + lat;
        if (in.rd() != 0) {
            ready[in.rd()] = done;
            fromLoad[in.rd()] = in.kind() == Insn.Kind.LOAD;
        }
        lastResult = Math.max(lastResult, done);
        switch (redirect) {
            case NONE -> { }
            case TAKEN -> raise(t + 1, StallCause.CONTROL);
            case DECODE -> raise(t + 2, StallCause.CONTROL);
            case RESOLVE -> raise(done + cfg.frontEndDepth(), StallCause.CONTROL);
        }
        if (in.isMemory() && dataStall > 0) raise(t + 1 + dataStall, StallCause.DCACHE);
    }

    private void raise(long f, StallCause c) {
        if (f > floor) {
            floor = f;
            floorCause = c;
        }
    }

    private boolean fits(FunctionalUnits.Type ty, long t) {
        if (t == cur && used[ty.ordinal()] >= cfg.units().count(ty)) return false;
        if (ty != FunctionalUnits.Type.DIV) return true;
        for (long f : divFree) if (f <= t) return true;
        return false;
    }
}
