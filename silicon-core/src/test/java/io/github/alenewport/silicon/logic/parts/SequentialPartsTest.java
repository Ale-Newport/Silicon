package io.github.alenewport.silicon.logic.parts;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import org.junit.jupiter.api.Test;

class SequentialPartsTest {
    @Test
    void srLatchSetResetHoldAndForbidden() {
        PartBench b = new PartBench(new SrLatch());
        assertEquals("0", b.out(0));
        assertEquals("1", b.out(1));
        b.apply("1", "0");
        assertEquals("1", b.out(0));
        b.apply("0", "0");
        assertEquals("1", b.out(0), "holds");
        b.apply("0", "1");
        assertEquals("0", b.out(0));
        assertEquals("1", b.out(1));
        b.apply("1", "1");
        assertEquals("0", b.out(0));
        assertEquals("0", b.out(1), "forbidden input drives both low");
        b.apply("0", "0");
        assertEquals("X", b.out(0), "simultaneous release races");
        b.apply("1", "0");
        assertEquals("1", b.out(0));
        b.apply("X", "0");
        assertEquals("1", b.out(0), "set or hold of a 1 is still 1");
        b.apply("0", "X");
        assertEquals("X", b.out(0));
    }

    @Test
    void dLatchIsTransparentWhileEnabled() {
        PartBench b = new PartBench(new DLatch(4));
        b.apply("1010", "1");
        assertEquals("1010", b.out(0));
        assertEquals("0101", b.out(1));
        b.apply("0110", "1");
        assertEquals("0110", b.out(0), "follows d");
        b.apply(null, "0");
        b.apply("1111", null);
        assertEquals("0110", b.out(0), "holds");
        b.apply("0111", "X");
        assertEquals("011X", b.out(0), "only bits equal in old and new are kept");
    }

    @Test
    void jkFlipFlopTruthTable() {
        PartBench b = new PartBench(new JkFlipFlop());
        b.apply("1", "0", "0");
        b.clock(2);
        assertEquals("1", b.out(0));
        b.apply("0", "0", null);
        b.clock(2);
        assertEquals("1", b.out(0), "hold");
        b.apply("1", "1", null);
        b.clock(2);
        assertEquals("0", b.out(0), "toggle");
        b.clock(2);
        assertEquals("1", b.out(0));
        b.apply("0", "1", null);
        b.clock(2);
        assertEquals("0", b.out(0));
        assertEquals("1", b.out(1));
        b.apply("X", "1", null);
        b.clock(2);
        assertEquals("X", b.out(0), "reset gives 0 but toggle gives 1");
    }

    @Test
    void tFlipFlopTogglesAndUnknownClockMerges() {
        PartBench b = new PartBench(new TFlipFlop());
        b.apply("1", "0");
        b.clock(1);
        assertEquals("1", b.out(0));
        b.clock(1);
        assertEquals("0", b.out(0));
        b.apply("0", null);
        b.clock(1);
        assertEquals("0", b.out(0));
        b.apply(null, "X");
        assertEquals("0", b.out(0), "t=0: edge or not, q stays");
        b.apply("1", "0");
        b.apply(null, "X");
        assertEquals("X", b.out(0));
    }

    @Test
    void counterCountsLoadsWrapsAndResets() {
        PartBench b = new PartBench(new Counter(3));
        b.apply("0", "1", "1", "0", "000", "0");
        for (int i = 1; i <= 9; i++) {
            b.clock(Counter.CLK);
            assertEquals(i % 8, b.outs()[0].asLong());
            assertEquals(i % 8 == 7 ? "1" : "0", b.out(1));
        }
        b.apply(null, null, "0", null, null, null);
        b.clock(Counter.CLK);
        assertEquals(0, b.outs()[0].asLong(), "down from 1");
        assertEquals("1", b.out(1), "will wrap downwards");
        b.clock(Counter.CLK);
        assertEquals(7, b.outs()[0].asLong());
        b.apply(null, "0", null, null, null, null);
        b.clock(Counter.CLK);
        assertEquals(7, b.outs()[0].asLong(), "disabled");
        assertEquals("0", b.out(1));
        b.apply(null, null, null, "1", "101", null);
        b.clock(Counter.CLK);
        assertEquals(5, b.outs()[0].asLong(), "load ignores enable");
        b.apply(null, null, null, null, null, "1");
        assertEquals(0, b.outs()[0].asLong(), "asynchronous reset");
        b.clock(Counter.CLK);
        assertEquals(0, b.outs()[0].asLong(), "reset dominates load");
        b.apply(null, "1", "1", "0", null, "0");
        b.apply(null, "X", null, null, null, null);
        b.clock(Counter.CLK);
        assertEquals("00X", b.out(0), "maybe counted from 0");
    }

    @Test
    void shiftRegisterShiftsAndLoads() {
        PartBench b = new PartBench(new ShiftRegister(4));
        b.apply("0", "1", "1", "0", "0000");
        b.clock(ShiftRegister.CLK);
        b.apply(null, null, "0", null, null);
        b.clock(ShiftRegister.CLK);
        b.apply(null, null, "1", null, null);
        b.clock(ShiftRegister.CLK);
        assertEquals("0101", b.out(0));
        b.apply(null, null, "X", null, null);
        b.clock(ShiftRegister.CLK);
        assertEquals("101X", b.out(0));
        b.apply(null, null, null, "1", "1100");
        b.clock(ShiftRegister.CLK);
        assertEquals("1100", b.out(0));
        b.apply(null, "0", null, "0", null);
        b.clock(ShiftRegister.CLK);
        assertEquals("1100", b.out(0), "disabled");
    }

    @Test
    void ramWritesOnEdgeAndReadsAsynchronously() {
        Ram ram = new Ram(3, 8);
        ram.load(6, 0xAA, 0xBB);
        PartBench b = new PartBench(ram);
        b.apply("110", "00000000", "0", "0");
        assertEquals(0xAA, b.outs()[0].asLong());
        b.apply("111", null, null, null);
        assertEquals(0xBB, b.outs()[0].asLong(), "read follows the address without a clock");
        b.apply("010", "00010010", "1", null);
        assertEquals(0, b.outs()[0].asLong(), "no write before the edge");
        b.clock(3);
        assertEquals(0x12, b.outs()[0].asLong());
        b.apply("01X", null, "0", null);
        assertEquals("XXXXXXXX", b.out(0));
        b.apply("01X", "00010011", "1", null);
        b.clock(3);
        assertEquals("0001001X", ram.read(2).toBinaryString(), "uncertain address merges into both cells");
        assertEquals("000X00XX", ram.read(3).toBinaryString());
        assertEquals(0xAA, ram.read(6).asLong());
        b.sim.reset();
        assertEquals(0xAA, ram.read(6).asLong(), "contents survive reset");
        assertThrows(IllegalArgumentException.class, () -> new Ram(21, 8));
        assertThrows(IllegalArgumentException.class, () -> ram.load(7, 1, 2));
    }

    @Test
    void romReadsContents() {
        PartBench b = new PartBench(new Rom(2, 8, 0x11, 0x22, 0x1FF));
        assertEquals(0x11, b.apply("00")[0].asLong());
        assertEquals(0xFF, b.apply("10")[0].asLong(), "truncated to data width");
        assertEquals(0, b.apply("11")[0].asLong(), "past the contents");
        assertEquals("XXXXXXXX", b.apply("1Z")[0].toBinaryString());
        assertThrows(IllegalArgumentException.class, () -> new Rom(1, 8, 1, 2, 3));
    }

    @Test
    void snapshotRestoresSequentialState() {
        Netlist nl = new Netlist();
        Net clk = nl.net("clk", 1), q = nl.net("q", 4), c = nl.net("c", 1);
        nl.add("clock", new Clock(2), clk);
        nl.add("cnt", new Counter(4), clk, null, null, null, null, null, q, c);
        Simulator sim = new Simulator(nl);
        sim.run(10);
        Simulator.Snapshot s = sim.snapshot();
        sim.run(20);
        Value later = q.value();
        sim.restore(s);
        assertNotEquals(later, q.value());
        sim.run(20);
        assertEquals(later, q.value());
    }
}
