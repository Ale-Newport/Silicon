package io.github.alenewport.silicon.logic.parts;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import org.junit.jupiter.api.Test;

class IoPartsTest {
    @Test
    void pullUpFillsOnlyUndrivenBits() {
        Netlist nl = new Netlist();
        Net bus = nl.net("bus", 4), d = nl.net("d", 4), en = nl.net("en", 1);
        Input data = nl.add("D", new Input(4), d), enable = nl.add("EN", new Input(1), en);
        nl.add("t", new TriState(4), d, en, bus);
        nl.add("pu", new PullResistor(4, true), bus, bus);
        assertTrue(nl.combinationalCycles().isEmpty(), "a pull resistor is not a feedback loop");
        Simulator sim = new Simulator(nl);
        sim.settle();
        assertEquals("1111", bus.value().toBinaryString(), "floating bus pulled high");
        data.set(sim, 0b0101);
        enable.set(sim, 1);
        sim.settle();
        assertEquals("0101", bus.value().toBinaryString(), "real driver wins");
        assertFalse(bus.hasConflict());
        enable.set(sim, Value.X);
        sim.settle();
        assertEquals("XXXX", bus.value().toBinaryString(), "an X driver is not overridden");
        enable.set(sim, 0);
        sim.settle();
        assertEquals("1111", bus.value().toBinaryString());
    }

    @Test
    void pullDownAndPartialDrive() {
        Netlist nl = new Netlist();
        Net bus = nl.net("bus", 2), lo = nl.net("lo", 1), hi = nl.net("hi", 1), en = nl.net("en", 1);
        nl.add("one", new Constant(Value.ONE), lo);
        Input enable = nl.add("EN", new Input(1), en);
        nl.add("t", new TriState(1), lo, en, hi);
        nl.add("j", new Joiner(1, 1).withDelay(0), lo, hi, bus);
        Net pulled = nl.net("pulled", 1);
        nl.add("pd", new PullResistor(1, false), pulled, pulled);
        nl.add("t2", new TriState(1), lo, en, pulled);
        Simulator sim = new Simulator(nl);
        sim.settle();
        assertEquals("Z1", bus.value().toBinaryString(), "no pull on this bus");
        assertEquals(Value.ZERO, pulled.value());
        enable.set(sim, 1);
        sim.settle();
        assertEquals(Value.ONE, pulled.value());
    }

    @Test
    void pullResistorMustSitOnOneNet() {
        Netlist nl = new Netlist();
        Net a = nl.net("a", 1), b = nl.net("b", 1);
        nl.add("pu", new PullResistor(1, true), a, b);
        assertThrows(SimulationException.class, () -> new Simulator(nl));
    }

    @Test
    void sevenSegmentShowsHexDigits() {
        Netlist nl = new Netlist();
        Net digit = nl.net("digit", 4), seg = nl.net("seg", 7);
        Input in = nl.add("D", new Input(4), digit);
        nl.add("dec", new SevenSegmentDecoder(), digit, seg);
        SevenSegmentDisplay display = nl.add("disp", new SevenSegmentDisplay(), seg);
        Simulator sim = new Simulator(nl);
        in.set(sim, 8);
        sim.settle();
        assertEquals(" _ \n|_|\n|_|", display.render());
        in.set(sim, 1);
        sim.settle();
        assertEquals("   \n  |\n  |", display.render());
        in.set(sim, 0xE);
        sim.settle();
        assertEquals(" _ \n|_ \n|_ ", display.render());
        in.set(sim, Value.parse("100X")); // 8 or 9: only segment e differs
        sim.settle();
        assertEquals("11X1111", seg.value().toBinaryString());
        assertFalse(display.lit(4));
    }

    @Test
    void ledLightsOnlyOnKnownOne() {
        Netlist nl = new Netlist();
        Net a = nl.net("a", 1);
        Input in = nl.add("A", new Input(1), a);
        Led led = nl.add("led", new Led(), a);
        Simulator sim = new Simulator(nl);
        assertFalse(led.isOn());
        in.set(sim, 1);
        sim.settle();
        assertTrue(led.isOn());
        in.set(sim, Value.X);
        sim.settle();
        assertFalse(led.isOn());
    }
}
