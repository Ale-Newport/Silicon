package io.github.alenewport.silicon.perf.pipeline;

import static io.github.alenewport.silicon.perf.pipeline.Rv.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.mem.cache.Cache;
import io.github.alenewport.silicon.mem.cache.CacheConfig;
import io.github.alenewport.silicon.mem.cache.CacheHierarchy;
import io.github.alenewport.silicon.perf.PerfReport;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.branch.Btb;
import io.github.alenewport.silicon.perf.pipeline.InOrderPipeline.Config;
import io.github.alenewport.silicon.perf.pipeline.InOrderPipeline.Stage;
import java.util.List;
import java.util.SplittableRandom;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

class InOrderPipelineTest {
    static InOrderPipeline run(Config cfg, BranchPredictor p, Btb btb, CacheHierarchy h, Trace t) {
        return t.feed(new InOrderPipeline(cfg, p, btb, h));
    }

    static InOrderPipeline run(Config cfg, Trace t) { return run(cfg, BranchPredictor.staticNotTaken(), null, null, t); }

    static long stall(PipelineModel m, StallCause c) { return m.stallCycles().get(c); }

    static List<String> rows(InOrderPipeline p) { return p.timings().stream().map(InOrderPipeline.Timing::stages).toList(); }

    @Test
    void independentInstructionsTakeNPlusFourCycles() {
        Trace t = new Trace(0);
        for (int r = 1; r <= 5; r++) t.op(add(r, 0, 0));
        InOrderPipeline p = run(Config.CLASSIC, t);
        assertEquals(9, p.cycles());
        assertEquals(List.of("FDXMW", "FDXMW", "FDXMW", "FDXMW", "FDXMW"), rows(p));
        assertEquals(4, p.timings().get(4).fetchCycle());
        assertEquals(5, p.timings().get(1).start(Stage.WB));
        assertEquals(0, p.report().totalStallCycles());
    }

    @Test
    void loadUseStallsOneCycleWithForwarding() {
        Trace t = new Trace(0).mem(lw(1, 2, 0), 0x100).op(add(3, 1, 1)).op(add(4, 0, 0));
        InOrderPipeline p = run(Config.CLASSIC, t);
        assertEquals(8, p.cycles());
        assertEquals(List.of("FDXMW", "FD-XMW", "F-DXMW"), rows(p));
        assertEquals(1, stall(p, StallCause.LOAD_USE));
        assertEquals("""
                00000000 LOAD   FDXMW
                00000004 ALU     FD-XMW
                00000008 ALU      F-DXMW
                """, p.diagram());
    }

    @Test
    void aluResultsForwardWithoutStalls() {
        InOrderPipeline p = run(Config.CLASSIC, new Trace(0).op(add(1, 0, 0)).op(add(2, 1, 1)).op(add(3, 2, 1)));
        assertEquals(7, p.cycles());
        assertEquals(0, p.report().totalStallCycles());
    }

    @Test
    void withoutForwardingDependentsWaitForWriteback() {
        Config noFwd = Config.CLASSIC.withForwarding(false);
        InOrderPipeline p = run(noFwd, new Trace(0).op(add(1, 0, 0)).op(add(2, 1, 0)));
        assertEquals(8, p.cycles());
        assertEquals(List.of("FDXMW", "FD--XMW"), rows(p));
        assertEquals(2, stall(p, StallCause.RAW));
        p = run(noFwd, new Trace(0).mem(lw(1, 0, 0), 0).op(add(2, 1, 0)));
        assertEquals(2, stall(p, StallCause.RAW));
        assertEquals(0, stall(p, StallCause.LOAD_USE));
        assertEquals(6, run(noFwd, new Trace(0).op(add(1, 0, 0)).op(add(2, 0, 0))).cycles(), "x0 is never a dependency");
    }

    @Test
    void mispredictPenaltyDependsOnResolutionStage() {
        Trace t = new Trace(0).branch(beq(0, 0, 8), true).op(add(1, 0, 0));
        assertEquals(7, run(Config.CLASSIC.withBranchResolve(Stage.ID), t).cycles());
        InOrderPipeline ex = run(Config.CLASSIC, t);
        assertEquals(8, ex.cycles());
        assertEquals(2, stall(ex, StallCause.CONTROL));
        assertEquals(2, ex.timings().get(1).squashedBefore());
        assertEquals(3, ex.timings().get(1).fetchCycle());
        assertTrue(ex.diagram().contains("     (squashed)  **\n00000008 ALU       FDXMW"), ex.diagram());
        assertEquals(9, run(Config.CLASSIC.withBranchResolve(Stage.MEM), t).cycles());
    }

    @Test
    void branchesResolvedInDecodeNeedOperandsEarly() {
        Config id = Config.CLASSIC.withBranchResolve(Stage.ID);
        InOrderPipeline p = run(id, new Trace(0).op(add(1, 0, 0)).branch(beq(1, 0, 8), false));
        assertEquals(7, p.cycles());
        assertEquals(1, stall(p, StallCause.RAW));
        p = run(id, new Trace(0).mem(lw(1, 0, 0), 0).branch(beq(1, 0, 8), false));
        assertEquals(8, p.cycles());
        assertEquals(2, stall(p, StallCause.LOAD_USE));
        assertEquals(6, run(Config.CLASSIC, new Trace(0).op(add(1, 0, 0)).branch(beq(1, 0, 8), false)).cycles());
    }

    @Test
    void jumpsRedirectAtDecodeUnlessTheBtbKnowsTheTarget() {
        Trace t = new Trace(0);
        for (int k = 0; k < 3; k++) t.jump(0, jal(0, 0));
        assertEquals(9, run(Config.CLASSIC, t).cycles());
        InOrderPipeline withBtb = run(Config.CLASSIC, BranchPredictor.staticNotTaken(), new Btb(16), null, t);
        assertEquals(8, withBtb.cycles());
        assertEquals(1, withBtb.report().branch().redirects());
        InOrderPipeline jalr = run(Config.CLASSIC, new Trace(0).jump(0x40, jalr(0, 1, 0)).op(nop()));
        assertEquals(8, jalr.cycles(), "indirect jump resolves in EX");
        assertEquals(8, run(Config.CLASSIC, new Trace(0).jump(0x80, ecall()).op(nop())).cycles(), "trap redirects at resolution");
    }

    /** addi x1,x1,-1 ; bne x1,x0,-4 five times, then a nop: 11 instructions. */
    private static Trace loop() {
        Trace t = new Trace(0);
        for (int k = 0; k < 5; k++) t.op(addi(1, 1, -1)).branch(bne(1, 0, -4), k < 4);
        return t.op(nop());
    }

    @Test
    void predictorsChangeLoopCycleCounts() {
        assertEquals(23, run(Config.CLASSIC, loop()).cycles(), "4 taken branches x 2 bubbles");
        assertEquals(21, run(Config.CLASSIC, BranchPredictor.btfn(), null, null, loop()).cycles(), "4 decode redirects + 1 exit");
        InOrderPipeline twoBit = run(Config.CLASSIC, BranchPredictor.twoBit(16), new Btb(16), null, loop());
        assertEquals(19, twoBit.cycles(), "warm-up and exit mispredict");
        PerfReport r = twoBit.report();
        assertEquals(new PerfReport.Branch("2-bit (16)", 5, 2, 0.6, 2), r.branch());
        assertEquals(4, r.stallCycles().get("CONTROL"));
        assertEquals(11, r.instructions());
        assertEquals(6L, r.instructionMix().get("ALU"));
        assertEquals(5L, r.instructionMix().get("BRANCH"));
        assertTrue(r.energy().totalPicojoules() > 0);
        assertNull(r.memory());
    }

    @Test
    void multiCycleMultiplyOccupiesExecute() {
        Trace t = new Trace(0).op(mul(1, 2, 3)).op(add(4, 1, 0));
        InOrderPipeline p = run(Config.CLASSIC.withMulDivLatency(4, 10), t);
        assertEquals(9, p.cycles());
        assertEquals(List.of("FDXXXXMW", "FD---XMW"), rows(p));
        assertEquals(3, stall(p, StallCause.MUL_DIV));
        assertEquals(15, run(Config.CLASSIC.withMulDivLatency(4, 10), new Trace(0).op(div(1, 2, 3)).op(add(4, 1, 0))).cycles());
    }

    @Test
    void unifiedMemoryPortDelaysFetch() {
        Trace t = new Trace(0).mem(lw(1, 0, 0), 0x100).op(add(2, 0, 0)).op(add(3, 0, 0)).op(add(4, 0, 0));
        assertEquals(8, run(Config.CLASSIC, t).cycles());
        InOrderPipeline p = run(Config.CLASSIC.withUnifiedMemoryPort(true), t);
        assertEquals(9, p.cycles());
        assertEquals(1, stall(p, StallCause.STRUCTURAL));
        assertEquals(4, p.timings().get(3).fetchCycle());
    }

    @Test
    void cacheMissesStallFetchAndMemoryStages() {
        Cache i = new Cache(CacheConfig.of("L1I", 64, 16, 2)), d = new Cache(CacheConfig.of("L1D", 64, 16, 2));
        Cache l2 = new Cache(CacheConfig.of("L2", 256, 16, 4).withLatency(10));
        CacheHierarchy h = new CacheHierarchy(i, d, List.of(l2), CacheHierarchy.fixedLatency(100));
        Trace t = new Trace(0).op(add(3, 0, 0)).mem(lw(1, 0, 0x200), 0x200).op(add(2, 1, 0));
        InOrderPipeline p = run(Config.CLASSIC, BranchPredictor.staticNotTaken(), null, h, t);
        assertEquals(228, p.cycles());
        assertEquals(110, stall(p, StallCause.ICACHE));
        assertEquals(110, stall(p, StallCause.DCACHE));
        assertEquals(1, stall(p, StallCause.LOAD_USE));
        PerfReport r = p.report();
        assertEquals(List.of("L1I", "L1D", "L2"), r.caches().stream().map(PerfReport.CacheLevel::name).toList());
        assertEquals(new PerfReport.Memory(4, 111 + 1 + 1 + 111, 56.0, 2, 0), r.memory());
        assertEquals(4 * 20.0 + 2 * 100 + 2 * 2000, r.energy().componentsPicojoules().get("L1") + r.energy().componentsPicojoules().get("L2")
                + r.energy().componentsPicojoules().get("DRAM"));
    }

    @Test
    void invalidConfigurationsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> Config.CLASSIC.withBranchResolve(Stage.WB));
        assertThrows(IllegalArgumentException.class, () -> Config.CLASSIC.withMulDivLatency(0, 1));
        assertThrows(NullPointerException.class, () -> new InOrderPipeline(Config.CLASSIC, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new Config(true, Stage.EX, false, 1, 1, -1));
    }

    /** Random but valid correct-path trace over x0..x7. */
    static Trace randomTrace(long seed, int n) {
        SplittableRandom rnd = new SplittableRandom(seed);
        Trace t = new Trace(0x100000);
        for (int k = 0; k < n; k++) {
            int rd = rnd.nextInt(8), a = rnd.nextInt(8), b = rnd.nextInt(8);
            switch (rnd.nextInt(9)) {
                case 0, 1 -> t.op(add(rd, a, b));
                case 2 -> t.mem(lw(rd, a, 0), rnd.nextInt(1024) * 4L);
                case 3 -> t.mem(sw(b, a, 0), rnd.nextInt(1024) * 4L);
                case 4 -> t.op(mul(rd, a, b));
                case 5 -> t.op(div(rd, a, b));
                case 6 -> t.branch(bne(a, b, (rnd.nextInt(32) - 16) * 4), rnd.nextBoolean());
                case 7 -> t.branch(jal(rd, (rnd.nextInt(32) - 16) * 4), true);
                default -> t.jump(0x100000 + rnd.nextInt(256) * 4L, jalr(rd, a, 0));
            }
        }
        return t;
    }

    static CacheHierarchy smallHierarchy() {
        return new CacheHierarchy(new Cache(CacheConfig.of("L1I", 256, 16, 2)), new Cache(CacheConfig.of("L1D", 256, 16, 2).withLatency(2)),
                List.of(new Cache(CacheConfig.of("L2", 2048, 32, 4).withLatency(8))), CacheHierarchy.fixedLatency(60));
    }

    @Property(tries = 200)
    void stallsAccountForEveryExtraCycleAndRunsAreDeterministic(@ForAll long seed, @ForAll boolean forwarding, @ForAll Stage resolve,
                                                                @ForAll boolean port, @ForAll boolean caches) {
        if (resolve == Stage.IF || resolve == Stage.WB) resolve = Stage.EX;
        Config cfg = new Config(forwarding, resolve, port, 1 + (int) (seed & 3), 1 + (int) ((seed >>> 2) & 15), 50);
        Trace t = randomTrace(seed, 150);
        InOrderPipeline a = run(cfg, BranchPredictor.gshare(6), new Btb(32), caches ? smallHierarchy() : null, t);
        InOrderPipeline b = run(cfg, BranchPredictor.gshare(6), new Btb(32), caches ? smallHierarchy() : null, t);
        assertEquals(150 + 4 + a.report().totalStallCycles(), a.cycles());
        assertEquals(a.timings(), b.timings());
        assertEquals(a.report().toJson(), b.report().toJson());
        for (InOrderPipeline.Timing x : a.timings()) {
            for (Stage s : Stage.values()) assertTrue(x.start(s) >= x.fetchCycle());
            assertTrue(x.stages().matches("F+-*D-*X+-*M+-*W"), x.stages());
        }
    }
}
