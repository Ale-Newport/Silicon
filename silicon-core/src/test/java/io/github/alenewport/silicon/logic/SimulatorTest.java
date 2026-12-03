package io.github.alenewport.silicon.logic;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.parts.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SimulatorTest {
    @Test
    void gatePropagatesWithDelay() {
        Netlist nl = new Netlist();
        Net a = nl.net("a", 1), b = nl.net("b", 1), y = nl.net("y", 1);
        Input ia = nl.add("A", new Input(1), a), ib = nl.add("B", new Input(1), b);
        nl.add("g", new Gate(Gate.Op.AND).withDelay(3), a, b, y);
        Simulator sim = new Simulator(nl);
        sim.settle();
        assertEquals(Value.ZERO, y.value());
        ia.set(sim, 1);
        ib.set(sim, 1);
        sim.run(2);
        assertEquals(Value.ZERO, y.value(), "not yet propagated");
        sim.run(1);
        assertEquals(Value.ONE, y.value());
    }

    @Test
    void srLatchFromNorGatesConvergesAndHolds() {
        Netlist nl = new Netlist();
        Net s = nl.net("s", 1), r = nl.net("r", 1), q = nl.net("q", 1), qn = nl.net("qn", 1);
        Input is = nl.add("S", new Input(1), s), ir = nl.add("R", new Input(1), r);
        nl.add("n1", new Gate(Gate.Op.NOR), r, qn, q);
        nl.add("n2", new Gate(Gate.Op.NOR), s, q, qn);
        assertEquals(1, nl.combinationalCycles().size());
        Simulator sim = new Simulator(nl);
        is.set(sim, 1);
        sim.settle();
        assertEquals(Value.ONE, q.value());
        is.set(sim, 0);
        sim.settle();
        assertEquals(Value.ONE, q.value(), "latch holds");
        ir.set(sim, 1);
        sim.settle();
        assertEquals(Value.ZERO, q.value());
        assertEquals(Value.ONE, qn.value());
    }

    @Test
    void zeroDelayInverterLoopIsReportedNotHung() {
        Netlist nl = new Netlist();
        Net a = nl.net("a", 1);
        Net en = nl.net("en", 1);
        Net b = nl.net("b", 1);
        Input in = nl.add("EN", new Input(1), en);
        nl.add("and", new Gate(Gate.Op.NAND).withDelay(0), en, a, b);
        nl.add("buf", new Buffer(1).withDelay(0), b, a);
        Simulator sim = new Simulator(nl);
        sim.setMaxDeltaCycles(100);
        sim.settle();
        in.set(sim, 1);
        SimulationException e = assertThrows(SimulationException.class, sim::settle);
        assertTrue(e.getMessage().contains("did not converge"), e.getMessage());
    }

    @Test
    void ringOscillatorOscillatesWithPeriodSixTimesDelay() {
        Netlist nl = new Netlist();
        Net n0 = nl.net("n0", 1), n1 = nl.net("n1", 1), n2 = nl.net("n2", 1), en = nl.net("en", 1);
        Input ien = nl.add("EN", new Input(1), en);
        nl.add("g0", new Gate(Gate.Op.NAND).withDelay(2), en, n2, n0);
        nl.add("i1", new Not().withDelay(2), n0, n1);
        nl.add("i2", new Not().withDelay(2), n1, n2);
        Simulator sim = new Simulator(nl);
        sim.run(20);
        ien.set(sim, 1);
        List<Long> rises = new ArrayList<>();
        sim.addListener((t, net, v) -> { if (net == n0 && v.isOne()) rises.add(t); });
        sim.run(100);
        assertTrue(rises.size() > 5);
        assertEquals(12, rises.get(2) - rises.get(1));
    }

    @Test
    void conflictingDriversResolveToX() {
        Netlist nl = new Netlist();
        Net bus = nl.net("bus", 4), d1 = nl.net("d1", 4), d2 = nl.net("d2", 4), e1 = nl.net("e1", 1), e2 = nl.net("e2", 1);
        nl.add("c1", new Constant(Value.of(4, 0b1010)), d1);
        nl.add("c2", new Constant(Value.of(4, 0b0110)), d2);
        Input en1 = nl.add("E1", new Input(1), e1), en2 = nl.add("E2", new Input(1), e2);
        nl.add("t1", new TriState(4), d1, e1, bus);
        nl.add("t2", new TriState(4), d2, e2, bus);
        Simulator sim = new Simulator(nl);
        sim.settle();
        assertEquals("ZZZZ", bus.value().toBinaryString());
        en1.set(sim, 1);
        sim.settle();
        assertEquals(Value.of(4, 0b1010), bus.value());
        en2.set(sim, 1);
        sim.settle();
        assertEquals("XX10", bus.value().toBinaryString());
        assertTrue(bus.hasConflict());
        assertTrue(nl.diagnostics().stream().anyMatch(s -> s.contains("conflicting")));
    }

    @Test
    void counterFromFlipFlopAndAdderLogicCountsOnRisingEdges() {
        // 2-bit counter: q0' = !q0, q1' = q1 ^ q0
        Netlist nl = new Netlist();
        Net clk = nl.net("clk", 1), q0 = nl.net("q0", 1), q1 = nl.net("q1", 1), d0 = nl.net("d0", 1), d1 = nl.net("d1", 1);
        nl.add("clock", new Clock(5), clk);
        nl.add("inv", new Not(), q0, d0);
        nl.add("x", new Gate(Gate.Op.XOR), q1, q0, d1);
        nl.add("f0", new DFlipFlop(1), d0, clk, null, null, q0);
        nl.add("f1", new DFlipFlop(1), d1, clk, null, null, q1);
        assertTrue(nl.combinationalCycles().isEmpty());
        Simulator sim = new Simulator(nl);
        int[] seen = new int[6];
        for (int i = 0; i < 6; i++) {
            sim.runUntil(10L * i + 9);
            seen[i] = (int) (q1.value().asLong() << 1 | q0.value().asLong());
        }
        assertArrayEquals(new int[]{1, 2, 3, 0, 1, 2}, seen);
    }

    @Test
    void snapshotRestoreReplaysIdentically() {
        Netlist nl = new Netlist();
        Net clk = nl.net("clk", 1), q = nl.net("q", 1), d = nl.net("d", 1);
        nl.add("clock", new Clock(3), clk);
        nl.add("inv", new Not(), q, d);
        nl.add("f", new DFlipFlop(1), d, clk, null, null, q);
        Simulator sim = new Simulator(nl);
        sim.run(17);
        Simulator.Snapshot snap = sim.snapshot();
        List<String> first = new ArrayList<>(), second = new ArrayList<>();
        Simulator.Listener l1 = (t, n, v) -> first.add(t + n.name() + v);
        sim.addListener(l1);
        sim.run(40);
        sim.removeListener(l1);
        sim.restore(snap);
        sim.addListener((t, n, v) -> second.add(t + n.name() + v));
        sim.run(40);
        assertFalse(first.isEmpty());
        assertEquals(first, second);
    }

    @Test
    void widthMismatchIsRejectedAtWiring() {
        Netlist nl = new Netlist();
        Net a = nl.net("a", 4), y = nl.net("y", 1);
        assertThrows(IllegalArgumentException.class, () -> nl.add("n", new Not(), a, y));
    }
}
