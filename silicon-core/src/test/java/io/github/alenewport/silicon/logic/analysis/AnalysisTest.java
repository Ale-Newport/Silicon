package io.github.alenewport.silicon.logic.analysis;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.hier.Elaboration;
import io.github.alenewport.silicon.logic.hier.ExampleCircuits;
import io.github.alenewport.silicon.logic.parts.Constant;
import io.github.alenewport.silicon.logic.parts.Gate;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.logic.parts.Not;
import io.github.alenewport.silicon.logic.parts.TriState;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnalysisTest {
    @Test
    void rippleAdderCriticalPathIsTheCarryChain() {
        Elaboration e = ExampleCircuits.rippleAdder(4).elaborate();
        TimingAnalysis.Report r = TimingAnalysis.analyze(e.netlist());
        // fa0: x=1, p=2, cout=3; each further stage adds AND+OR = 2: cout3 = 9; sum3 = cin3(7) + 1.
        assertEquals(9, r.criticalDelay());
        TimingAnalysis.Path p = r.critical();
        assertSame(e.port("cout"), p.endpoint());
        assertEquals("ripple4/a", p.steps().getFirst().net().name(), "starts at an input");
        List<String> drivers = p.steps().stream().skip(1).map(s -> s.driver().name()).toList();
        assertEquals(List.of("ripple4/splitA", "ripple4/fa0/x1", "ripple4/fa0/a2", "ripple4/fa0/o1",
                "ripple4/fa1/a2", "ripple4/fa1/o1", "ripple4/fa2/a2", "ripple4/fa2/o1", "ripple4/fa3/a2", "ripple4/fa3/o1"), drivers);
        assertEquals(8, r.paths().stream().filter(x -> x.endpoint() == e.port("sum")).findFirst().orElseThrow().delay());
    }

    @Test
    void registerToRegisterPathsInACounter() {
        Elaboration e = ExampleCircuits.counterFromFlipFlops(4).elaborate();
        TimingAnalysis.Report r = TimingAnalysis.analyze(e.netlist());
        // clock-to-q 1, AND t2 at 2, AND t3 at 3, XOR d3 at 4
        assertEquals(4, r.criticalDelay());
        assertSame(e.net("ffcounter4/d3"), r.critical().endpoint());
        assertEquals("ffcounter4/ff0", r.critical().steps().getFirst().driver().name(), "starts at a flip-flop output");
    }

    @Test
    void combinationalLoopIsRejected() {
        Netlist nl = new Netlist();
        Net a = nl.net("a", 1), b = nl.net("b", 1);
        nl.add("n1", new Not(), a, b);
        nl.add("n2", new Not(), b, a);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> TimingAnalysis.analyze(nl));
        assertTrue(ex.getMessage().contains("n1"), ex.getMessage());
        assertTrue(NetReport.diagnostics(nl).stream().anyMatch(s -> s.startsWith("combinational loop")));
    }

    @Test
    void fanoutAndDiagnostics() {
        Netlist nl = new Netlist();
        Net a = nl.net("a", 1), y1 = nl.net("y1", 1), y2 = nl.net("y2", 1), y3 = nl.net("y3", 1), floating = nl.net("f", 1);
        nl.net("u", 1);
        Net bus = nl.net("bus", 1), en = nl.net("en", 1);
        nl.add("A", new Input(1), a);
        nl.add("g1", new Gate(Gate.Op.AND), a, a, y1);
        nl.add("g2", new Not(), a, y2);
        nl.add("g3", new Gate(Gate.Op.OR), a, floating, y3);
        nl.add("c1", new Constant(Value.ONE), bus);
        nl.add("t1", new TriState(1), a, en, bus);
        nl.add("t2", new TriState(1), a, null, y3);
        List<NetReport.Fanout> f = NetReport.fanout(nl);
        assertSame(a, f.getFirst().net());
        assertEquals(6, f.getFirst().pins());
        List<String> d = NetReport.diagnostics(nl);
        assertTrue(d.contains("net f has no driver (reads Z)"), d.toString());
        assertTrue(d.contains("net u is not connected to anything"), d.toString());
        assertTrue(d.stream().anyMatch(s -> s.startsWith("net bus has 2 drivers that cannot all release it")), d.toString());
        assertTrue(d.stream().anyMatch(s -> s.startsWith("net y3 has 2 drivers")), d.toString());
        assertTrue(d.stream().anyMatch(s -> s.contains("t2 input 1 is unconnected")), d.toString());
    }

    /** y = a·b + a'·c with a slow inverter: a falling a with b = c = 1 glitches y to 0. */
    private record HazardCircuit(Netlist nl, Input a, Net y) {
        static HazardCircuit build(boolean consensus) {
            Netlist nl = new Netlist();
            Net a = nl.net("a", 1), b = nl.net("b", 1), c = nl.net("c", 1), na = nl.net("na", 1);
            Net t1 = nl.net("t1", 1), t2 = nl.net("t2", 1), y = nl.net("y", 1);
            Input ia = nl.add("A", new Input(1), a);
            nl.add("B", new Constant(Value.ONE), b);
            nl.add("C", new Constant(Value.ONE), c);
            nl.add("inv", new Not().withDelay(2), a, na);
            nl.add("and1", new Gate(Gate.Op.AND), a, b, t1);
            nl.add("and2", new Gate(Gate.Op.AND), na, c, t2);
            if (consensus) {
                Net t3 = nl.net("t3", 1);
                nl.add("and3", new Gate(Gate.Op.AND), b, c, t3);
                nl.add("or", new Gate(Gate.Op.OR, 3, 1), t1, t2, t3, y);
            } else nl.add("or", new Gate(Gate.Op.OR), t1, t2, y);
            return new HazardCircuit(nl, ia, y);
        }
    }

    /** Changes of y after a falls, with times relative to the fall. */
    private static List<SignalRecorder.Sample> fallingA(boolean consensus) {
        HazardCircuit m = HazardCircuit.build(consensus);
        Simulator sim = new Simulator(m.nl);
        m.a.set(sim, 1);
        sim.settle();
        try (SignalRecorder rec = new SignalRecorder(sim)) {
            rec.watch(m.y, 16);
            sim.run(10);
            long fall = sim.now();
            m.a.set(sim, 0);
            sim.settle();
            List<SignalRecorder.Sample> h = rec.history(m.y);
            assertEquals(Value.ONE, h.getFirst().value());
            return h.stream().skip(1).map(x -> new SignalRecorder.Sample(x.time() - fall, x.value())).toList();
        }
    }

    @Test
    void staticOneHazardShowsAsAGlitch() {
        List<SignalRecorder.Sample> h = fallingA(false);
        // and1 falls after 1, so y falls after 2; na rises after 2, and2 after 3, y recovers after 4.
        assertEquals(List.of(new SignalRecorder.Sample(2, Value.ZERO), new SignalRecorder.Sample(4, Value.ONE)), h);
        assertEquals(List.of(), fallingA(true), "the consensus term removes the hazard");
    }

    @Test
    void ringBufferKeepsTheNewestSamples() {
        Netlist nl = new Netlist();
        Net a = nl.net("a", 1);
        Input in = nl.add("A", new Input(1), a);
        Simulator sim = new Simulator(nl);
        sim.settle();
        SignalRecorder rec = new SignalRecorder(sim);
        rec.watch(a, 3);
        for (int i = 1; i <= 5; i++) {
            in.set(sim, i & 1);
            sim.run(1);
        }
        List<SignalRecorder.Sample> h = rec.history(a);
        assertEquals(3, h.size());
        assertEquals(List.of(2L, 3L, 4L), h.stream().map(SignalRecorder.Sample::time).toList());
        assertEquals(3, rec.dropped(a));
        rec.close();
        in.set(sim, 0);
        sim.run(1);
        assertEquals(3, rec.history(a).size(), "closed recorder stops listening");
        assertThrows(IllegalArgumentException.class, () -> rec.history(nl.net("other", 1)));
    }
}
