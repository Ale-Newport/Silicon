package io.github.alenewport.silicon.logic.vcd;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.parts.Clock;
import io.github.alenewport.silicon.logic.parts.DFlipFlop;
import io.github.alenewport.silicon.logic.parts.Not;
import java.io.StringWriter;
import java.util.List;
import org.junit.jupiter.api.Test;

class VcdWriterTest {
    @Test
    void writesHeaderInitialValuesAndChanges() throws Exception {
        Netlist nl = new Netlist();
        Net clk = nl.net("clk", 1), q = nl.net("q", 4), d = nl.net("d", 4);
        nl.add("c", new Clock(5), clk);
        nl.add("n", new Not(4), q, d);
        nl.add("f", new DFlipFlop(4), d, clk, null, null, q);
        Simulator sim = new Simulator(nl);
        StringWriter w = new StringWriter();
        VcdWriter vcd = new VcdWriter(w, sim, List.of(clk, q), "1ns");
        sim.run(12);
        vcd.close();
        String s = w.toString();
        assertTrue(s.contains("$var wire 1 ! clk $end"), s);
        assertTrue(s.contains("$var wire 4 \" q $end"), s);
        assertTrue(s.contains("#5\n1!\n"), s);
        assertTrue(s.contains("b1111 \""), s);
        assertEquals("!", VcdWriter.identifier(0));
        assertEquals("!!", VcdWriter.identifier(94));
    }
}
