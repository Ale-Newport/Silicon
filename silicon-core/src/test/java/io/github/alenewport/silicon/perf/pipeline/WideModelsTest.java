package io.github.alenewport.silicon.perf.pipeline;

import static io.github.alenewport.silicon.perf.pipeline.Rv.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.perf.PerfReport;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.branch.Btb;
import java.util.Map;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class WideModelsTest {
    private static final FunctionalUnits TWO_DIVIDERS = new FunctionalUnits(2, 1, 1, 2, 1, 2, 1, 3, 20);

    static SuperscalarPipeline ss(SuperscalarPipeline.Config cfg, Trace t) {
        return t.feed(new SuperscalarPipeline(cfg, BranchPredictor.staticNotTaken(), null, null));
    }

    static OutOfOrderPipeline ooo(OutOfOrderPipeline.Config cfg, Trace t) {
        return t.feed(new OutOfOrderPipeline(cfg, BranchPredictor.staticNotTaken(), null, null));
    }

    static Trace independentAdds(int n) {
        Trace t = new Trace(0);
        for (int k = 1; k <= n; k++) t.op(add(k, 0, 0));
        return t;
    }

    static long stall(PipelineModel m, StallCause c) { return m.stallCycles().get(c); }

    @Test
    void superscalarIssuesUpToWidthPerCycle() {
        assertEquals(7, ss(SuperscalarPipeline.Config.of(1), independentAdds(4)).cycles());
        SuperscalarPipeline two = ss(SuperscalarPipeline.Config.of(2), independentAdds(4));
        assertEquals(5, two.cycles());
        PerfReport r = two.report();
        assertEquals(0.8, r.ipc());
        assertEquals(Map.of("ALU", 0.4, "MEM", 0.0, "MUL", 0.0, "DIV", 0.0), r.fuUtilization());
        assertEquals(0, r.totalStallCycles());
    }

    @Test
    void superscalarHazards() {
        Trace chain = new Trace(0).op(add(1, 0, 0)).op(add(2, 1, 0)).op(add(3, 2, 0)).op(add(4, 3, 0));
        SuperscalarPipeline p = ss(SuperscalarPipeline.Config.of(2), chain);
        assertEquals(7, p.cycles());
        assertEquals(3, stall(p, StallCause.RAW));

        p = ss(SuperscalarPipeline.Config.of(2), new Trace(0).mem(lw(1, 0, 0), 0).mem(lw(2, 0, 4), 4));
        assertEquals(6, p.cycles(), "one memory port");
        assertEquals(1, stall(p, StallCause.STRUCTURAL));

        p = ss(SuperscalarPipeline.Config.of(1), new Trace(0).mem(lw(1, 0, 0), 0).op(add(2, 1, 0)));
        assertEquals(6, p.cycles());
        assertEquals(1, stall(p, StallCause.LOAD_USE));

        p = ss(SuperscalarPipeline.Config.of(1), new Trace(0).branch(beq(0, 0, 8), true).op(add(1, 0, 0)));
        assertEquals(7, p.cycles());
        assertEquals(2, stall(p, StallCause.CONTROL), "same bubbles as the 5-stage model resolving in EX");

        p = ss(SuperscalarPipeline.Config.of(2), new Trace(0).op(div(1, 2, 3)).op(div(4, 2, 3)));
        assertEquals(43, p.cycles(), "the divider is not pipelined");
        assertEquals(20, stall(p, StallCause.STRUCTURAL));
    }

    @Test
    void outOfOrderOverlapsIndependentLongLatencyWork() {
        Trace t = new Trace(0).op(div(1, 5, 6)).op(add(4, 1, 0)).op(div(2, 5, 6)).op(add(7, 2, 0));
        assertEquals(44, ss(new SuperscalarPipeline.Config(2, 2, TWO_DIVIDERS), t).cycles(), "in order: second divide waits");
        OutOfOrderPipeline o = ooo(new OutOfOrderPipeline.Config(2, 2, 32, 16, TWO_DIVIDERS), t);
        assertEquals(26, o.cycles());
        assertEquals(0, o.report().totalStallCycles());
        assertEquals(6, ooo(OutOfOrderPipeline.Config.DEFAULT, independentAdds(4)).cycles());
    }

    @Test
    void robAndWindowCapacityLimitDispatch() {
        Trace t = new Trace(0).op(div(1, 5, 6)).op(add(2, 0, 0)).op(add(3, 0, 0)).op(add(4, 0, 0)).op(div(7, 5, 6));
        assertEquals(28, ooo(new OutOfOrderPipeline.Config(1, 2, 32, 16, TWO_DIVIDERS), t).cycles());
        OutOfOrderPipeline small = ooo(new OutOfOrderPipeline.Config(1, 2, 4, 16, TWO_DIVIDERS), t);
        assertEquals(46, small.cycles());
        assertEquals(18, stall(small, StallCause.ROB_FULL));

        Trace w = new Trace(0).op(div(1, 5, 6)).op(add(2, 1, 0)).op(add(3, 2, 0)).op(add(4, 0, 0));
        OutOfOrderPipeline win = ooo(new OutOfOrderPipeline.Config(1, 2, 32, 2, FunctionalUnits.DEFAULT), w);
        assertEquals(27, win.cycles());
        assertEquals(19, stall(win, StallCause.WINDOW_FULL));
    }

    @Test
    void outOfOrderMispredictRestartsDispatch() {
        OutOfOrderPipeline o = ooo(new OutOfOrderPipeline.Config(1, 2, 8, 8, FunctionalUnits.DEFAULT),
                new Trace(0).branch(beq(0, 0, 8), true).op(add(1, 0, 0)));
        assertEquals(9, o.cycles());
        assertEquals(3, stall(o, StallCause.CONTROL));
        assertTrue(o.name().contains("experimental"));
    }

    @Test
    void invalidConfigurationsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> SuperscalarPipeline.Config.of(0));
        assertThrows(IllegalArgumentException.class, () -> new SuperscalarPipeline.Config(2, 0, FunctionalUnits.DEFAULT));
        assertThrows(IllegalArgumentException.class, () -> new OutOfOrderPipeline.Config(2, 2, 0, 4, FunctionalUnits.DEFAULT));
        assertThrows(IllegalArgumentException.class, () -> new FunctionalUnits(0, 1, 1, 1, 1, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new FunctionalUnits(1, 1, 1, 1, 1, 0, 1, 1, 1));
        assertThrows(NullPointerException.class, () -> new OutOfOrderPipeline.Config(2, 2, 4, 4, null));
        assertThrows(IllegalArgumentException.class, () -> new EnergyModel(-1, 0, 0, 0, 0, 0, 0, 0, 0, 0));
    }

    @Property(tries = 100)
    void wideModelsAreDeterministicAndRespectWidth(@ForAll long seed, @ForAll @IntRange(min = 1, max = 4) int width, @ForAll boolean caches) {
        Trace t = InOrderPipelineTest.randomTrace(seed, 200);
        SuperscalarPipeline.Config sc = new SuperscalarPipeline.Config(width, 2, FunctionalUnits.DEFAULT);
        OutOfOrderPipeline.Config oc = new OutOfOrderPipeline.Config(width, 2, 16, 8, FunctionalUnits.DEFAULT);
        PipelineModel[] models = {
            new SuperscalarPipeline(sc, BranchPredictor.gshare(6), new Btb(32), caches ? InOrderPipelineTest.smallHierarchy() : null),
            new SuperscalarPipeline(sc, BranchPredictor.gshare(6), new Btb(32), caches ? InOrderPipelineTest.smallHierarchy() : null),
            new OutOfOrderPipeline(oc, BranchPredictor.gshare(6), new Btb(32), caches ? InOrderPipelineTest.smallHierarchy() : null),
            new OutOfOrderPipeline(oc, BranchPredictor.gshare(6), new Btb(32), caches ? InOrderPipelineTest.smallHierarchy() : null)};
        for (PipelineModel m : models) t.feed(m);
        assertEquals(models[0].report().toJson(), models[1].report().toJson());
        assertEquals(models[2].report().toJson(), models[3].report().toJson());
        for (PipelineModel m : models) {
            assertEquals(200, m.instructions());
            assertTrue(m.cycles() >= 200 / width, m.name() + " " + m.cycles());
            for (double u : m.report().fuUtilization().values()) assertTrue(u >= 0 && u <= 1, m.name() + " utilization " + u);
        }
    }
}
