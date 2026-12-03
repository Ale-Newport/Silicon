package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.lab.LabConfig;
import io.github.alenewport.silicon.perf.lab.Table;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The performance lab worker: runs, sweeps, pipeline windows, cache contents and export. */
class LabEngineTest {
    private final LabEngine lab = new LabEngine();

    @AfterEach
    void close() { lab.close(); }

    private static LabEngine.Workload workload(String name) {
        return LabEngine.WORKLOADS.stream().filter(w -> w.name().equals(name)).findFirst().orElseThrow();
    }

    private static LabEngine.Sweep sweep(String title) {
        return LabEngine.SWEEPS.stream().filter(s -> s.title().startsWith(title)).findFirst().orElseThrow();
    }

    private LabEngine.State done() {
        lab.sync();
        LabEngine.State s = lab.state();
        assertNull(s.error());
        assertFalse(s.busy());
        return s;
    }

    @Test
    void runsAnExampleAndKeepsThePipelineWindowAndCaches() {
        lab.run(workload("sieve"), LabConfig.DEFAULT, 100);
        LabEngine.State s = done();
        Table t = s.guest();
        assertEquals(1, t.rows().size());
        assertEquals("sieve", t.get(0, "workload"));
        assertEquals("HALTED", t.get(0, "stop"));
        assertTrue((Long) t.get(0, "instructions") > 10_000);
        assertEquals("in-order 5-stage", t.get(0, "model"));
        assertEquals(1, s.host().rows().size());

        LabEngine.Detail d = s.detail();
        assertEquals(100, d.start());
        assertEquals(LabEngine.WINDOW, d.window().size());
        for (var timing : d.window()) assertTrue(timing.stages().endsWith("W"), timing.stages());
        assertEquals(3, d.caches().size());
        LabEngine.CacheView l1d = d.caches().get(1);
        assertEquals("L1D", l1d.name());
        assertEquals(l1d.sets() * l1d.ways(), l1d.lines().size());
        assertTrue(l1d.lines().stream().anyMatch(l -> l.valid()));
        assertTrue(l1d.stats().accesses() > 0);

        lab.run(workload("fib"), LabConfig.DEFAULT, 0);
        assertEquals(2, done().guest().rows().size(), "runs with the same columns accumulate");
    }

    @Test
    void singleRunsRecordTheirConfiguration() {
        lab.run(workload("fib"), LabConfig.DEFAULT, 0);
        lab.run(workload("fib"), LabConfig.DEFAULT.withMemory(LabConfig.DEFAULT.memory().withMemoryLatency(400)), 0);
        Table t = done().guest();
        assertEquals(2, t.rows().size());
        assertEquals(List.of("workload", "config", "model"), t.columns().subList(0, 3));
        assertEquals("in-order, mul 3 div 20, two-bit 512, BTB 64, L1 16K 4-way 64B lines, L2 256K 8-way, memory 100, TLB 32", t.get(0, "config"));
        assertTrue(((String) t.get(1, "config")).contains("memory 400"), (String) t.get(1, "config"));
        assertTrue(t.toCsv().lines().skip(1).allMatch(l -> l.startsWith("fib,\"in-order,")), t.toCsv());
    }

    @Test
    void runsASiliconOsBenchmarkFromTheShell() {
        lab.run(workload("bench_matmul"), LabConfig.DEFAULT, 0);
        LabEngine.State s = done();
        assertEquals("HALTED", s.guest().get(0, "stop"), "the shell exits after the benchmark");
        assertTrue(s.output().contains("bench matmul:   ok"), s.output());
    }

    @Test
    void sweepsAnAxisAndExportsCsvAndJson() throws Exception {
        lab.sweep(workload("sort"), LabConfig.DEFAULT, sweep("Branch predictor"));
        Table t = done().guest();
        assertEquals(BranchPredictor.Kind.values().length, t.rows().size());
        assertEquals("STATIC_NOT_TAKEN", t.get(0, "predictor"));
        assertTrue((Long) t.get(0, "mispredictions") > (Long) t.get(3, "mispredictions"), "two-bit beats static not-taken");

        Path dir = Files.createTempDirectory("silicon-lab");
        lab.export(t, dir.resolve("r.csv"), false);
        lab.export(t, dir.resolve("r.json"), true);
        lab.sync();
        String csv = Files.readString(dir.resolve("r.csv"));
        assertTrue(csv.startsWith("workload,predictor,model,"), csv);
        assertEquals(t.rows().size() + 1, csv.lines().count());
        assertTrue(Files.readString(dir.resolve("r.json")).contains("\"predictor\": \"GSHARE\""));
        assertTrue(lab.state().status().contains("r.json"));
        Files.delete(dir.resolve("r.csv"));
        Files.delete(dir.resolve("r.json"));
        Files.delete(dir);
    }

    @Test
    void cacheSweepsNeedCachesAndBadJobsReportErrors() {
        LabConfig noCaches = LabConfig.DEFAULT.withMemory(new LabConfig.Memory(null, null, null, 100, 0, 1, 0));
        lab.sweep(workload("fib"), noCaches, sweep("L1D size"));
        lab.sync();
        assertEquals("This sweep needs caches: turn the caches on first.", lab.state().error());
        assertFalse(lab.state().busy());

        lab.sweep(workload("fib"), LabConfig.DEFAULT, sweep("L1D size"));
        assertEquals(7, done().guest().rows().size());
    }

    @Test
    void predictorSizes() {
        assertEquals(9, LabEngine.predictorSize(BranchPredictor.Kind.GSHARE, 512));
        assertEquals(512, LabEngine.predictorSize(BranchPredictor.Kind.TWO_BIT, 512));
    }
}
