package io.github.alenewport.silicon.logic.compiled;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.hier.Elaboration;
import io.github.alenewport.silicon.logic.hier.ExampleCircuits;
import io.github.alenewport.silicon.logic.parts.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

class CompiledSimulatorTest {
    /** A random synchronous circuit; building it twice from one seed gives identical netlists. */
    record RandomCircuit(Netlist nl, List<Input> inputs, Input clock) {
        static RandomCircuit build(long seed) {
            Random r = new Random(seed);
            Netlist nl = new Netlist();
            Net clk = nl.net("clk", 1);
            Input clock = nl.add("CLK", new Input(1), clk);
            List<Input> inputs = new ArrayList<>();
            List<Net> ones = new ArrayList<>(), quads = new ArrayList<>(), sources1 = new ArrayList<>(), sources4 = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                Net n = nl.net("i" + i, 1);
                inputs.add(nl.add("I" + i, new Input(1), n));
                ones.add(n);
            }
            for (int i = 0; i < 2; i++) {
                Net n = nl.net("w" + i, 4);
                inputs.add(nl.add("W" + i, new Input(4), n));
                quads.add(n);
            }
            Net[] regs = {nl.net("r0", 1), nl.net("r1", 1), nl.net("r2", 4)};
            ones.add(regs[0]);
            ones.add(regs[1]);
            quads.add(regs[2]);
            sources1.addAll(ones);
            sources4.addAll(quads);
            Net bus = nl.net("bus", 4);
            nl.add("pull", new PullResistor(4, true), bus, bus);
            quads.add(bus);
            int count = 20 + r.nextInt(20);
            for (int k = 0; k < count; k++) {
                String name = "c" + k;
                Component c;
                switch (r.nextInt(10)) {
                    case 0, 1 -> {
                        boolean wide = r.nextBoolean();
                        List<Net> pool = wide ? quads : ones;
                        int n = 2 + r.nextInt(2);
                        Net[] pins = new Net[n + 1];
                        for (int i = 0; i < n; i++) pins[i] = pick(r, pool);
                        pins[n] = nl.net(name, wide ? 4 : 1);
                        c = nl.add(name, new Gate(Gate.Op.values()[r.nextInt(6)], n, wide ? 4 : 1), pins);
                        pool.add(pins[n]);
                    }
                    case 2 -> {
                        Net y = nl.net(name, 1);
                        c = nl.add(name, r.nextBoolean() ? new Not() : new Buffer(1), pick(r, ones), y);
                        ones.add(y);
                    }
                    case 3 -> {
                        Net y = nl.net(name, 4);
                        c = nl.add(name, new Mux(1, 4), pick(r, quads), pick(r, quads), pick(r, ones), y);
                        quads.add(y);
                    }
                    case 4 -> {
                        Net s = nl.net(name, 4), co = nl.net(name + "c", 1);
                        c = nl.add(name, new Adder(4), pick(r, quads), pick(r, quads), pick(r, ones), s, co);
                        quads.add(s);
                        ones.add(co);
                    }
                    case 5 -> {
                        Net res = nl.net(name, 4), z = nl.net(name + "z", 1), cy = nl.net(name + "c", 1);
                        c = nl.add(name, new Alu(4), pick(r, quads), pick(r, quads), pick(r, quads), res, z, null, cy, null);
                        quads.add(res);
                        ones.add(z);
                        ones.add(cy);
                    }
                    case 6 -> {
                        Net[] bits = {nl.net(name + "b0", 1), nl.net(name + "b1", 1), nl.net(name + "b2", 1), nl.net(name + "b3", 1)};
                        c = nl.add(name, new Splitter(1, 1, 1, 1).withDelay(0), pick(r, quads), bits[0], bits[1], bits[2], bits[3]);
                        Net j = nl.net(name + "j", 4);
                        nl.add(name + "j", new Joiner(1, 1, 1, 1), bits[3], pick(r, ones), bits[1], pick(r, ones), j);
                        ones.addAll(List.of(bits));
                        quads.add(j);
                    }
                    case 7 -> c = nl.add(name, new TriState(4), pick(r, sources4), pick(r, sources1), bus);
                    case 8 -> {
                        Net eq = nl.net(name, 1), lt = nl.net(name + "lt", 1);
                        c = nl.add(name, new Comparator(4, r.nextBoolean()), pick(r, quads), pick(r, quads), eq, lt, null);
                        ones.add(eq);
                        ones.add(lt);
                    }
                    default -> {
                        Net q = nl.net(name, 4), carry = nl.net(name + "c", 1);
                        c = nl.add(name, new Counter(4), clk, pick(r, ones), pick(r, ones), pick(r, ones), pick(r, quads), null, q, carry);
                        quads.add(q);
                        ones.add(carry);
                    }
                }
                c.withDelay(r.nextInt(3));
            }
            nl.add("f0", new DFlipFlop(1, false, 1), pick(r, ones), clk, null, nl.require("i0"), regs[0]);
            nl.add("f1", new DFlipFlop(1), pick(r, ones), clk, pick(r, sources1), null, regs[1]);
            nl.add("f2", new DFlipFlop(4), pick(r, quads), clk, null, null, regs[2]);
            return new RandomCircuit(nl, inputs, clock);
        }

        private static Net pick(Random r, List<Net> pool) { return pool.get(r.nextInt(pool.size())); }
    }

    private static void assertSameNets(Netlist event, CompiledSimulator compiled, String when) {
        for (int i = 0; i < event.nets().size(); i++) {
            Net n = event.nets().get(i);
            assertEquals(n.value(), compiled.get(compiled.netlist().nets().get(i)), when + ": net " + n.name());
        }
    }

    @Property(tries = 100)
    void randomCircuitsMatchEventSimulator(@ForAll long seed) {
        RandomCircuit a = RandomCircuit.build(seed), b = RandomCircuit.build(seed);
        Simulator sim = new Simulator(a.nl);
        CompiledSimulator cs = new CompiledSimulator(b.nl, b.nl.require("clk"));
        sim.settle();
        assertSameNets(a.nl, cs, "reset");
        Random r = new Random(seed ^ 0x5DEECE66DL);
        for (int step = 0; step < 15; step++) {
            for (int i = 0; i < a.inputs.size(); i++) {
                int w = a.inputs.get(i).outputWidth(0);
                Value v = r.nextInt(10) == 0 ? Value.allX(w) : Value.of(w, r.nextLong());
                a.inputs.get(i).set(sim, v);
                cs.set(b.inputs.get(i), v);
            }
            sim.settle();
            cs.settle();
            assertSameNets(a.nl, cs, "step " + step + " inputs");
            a.clock.set(sim, 1);
            sim.settle();
            a.clock.set(sim, 0);
            sim.settle();
            cs.cycle();
            assertSameNets(a.nl, cs, "step " + step + " after clock");
        }
    }

    private static void drive(Elaboration e, CompiledSimulator s, long a, long b, long cin) {
        s.set(e.input("a"), a);
        s.set(e.input("b"), b);
        s.set(e.input("cin"), cin);
        s.settle();
    }

    @Test
    void rippleAdderAndBehaviouralAdderMatchExhaustively() {
        Elaboration ripple = ExampleCircuits.rippleAdder(4).elaborate(), behav = ExampleCircuits.behavioralAdder(4).elaborate();
        CompiledSimulator r = new CompiledSimulator(ripple.netlist()), b = new CompiledSimulator(behav.netlist());
        for (int x = 0; x < 16; x++)
            for (int y = 0; y < 16; y++)
                for (int c = 0; c < 2; c++) {
                    drive(ripple, r, x, y, c);
                    drive(behav, b, x, y, c);
                    long sum = x + y + c;
                    assertEquals(sum & 15, r.get(ripple.port("sum")).asLong());
                    assertEquals(sum >> 4, r.get(ripple.port("cout")).asLong());
                    assertEquals(b.get(behav.port("sum")), r.get(ripple.port("sum")));
                }
    }

    @Test
    void flipFlopCounterCountsLikeCounter() {
        Elaboration ff = ExampleCircuits.counterFromFlipFlops(4).elaborate(), cnt = ExampleCircuits.behavioralCounter(4).elaborate();
        CompiledSimulator a = new CompiledSimulator(ff.netlist(), ff.port("clk"));
        CompiledSimulator b = new CompiledSimulator(cnt.netlist(), cnt.port("clk"));
        for (int i = 0; i < 40; i++) {
            assertEquals(i % 16, a.get(ff.port("q")).asLong());
            assertEquals(a.get(ff.port("q")), b.get(cnt.port("q")));
            a.cycle();
            b.cycle();
        }
        assertEquals(40, a.cycles());
    }

    @Test
    void rejectsCombinationalCycles() {
        Netlist nl = new Netlist();
        Net s = nl.net("s", 1), r = nl.net("r", 1), q = nl.net("q", 1), qn = nl.net("qn", 1);
        nl.add("S", new Input(1), s);
        nl.add("R", new Input(1), r);
        nl.add("n1", new Gate(Gate.Op.NOR), r, qn, q);
        nl.add("n2", new Gate(Gate.Op.NOR), s, q, qn);
        SimulationException e = assertThrows(SimulationException.class, () -> new CompiledSimulator(nl));
        assertTrue(e.getMessage().contains("combinational cycle") && e.getMessage().contains("n1"), e.getMessage());
    }

    @Test
    void rejectsUnsupportedComponentsAndBadClocks() {
        Netlist nl = new Netlist();
        Net a = nl.net("a", 1);
        nl.add("odd", new Component(new int[0], new int[]{1}) {
            @Override
            protected void evaluate(Simulator sim) { }
        }, a);
        SimulationException e = assertThrows(SimulationException.class, () -> new CompiledSimulator(nl));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());

        Netlist nl2 = new Netlist();
        Net clk = nl2.net("clk", 1), other = nl2.net("o", 1);
        nl2.add("k", new Clock(1), clk);
        assertThrows(SimulationException.class, () -> new CompiledSimulator(nl2), "clock not designated");
        nl2.add("n", new Not(), clk, other);
        assertThrows(SimulationException.class, () -> new CompiledSimulator(nl2, other), "clock net driven by a gate");
        CompiledSimulator ok = new CompiledSimulator(nl2, clk);
        assertEquals(Value.ONE, ok.get(other));
        ok.cycle();
        assertEquals(Value.ONE, ok.get(other));
        assertThrows(IllegalStateException.class, () -> new CompiledSimulator(new Netlist()).cycle());
    }

    @Test
    void ramReadPathAndLatchesConverge() {
        Netlist nl = new Netlist();
        Net clk = nl.net("clk", 1), addr = nl.net("addr", 2), din = nl.net("din", 4), we = nl.net("we", 1), dout = nl.net("dout", 4);
        Net en = nl.net("en", 1), latched = nl.net("latched", 4), latchedN = nl.net("ln", 4);
        nl.add("CLK", new Input(1), clk);
        Input ad = nl.add("A", new Input(2), addr), di = nl.add("D", new Input(4), din), w = nl.add("WE", new Input(1), we);
        Input le = nl.add("LE", new Input(1), en);
        Ram ram = nl.add("ram", new Ram(2, 4), addr, din, we, clk, dout);
        nl.add("latch", new DLatch(4), dout, en, latched, latchedN);
        CompiledSimulator cs = new CompiledSimulator(nl, clk);
        cs.set(ad, 2);
        cs.set(di, 9);
        cs.set(w, 1);
        cs.set(le, 1);
        cs.settle();
        assertEquals(0, cs.get(dout).asLong());
        cs.cycle();
        assertEquals(9, cs.get(dout).asLong());
        assertEquals(9, cs.get(latched).asLong(), "transparent latch follows the RAM read");
        assertEquals(9, ram.read(2).asLong());
        cs.set(le, 0);
        cs.set(ad, 1);
        cs.settle();
        assertEquals(0, cs.get(dout).asLong());
        assertEquals(9, cs.get(latched).asLong(), "latch holds");
    }
}
