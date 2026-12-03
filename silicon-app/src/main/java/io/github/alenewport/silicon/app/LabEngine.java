package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.cc.Diagnostic;
import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.elf.LinkedImage;
import io.github.alenewport.silicon.elf.Linker;
import io.github.alenewport.silicon.mem.cache.Cache;
import io.github.alenewport.silicon.mem.cache.CacheConfig;
import io.github.alenewport.silicon.mem.cache.CacheHierarchy;
import io.github.alenewport.silicon.os.SiliconOs;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.branch.Btb;
import io.github.alenewport.silicon.perf.lab.LabConfig;
import io.github.alenewport.silicon.perf.lab.PerfLab;
import io.github.alenewport.silicon.perf.lab.Table;
import io.github.alenewport.silicon.perf.pipeline.InOrderPipeline;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * The performance lab's worker: runs workloads through {@link PerfLab} on one background thread and
 * publishes immutable {@link State}s. Workloads are the bundled SiliconC examples (bare metal, from
 * reset to power-off) and the SiliconOS guest benchmarks (the whole system, from the shell prompt of
 * an already booted computer until the shell exits; booting is not measured).
 */
final class LabEngine implements AutoCloseable {
    /** Instructions shown in the pipeline diagram. */
    static final int WINDOW = 24;
    /** Latest diagram window start (the model keeps a timing record for every instruction before it). */
    static final long MAX_WINDOW_START = 200_000;
    private static final int EXAMPLE_RAM = 4 << 20;
    private static final List<String> STDLIB = List.of("lib/string.sc", "lib/fmt.sc", "lib/uart.sc", "lib/csr.sc");

    /** {@code os}: a SiliconOS benchmark program; otherwise a SiliconC example. */
    record Workload(String name, boolean os) {
        @Override public String toString() { return os ? name + " (SiliconOS)" : name + " (SiliconC, bare metal)"; }
    }

    static final List<Workload> WORKLOADS = List.of(
            new Workload("fib", false), new Workload("factorial", false), new Workload("sort", false), new Workload("bsearch", false),
            new Workload("matmul", false), new Workload("strings", false), new Workload("sieve", false), new Workload("rle", false),
            new Workload("bfs", false), new Workload("linkedlist", false),
            new Workload("bench_arith", true), new Workload("bench_sort", true), new Workload("bench_matmul", true),
            new Workload("bench_recurse", true), new Workload("bench_compress", true), new Workload("bench_image", true),
            new Workload("bench_graph", true), new Workload("bench_parallel", true));

    /** A sweep the UI offers: one axis over a fixed list of values. */
    record Sweep(String title, PerfLab.Axis<?> axis) {
        @Override public String toString() { return title; }
    }

    static final List<Sweep> SWEEPS = List.of(
            new Sweep("L1D size (KiB)", new PerfLab.Axis<>("l1dKiB", List.of(1, 2, 4, 8, 16, 32, 64),
                    (c, v) -> c.withMemory(c.memory().withL1d(resize(requireL1d(c), (long) v << 10, requireL1d(c).ways()))))),
            new Sweep("L1D associativity", new PerfLab.Axis<>("l1dWays", List.of(1, 2, 4, 8, 16),
                    (c, v) -> c.withMemory(c.memory().withL1d(resize(requireL1d(c), requireL1d(c).sizeBytes(), v))))),
            new Sweep("Branch predictor", new PerfLab.Axis<>("predictor", List.of(BranchPredictor.Kind.values()),
                    (c, v) -> c.withBranch(new LabConfig.Branch(v, predictorSize(v, c.branch().kind() == BranchPredictor.Kind.GSHARE
                            ? 1 << c.branch().size() : c.branch().size()), c.branch().btbEntries())))),
            new Sweep("Pipeline model", new PerfLab.Axis<>("model", List.of(LabConfig.Model.values()),
                    (c, v) -> c.withCore(c.core().withModel(v)))),
            new Sweep("Forwarding", new PerfLab.Axis<>("forwarding", List.of(true, false),
                    (c, v) -> c.withCore(c.core().withForwarding(v)))),
            new Sweep("Memory latency (cycles)", new PerfLab.Axis<>("memoryLatency", List.of(25, 50, 100, 200, 400),
                    (c, v) -> c.withMemory(c.memory().withMemoryLatency(v)))));

    /** One cache level's final contents: every line (set, way, valid, dirty, tag, recency). */
    record CacheView(String name, int sets, int ways, int lineBytes, List<Cache.LineState> lines, Cache.Stats stats) { }

    /** The 5-stage pipeline timings of instructions [{@code start}, start + WINDOW) and the caches at the end of the run. */
    record Detail(String workload, long start, List<InOrderPipeline.Timing> window, List<CacheView> caches) { }

    /** What the UI may read; tables accumulate single runs while their columns match. */
    record State(long serial, boolean busy, String status, Table guest, Table host, Detail detail, String output, String error) { }

    private final ExecutorService worker = daemon("silicon-lab"), io = daemon("silicon-lab-io");
    private State state = new State(0, false, "Pick a workload and a configuration, then Run or Sweep.", null, null, null, "", null);
    private final Map<String, LinkedImage> examples = new HashMap<>();
    private RiscvComputer.Snapshot booted;
    private byte[] disk;

    synchronized State state() { return state; }

    private synchronized void update(UnaryOperator<State> f) {
        State s = f.apply(state);
        state = new State(state.serial() + 1, s.busy(), s.status(), s.guest(), s.host(), s.detail(), s.output(), s.error());
    }

    private static ExecutorService daemon(String name) {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    /** Runs one configuration, adds its row to the tables, and records the pipeline window starting at instruction {@code windowStart}. */
    void run(Workload w, LabConfig cfg, long windowStart) {
        job("Running " + w.name() + "...", () -> {
            AtomicReference<RiscvMachine> lastMachine = new AtomicReference<>();
            Supplier<RiscvMachine> program = program(w, lastMachine);
            PerfLab.SweepResult r = PerfLab.sweep(program, cfg, List.of(workloadAxis(w), configAxis(cfg)));
            String output = ComputerEngine.renderTerminal(lastMachine.get().uart().output());
            Detail d = detail(w, program, cfg, Math.clamp(windowStart, 0, MAX_WINDOW_START));
            PerfLab.Result res = r.runs().getFirst();
            update(s -> new State(0, false, String.format("%s: %,d instructions, %,d cycles (%s).", w.name(), res.instructions(), res.totalCycles(),
                    res.stop()), append(s.guest(), r.guest()), append(s.host(), r.host()), d, tail(output, 14), null));
        });
    }

    /** Runs every value of {@code sweep} on top of {@code cfg}; the tables then hold just this sweep. */
    void sweep(Workload w, LabConfig cfg, Sweep sweep) {
        job("Sweeping " + sweep.title() + " on " + w.name() + " (" + sweep.axis().values().size() + " runs)...", () -> {
            PerfLab.SweepResult r = PerfLab.sweep(program(w, new AtomicReference<>()), cfg, List.of(workloadAxis(w), sweep.axis()));
            update(s -> new State(0, false, "Swept " + sweep.title() + " on " + w.name() + ": " + r.runs().size() + " runs.", r.guest(), r.host(),
                    s.detail(), s.output(), null));
        });
    }

    void clear() { job("Clearing...", () -> update(s -> new State(0, false, "Cleared the results.", null, null, null, "", null))); }

    /** Writes {@code table} as CSV or JSON on a background thread. */
    void export(Table table, Path file, boolean json) {
        io.execute(() -> {
            try {
                Files.writeString(file, json ? table.toJson() : table.toCsv(), StandardCharsets.UTF_8);
                update(s -> new State(0, s.busy(), "Exported " + table.rows().size() + " rows to " + file.getFileName() + ".", s.guest(), s.host(),
                        s.detail(), s.output(), null));
            } catch (IOException e) {
                update(s -> new State(0, s.busy(), s.status(), s.guest(), s.host(), s.detail(), s.output(), "Cannot export: " + e.getMessage()));
            }
        });
    }

    /** Waits until every job sent so far has finished (for tests). */
    void sync() {
        try {
            worker.submit(() -> { }).get(120, TimeUnit.SECONDS);
            io.submit(() -> { }).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("lab thread is not responding", e);
        }
    }

    @Override
    public void close() {
        worker.shutdownNow();
        io.shutdownNow();
    }

    private void job(String status, Runnable r) {
        update(s -> new State(0, true, status, s.guest(), s.host(), s.detail(), s.output(), null));
        worker.execute(() -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                String msg = e instanceof IllegalArgumentException || e instanceof IllegalStateException ? e.getMessage() : e.toString();
                update(s -> new State(0, false, "The job failed.", s.guest(), s.host(), s.detail(), s.output(), msg));
            }
        });
    }

    // ---- configurations ------------------------------------------------------------------------

    private static CacheConfig requireL1d(LabConfig c) {
        if (c.memory().l1d() == null) throw new IllegalArgumentException("This sweep needs caches: turn the caches on first.");
        return c.memory().l1d();
    }

    /** A copy of {@code c} with another size and associativity. */
    static CacheConfig resize(CacheConfig c, long size, int ways) {
        return new CacheConfig(c.name(), size, c.lineBytes(), ways, c.policy(), c.writeBack(), c.writeAllocate(), c.latency(), c.seed());
    }

    /** {@link LabConfig.Branch#size()} for a predictor with {@code entries} table entries (history bits for gshare). */
    static int predictorSize(BranchPredictor.Kind kind, int entries) {
        return kind == BranchPredictor.Kind.GSHARE ? 31 - Integer.numberOfLeadingZeros(Math.max(1, entries)) : entries;
    }

    private static PerfLab.Axis<String> workloadAxis(Workload w) { return new PerfLab.Axis<>("workload", List.of(w.name()), (c, v) -> c); }

    /** A one-value axis naming the configuration, so single runs with different settings tell apart. */
    private static PerfLab.Axis<String> configAxis(LabConfig cfg) { return new PerfLab.Axis<>("config", List.of(describe(cfg)), (c, v) -> c); }

    /** A short description of {@code c}: core, branch prediction, caches, memory latency and TLB. */
    static String describe(LabConfig c) {
        LabConfig.Core core = c.core();
        LabConfig.Branch b = c.branch();
        LabConfig.Memory m = c.memory();
        List<String> parts = new ArrayList<>();
        parts.add(switch (core.model()) {
            case IN_ORDER -> core.forwarding() ? "in-order" : "in-order no forwarding";
            case SUPERSCALAR -> core.width() + "-wide superscalar";
            case OUT_OF_ORDER -> core.width() + "-wide out-of-order";
        });
        parts.add("mul " + core.mulLatency() + " div " + core.divLatency());
        parts.add(switch (b.kind()) {
            case STATIC_NOT_TAKEN -> "static not-taken";
            case STATIC_BTFN -> "static BTFN";
            case ONE_BIT -> "one-bit " + b.size();
            case TWO_BIT -> "two-bit " + b.size();
            case GSHARE -> "gshare " + b.size() + "-bit history";
        });
        parts.add(b.btbEntries() == 0 ? "no BTB" : "BTB " + b.btbEntries());
        if (m.l1d() == null) parts.add("no caches");
        else {
            String l1d = cache(m.l1d()), l1i = cache(m.l1i());
            parts.add((l1i.equals(l1d) ? "L1 " + l1d : "L1I " + l1i + " L1D " + l1d) + " " + m.l1d().lineBytes() + "B lines");
            parts.add(m.l2() == null ? "no L2" : "L2 " + cache(m.l2()));
        }
        parts.add("memory " + m.memoryLatency());
        parts.add(m.tlbEntries() == 0 ? "no TLB" : "TLB " + m.tlbEntries());
        return String.join(", ", parts);
    }

    private static String cache(CacheConfig c) {
        return (c.sizeBytes() % 1024 == 0 ? (c.sizeBytes() >> 10) + "K" : c.sizeBytes() + "B") + " " + c.ways() + "-way";
    }

    private static Table append(Table a, Table b) {
        if (a == null || !a.columns().equals(b.columns())) return b;
        List<List<Object>> rows = new ArrayList<>(a.rows());
        rows.addAll(b.rows());
        return new Table(a.columns(), rows);
    }

    private static String tail(String text, int lines) {
        String[] l = text.split("\n", -1);
        return String.join("\n", List.of(l).subList(Math.max(0, l.length - lines), l.length));
    }

    // ---- workloads (worker thread) -----------------------------------------------------------

    /** Supplies a fresh machine about to run {@code w}; remembers the last one so its output can be read. */
    private Supplier<RiscvMachine> program(Workload w, AtomicReference<RiscvMachine> last) {
        if (w.os()) {
            if (booted == null) {
                disk = SiliconOs.buildDisk();
                RiscvComputer c = SiliconOs.newComputer(disk);
                for (int i = 0; i < 200 && !new String(c.machine().uart().output(), StandardCharsets.ISO_8859_1).endsWith("$ "); i++) c.run(50_000);
                if (!new String(c.machine().uart().output(), StandardCharsets.ISO_8859_1).endsWith("$ ")) throw new IllegalStateException("SiliconOS did not boot");
                booted = c.snapshot();
            }
            return () -> {
                RiscvComputer c = SiliconOs.newComputer(disk);
                c.restore(booted);
                type(c, w.name() + "\n");
                type(c, "exit\n"); // waits in the console buffer; the shell powers off after the benchmark
                last.set(c.machine());
                return c.machine();
            };
        }
        LinkedImage img = examples.computeIfAbsent(w.name(), LabEngine::compile);
        return () -> {
            RiscvMachine m = new RiscvMachine(32, EXAMPLE_RAM);
            m.loadBinary(img.image());
            m.cpu().reset(img.entry());
            last.set(m);
            return m;
        };
    }

    /** Offers {@code text} to the UART (at most 16 bytes) and runs until the kernel has taken it into its console buffer. */
    private static void type(RiscvComputer c, String text) {
        for (char ch : text.toCharArray()) c.machine().uart().receive(ch);
        for (int i = 0; i < 1000 && c.machine().uart().rxFree() < 16; i++) c.run(100);
    }

    private static LinkedImage compile(String name) {
        List<Source> sources = new ArrayList<>();
        sources.add(Source.resource("examples/" + name + ".sc"));
        for (String lib : STDLIB) sources.add(Source.resource(lib));
        SiliconC.Result r = SiliconC.compile(sources, SiliconC.Options.O1.withBareMetal((int) (RiscvMachine.RAM_BASE + EXAMPLE_RAM),
                (int) RiscvMachine.SYSCON_BASE));
        if (!r.ok()) throw new IllegalStateException(name + " does not compile: " + r.errors().stream().map(Diagnostic::toString).toList());
        try (InputStream in = Source.class.getResourceAsStream("/silicon/cc/lib/csr.s")) {
            if (in == null) throw new IllegalStateException("missing lib/csr.s");
            return Linker.link(List.of(Assembler.assemble(name + ".s", r.assembly(), 32),
                    Assembler.assemble("lib/csr.s", new String(in.readAllBytes(), StandardCharsets.UTF_8), 32)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Runs the workload again under the 5-stage model with the configuration's predictor and caches, keeping timings and cache contents. */
    private static Detail detail(Workload w, Supplier<RiscvMachine> program, LabConfig cfg, long start) {
        RiscvMachine m = program.get();
        LabConfig.Memory mc = cfg.memory();
        CacheHierarchy caches = mc.l1i() == null ? null : new CacheHierarchy(new Cache(mc.l1i()), new Cache(mc.l1d()),
                mc.l2() == null ? List.of() : List.of(new Cache(mc.l2())), CacheHierarchy.fixedLatency(mc.memoryLatency()));
        LabConfig.Core core = cfg.core();
        InOrderPipeline p = new InOrderPipeline(new InOrderPipeline.Config(core.forwarding(), InOrderPipeline.Stage.EX, false, core.mulLatency(),
                core.divLatency(), (int) (start + WINDOW)), predictor(cfg.branch()), cfg.branch().btbEntries() == 0 ? null : new Btb(cfg.branch().btbEntries()), caches);
        m.cpu().addListener(p);
        m.run(cfg.maxSteps());
        List<InOrderPipeline.Timing> t = p.timings();
        List<CacheView> views = new ArrayList<>();
        if (caches != null)
            for (Cache c : caches.levels()) {
                CacheConfig cc = c.config();
                views.add(new CacheView(cc.name(), cc.sets(), cc.ways(), cc.lineBytes(), c.lines(), c.stats()));
            }
        return new Detail(w.name(), start, List.copyOf(t.subList((int) Math.min(start, t.size()), t.size())), List.copyOf(views));
    }

    private static BranchPredictor predictor(LabConfig.Branch b) {
        return switch (b.kind()) {
            case STATIC_NOT_TAKEN -> BranchPredictor.staticNotTaken();
            case STATIC_BTFN -> BranchPredictor.btfn();
            case ONE_BIT -> BranchPredictor.oneBit(b.size());
            case TWO_BIT -> BranchPredictor.twoBit(b.size());
            case GSHARE -> BranchPredictor.gshare(b.size());
        };
    }
}
