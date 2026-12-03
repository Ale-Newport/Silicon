package io.github.alenewport.silicon.logic.parts;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import org.junit.jupiter.api.Test;

class RoutingPartsTest {
    @Test
    void muxSelectsAndMergesOnUnknownSelect() {
        PartBench b = new PartBench(new Mux(2, 4));
        b.apply("0001", "0011", "0111", "1111", "10");
        assertEquals("0111", b.out(0));
        b.apply(null, null, null, null, "1X"); // d2 or d3
        assertEquals("X111", b.out(0));
        b.apply(null, null, null, null, "XX");
        assertEquals("XXX1", b.out(0));
        b.apply(null, null, null, null, "Z0"); // Z select behaves like X
        assertEquals("0XX1", b.out(0));
        b.apply("ZZZZ", null, null, null, "00");
        assertEquals("XXXX", b.out(0), "a floating data input reads X");
    }

    @Test
    void demuxRoutesToOneOutput() {
        PartBench b = new PartBench(new Demux(2, 3));
        b.apply("101", "10");
        assertEquals("000", b.out(0));
        assertEquals("101", b.out(2));
        b.apply(null, "X0");
        assertEquals("X0X", b.out(0));
        assertEquals("000", b.out(1));
        assertEquals("X0X", b.out(2));
        assertEquals("000", b.out(3));
    }

    @Test
    void decoderIsOneHotWithEnable() {
        PartBench b = new PartBench(new Decoder(3));
        for (int s = 0; s < 8; s++) {
            b.apply(Value.of(3, s), Value.ONE);
            for (int i = 0; i < 8; i++) assertEquals(i == s ? "1" : "0", b.out(i));
        }
        b.apply(null, Value.ZERO);
        for (int i = 0; i < 8; i++) assertEquals("0", b.out(i));
        b.apply("1X0", "1");
        assertEquals("X", b.out(4));
        assertEquals("X", b.out(6));
        assertEquals("0", b.out(5));
        b.apply("100", "X");
        assertEquals("X", b.out(4));
        assertEquals("0", b.out(3));
    }

    @Test
    void decoderEnableDefaultsToOnWhenUnconnected() {
        Netlist nl = new Netlist();
        Net sel = nl.net("sel", 1), y0 = nl.net("y0", 1), y1 = nl.net("y1", 1);
        Input in = nl.add("S", new Input(1), sel);
        nl.add("d", new Decoder(1), sel, null, y0, y1);
        Simulator sim = new Simulator(nl);
        in.set(sim, 1);
        sim.settle();
        assertEquals(Value.ZERO, y0.value());
        assertEquals(Value.ONE, y1.value());
    }

    @Test
    void priorityEncoderPicksHighestSetInput() {
        PartBench b = new PartBench(new PriorityEncoder(2));
        b.apply("0", "0", "0", "0");
        assertEquals("00", b.out(0));
        assertEquals("0", b.out(1));
        b.apply("1", "0", "1", "0");
        assertEquals("10", b.out(0));
        assertEquals("1", b.out(1));
        b.apply("1", "1", "1", "1");
        assertEquals("11", b.out(0));
        b.apply("1", "0", "0", "X"); // 3 or 0
        assertEquals("XX", b.out(0));
        assertEquals("1", b.out(1));
        b.apply("0", "0", "1", "X"); // 3 or 2
        assertEquals("1X", b.out(0));
        b.apply("0", "0", "0", "X"); // 3 or none
        assertEquals("XX", b.out(0));
        assertEquals("X", b.out(1));
        b.apply("0", "0", "0", "1");
        assertEquals("11", b.out(0));
    }

    @Test
    void splitterAndJoinerAreInverseWiring() {
        PartBench s = new PartBench(new Splitter(3, 1, 4));
        s.apply("1010_1_X0Z");
        assertEquals("X0Z", s.out(0));
        assertEquals("1", s.out(1));
        assertEquals("1010", s.out(2));
        PartBench j = new PartBench(new Joiner(3, 1, 4));
        j.apply("X0Z", "1", "1010");
        assertEquals("10101X0Z", j.out(0));
        assertThrows(IllegalArgumentException.class, () -> new Joiner(40, 30));
        assertThrows(IllegalArgumentException.class, () -> new Splitter(0, 3));
    }

    @Test
    void bitExtenderZeroAndSign() {
        PartBench z = new PartBench(new BitExtender(4, 8, false));
        z.apply("1001");
        assertEquals("00001001", z.out(0));
        PartBench s = new PartBench(new BitExtender(4, 8, true));
        s.apply("1001");
        assertEquals("11111001", s.out(0));
        s.apply("0111");
        assertEquals("00000111", s.out(0));
        s.apply("X001");
        assertEquals("XXXXX001", s.out(0));
        PartBench t = new PartBench(new BitExtender(8, 3, true));
        t.apply("11110101");
        assertEquals("101", t.out(0));
        PartBench w = new PartBench(new BitExtender(32, 64, true));
        w.apply(Value.of(32, 0x80000000L));
        assertEquals(0xFFFFFFFF80000000L, w.outs()[0].asLong());
    }
}
