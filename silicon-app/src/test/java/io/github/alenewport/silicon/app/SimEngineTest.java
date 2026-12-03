package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import io.github.alenewport.silicon.schematic.Schematic;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The simulation worker and the bundled examples, without any UI. */
class SimEngineTest {
    private final SimEngine engine = new SimEngine();

    @AfterEach
    void close() { engine.close(); }

    private Value led(String id) {
        SimEngine.Frame f = engine.frame();
        return f.value(SimEngine.pinNet(f.elab().component(id), 0));
    }

    private Project example(String file) throws Exception {
        return Examples.all().stream().filter(e -> e.file().equals(file)).findFirst().orElseThrow().load();
    }

    @Test
    void halfAdderRespondsToSwitches() throws Exception {
        engine.load(ProjectIO.toJson(example("half-adder.silicon")), "half adder", 1);
        engine.setRunning(true);
        engine.toggle("a");
        engine.stepClock();
        engine.sync();
        Thread.sleep(100);
        engine.sync();
        assertNull(engine.frame().error());
        assertEquals(Value.ONE, led("sum"));
        assertEquals(Value.ZERO, led("carry"));
        engine.toggle("b");
        engine.stepClock();
        engine.sync();
        assertEquals(Value.ZERO, led("sum"));
        assertEquals(Value.ONE, led("carry"));
        assertEquals(1, engine.frame().version());
    }

    @Test
    void inputStatesSurviveReelaboration() throws Exception {
        String json = ProjectIO.toJson(example("half-adder.silicon"));
        engine.load(json, "half adder", 1);
        engine.toggle("a");
        engine.load(json, "half adder", 2);
        engine.stepClock();
        engine.stepClock();
        engine.sync();
        assertEquals(Value.ONE, led("sum"), "switch a stays on after the circuit is reloaded");
    }

    @Test
    void everyExampleElaboratesCleanlyAndSimulates() throws Exception {
        List<Examples.Example> all = Examples.all();
        assertTrue(all.size() >= 5);
        for (Examples.Example ex : all) {
            Project p = ex.load();
            assertFalse(ex.title().isBlank());
            engine.load(ProjectIO.toJson(p), p.mainCircuit(), 1);
            for (int i = 0; i < 20; i++) engine.stepClock();
            engine.sync();
            SimEngine.Frame f = engine.frame();
            assertNull(f.error(), ex.file());
            assertTrue(f.diagnostics().stream().noneMatch(SimEngine.Problem::error), ex.file() + ": " + f.diagnostics());
            assertTrue(f.time() > 0, ex.file());
        }
    }

    @Test
    void counterCountsClockCycles() throws Exception {
        engine.load(ProjectIO.toJson(example("counter.silicon")), "counter", 1);
        for (int n = 1; n <= 18; n++) {
            engine.stepClock();
            engine.sync();
            int count = 0;
            for (int b = 0; b < 4; b++) {
                Value q = led("q" + b);
                assertTrue(q.isFullyKnown(), "bit " + b + " after " + n + " cycles: " + q);
                count |= (int) q.val() << b;
            }
            assertEquals(n % 16, count, "after " + n + " clock periods");
        }
    }

    @Test
    void nonConvergingLoopIsReportedNotThrown() {
        Project p = new Project("loop");
        Schematic s = p.addCircuit(new Schematic("main"));
        // A zero-delay NAND fed back on itself oscillates within one time step once enabled.
        s.add(new Part("en", "SWITCH", new Point(-10, -1)));              // out (-7,0)
        s.add(new Part("n", "NAND", new Point(0, 0)).set("delay", 0));   // in (0,0) (0,2) out (4,1)
        s.wire(-7, 0, 0, 0).wire(4, 1, 5, 1).wire(5, 1, 5, 4).wire(5, 4, -2, 4).wire(-2, 4, -2, 2).wire(-2, 2, 0, 2);
        engine.load(ProjectIO.toJson(p), "main", 1);
        engine.setRunning(true);
        engine.sync();
        assertNull(engine.frame().error(), "stable while disabled");
        engine.toggle("en");
        engine.sync();
        assertNotNull(engine.frame().error());
        assertTrue(engine.frame().error().contains("did not converge"), engine.frame().error());
        assertFalse(engine.frame().running());
    }

    @Test
    void elaborationErrorsBecomeDiagnostics() {
        Project p = new Project("bad");
        Schematic s = p.addCircuit(new Schematic("main"));
        s.add(new Part("q", "NOPE", new Point(0, 0)));
        s.add(new Part("g", "AND", new Point(10, 0)));
        engine.load(ProjectIO.toJson(p), "main", 1);
        engine.sync();
        List<SimEngine.Problem> d = engine.frame().diagnostics();
        assertTrue(d.stream().anyMatch(x -> x.error() && "q".equals(x.partId()) && x.message().contains("unknown part type")), d.toString());
        assertTrue(d.stream().anyMatch(x -> !x.error() && "g".equals(x.partId()) && x.message().contains("in0")), d.toString());
    }

    @Test
    void recorderCapturesWatchedWire() throws Exception {
        engine.load(ProjectIO.toJson(example("counter.silicon")), "counter", 1);
        engine.watch("clk", "", new Point(3, 3));
        engine.watch(null, "", new Point(100, 100));
        for (int i = 0; i < 3; i++) engine.stepClock();
        engine.sync();
        List<Recorder.Series> s = engine.recorder().snapshot(0, Long.MAX_VALUE);
        assertEquals(2, s.size());
        Recorder.Series clk = s.getFirst();
        assertTrue(clk.connected());
        assertEquals(Value.ZERO, clk.at(5));
        assertEquals(Value.ONE, clk.at(15));
        assertTrue(clk.count() >= 6, "edges recorded: " + clk.count());
        assertFalse(s.get(1).connected());
        engine.unwatch(1);
        engine.sync();
        assertEquals(1, engine.recorder().size());
    }
}
