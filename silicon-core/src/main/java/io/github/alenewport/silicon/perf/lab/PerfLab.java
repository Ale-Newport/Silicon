package io.github.alenewport.silicon.perf.lab;

import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.mem.cache.Cache;
import io.github.alenewport.silicon.mem.cache.CacheHierarchy;
import io.github.alenewport.silicon.mem.cache.ReplacementPolicy;
import io.github.alenewport.silicon.mem.cache.Tlb;
import io.github.alenewport.silicon.perf.PerfReport;
import io.github.alenewport.silicon.perf.branch.Btb;
import io.github.alenewport.silicon.perf.pipeline.FunctionalUnits;
import io.github.alenewport.silicon.perf.pipeline.InOrderPipeline;
import io.github.alenewport.silicon.perf.pipeline.OutOfOrderPipeline;
import io.github.alenewport.silicon.perf.pipeline.PipelineModel;
import io.github.alenewport.silicon.perf.pipeline.SuperscalarPipeline;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * Performance lab backend: runs a guest program on a fresh {@link RiscvMachine} with a trace-driven
 * timing model attached and reports guest-side results (deterministic: same program and
 * configuration, same numbers) separately from host-side measurements (wall time, simulation speed,
 * heap), which vary from run to run. {@link #sweep} runs the cartesian product of configuration axes.
 * See "Performance lab" in {@code docs/memory-and-performance.md}.
 */
public final class PerfLab {
    private PerfLab() { }

    /**
     * Guest results of one run. {@code tlb} is null without a TLB. {@code totalCycles} is the timing
     * model's cycles plus TLB miss penalties (walks are assumed to block the pipeline).
     */
    public record Result(LabConfig config, RiscvMachine.StopReason stop, PerfReport report, PerfReport.CacheLevel tlb,
                         long tlbStallCycles, long totalCycles, double guestSeconds, Host host) {
        /** Instructions retired. */
        public long instructions() { return report.instructions(); }
    }

    /** Host-side measurements of one run; never part of guest results. */
    public record Host(long wallNanos, double instructionsPerSecond, long heapUsedBytes) { }

    /** One sweep dimension: a name, its values, and how a value modifies a configuration. */
    public record Axis<T>(String name, List<T> values, BiFunction<LabConfig, T, LabConfig> apply) {
        public Axis {
            if (values.isEmpty()) throw new IllegalArgumentException("axis " + name + " has no values");
            values = List.copyOf(values);
        }
    }

    /** Two tables with the same leading axis columns: deterministic guest metrics and host measurements. */
    public record SweepResult(Table guest, Table host, List<Result> runs) { }

    /** Runs the program supplied by {@code program} (a freshly built, loaded machine) under {@code cfg}. */
    public static Result run(Supplier<RiscvMachine> program, LabConfig cfg) {
        RiscvMachine m = program.get();
        LabConfig.Memory mc = cfg.memory();
        CacheHierarchy caches = mc.l1i() == null ? null : new CacheHierarchy(new Cache(mc.l1i()), new Cache(mc.l1d()),
                mc.l2() == null ? List.of() : List.of(new Cache(mc.l2())), CacheHierarchy.fixedLatency(mc.memoryLatency()));
        PipelineModel model = model(cfg, caches);
        Tlb tlb = mc.tlbEntries() == 0 ? null : new Tlb(mc.tlbEntries(), mc.tlbWays(), 4096, ReplacementPolicy.LRU, 0, mc.tlbMissPenalty());
        long[] tlbStall = {0};
        m.cpu().addListener(model);
        if (tlb != null) m.cpu().addListener(r -> {
            tlbStall[0] += tlb.access(r.pc());
            if (r.memSize() > 0) tlbStall[0] += tlb.access(r.memAddr());
        });
        long t0 = System.nanoTime();
        RiscvMachine.StopReason stop = m.run(cfg.maxSteps());
        long wall = Math.max(1, System.nanoTime() - t0);
        Runtime rt = Runtime.getRuntime();
        Host host = new Host(wall, model.instructions() * 1e9 / wall, rt.totalMemory() - rt.freeMemory());
        PerfReport report = model.report();
        long total = report.cycles() + tlbStall[0];
        return new Result(cfg, stop, report, tlb == null ? null : PerfReport.CacheLevel.of("TLB", tlb.stats()), tlbStall[0], total,
                total / cfg.clockHz(), host);
    }

    private static PipelineModel model(LabConfig cfg, CacheHierarchy caches) {
        LabConfig.Core c = cfg.core();
        Btb btb = cfg.branch().btbEntries() == 0 ? null : new Btb(cfg.branch().btbEntries());
        FunctionalUnits d = FunctionalUnits.DEFAULT;
        FunctionalUnits units = new FunctionalUnits(d.alu(), d.mem(), d.mul(), d.div(), d.aluLatency(), d.loadLatency(), d.storeLatency(),
                c.mulLatency(), c.divLatency());
        return switch (c.model()) {
            case IN_ORDER -> new InOrderPipeline(new InOrderPipeline.Config(c.forwarding(), InOrderPipeline.Stage.EX, false, c.mulLatency(),
                    c.divLatency(), 0), cfg.branch().predictor(), btb, caches);
            case SUPERSCALAR -> new SuperscalarPipeline(new SuperscalarPipeline.Config(c.width(), 2, units), cfg.branch().predictor(), btb, caches);
            case OUT_OF_ORDER -> new OutOfOrderPipeline(new OutOfOrderPipeline.Config(c.width(), 2, 32, 16, units), cfg.branch().predictor(), btb, caches);
        };
    }

    /** Runs every combination of axis values (the first axis varies slowest) on top of {@code base}. */
    public static SweepResult sweep(Supplier<RiscvMachine> program, LabConfig base, List<Axis<?>> axes) {
        List<List<Object>> settings = new ArrayList<>();
        settings.add(List.of());
        List<LabConfig> configs = new ArrayList<>(List.of(base));
        for (Axis<?> a : axes) {
            List<List<Object>> s2 = new ArrayList<>();
            List<LabConfig> c2 = new ArrayList<>();
            for (int i = 0; i < settings.size(); i++)
                for (int v = 0; v < a.values().size(); v++) {
                    List<Object> row = new ArrayList<>(settings.get(i));
                    row.add(a.values().get(v));
                    s2.add(row);
                    c2.add(apply(a, configs.get(i), v));
                }
            settings = s2;
            configs = c2;
        }
        List<String> axisNames = axes.stream().map(Axis::name).toList();
        List<String> guestCols = new ArrayList<>(axisNames), hostCols = new ArrayList<>(axisNames);
        guestCols.addAll(GUEST_COLUMNS);
        hostCols.addAll(List.of("wallMillis", "hostMips", "heapMiB"));
        List<List<Object>> guestRows = new ArrayList<>(), hostRows = new ArrayList<>();
        List<Result> runs = new ArrayList<>();
        for (int i = 0; i < configs.size(); i++) {
            Result r = run(program, configs.get(i));
            runs.add(r);
            List<Object> g = new ArrayList<>(cells(settings.get(i))), h = new ArrayList<>(cells(settings.get(i)));
            g.addAll(guestMetrics(r));
            h.addAll(List.of(r.host.wallNanos / 1e6, r.host.instructionsPerSecond / 1e6, r.host.heapUsedBytes / 1048576.0));
            guestRows.add(g);
            hostRows.add(h);
        }
        return new SweepResult(new Table(guestCols, guestRows), new Table(hostCols, hostRows), runs);
    }

    private static <T> LabConfig apply(Axis<T> a, LabConfig c, int v) { return a.apply().apply(c, a.values().get(v)); }

    /** Axis values as table cells: numbers, booleans and strings as they are, anything else by name or toString. */
    private static List<Object> cells(List<Object> values) {
        return values.stream().map(v -> v instanceof Number || v instanceof Boolean || v instanceof String ? v
                : v instanceof Enum<?> e ? e.name() : String.valueOf(v)).toList();
    }

    static final List<String> GUEST_COLUMNS = List.of("model", "stop", "instructions", "cycles", "ipc", "cpi", "guestSeconds", "stallCycles",
            "branchAccuracy", "mispredictions", "l1iHitRate", "l1dHitRate", "l2HitRate", "memoryAccesses", "avgMemoryLatency", "tlbHitRate", "tlbStallCycles",
            "energyPicojoules");

    private static List<Object> guestMetrics(Result r) {
        PerfReport p = r.report;
        List<Object> out = new ArrayList<>();
        out.add(p.model());
        out.add(r.stop.name());
        out.add(p.instructions());
        out.add(r.totalCycles);
        out.add(r.totalCycles == 0 ? 0.0 : (double) p.instructions() / r.totalCycles);
        out.add(p.instructions() == 0 ? 0.0 : (double) r.totalCycles / p.instructions());
        out.add(r.guestSeconds);
        out.add(p.totalStallCycles() + r.tlbStallCycles);
        out.add(p.branch().accuracy());
        out.add(p.branch().mispredicted());
        for (int i = 0; i < 3; i++) out.add(i < p.caches().size() ? p.caches().get(i).hitRate() : null); // L1I, L1D, L2
        out.add(p.memory() == null ? null : p.memory().accesses());
        out.add(p.memory() == null ? null : p.memory().averageLatency());
        out.add(r.tlb == null ? null : r.tlb.hitRate());
        out.add(r.tlbStallCycles);
        out.add(p.energy().totalPicojoules());
        return out;
    }
}
