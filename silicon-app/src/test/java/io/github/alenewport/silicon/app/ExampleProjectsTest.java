package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.parts.Probe;
import io.github.alenewport.silicon.schematic.Elaboration;
import io.github.alenewport.silicon.schematic.Elaborator;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The larger example projects do what their descriptions say. */
class ExampleProjectsTest {
    private Elaboration e;
    private Simulator sim;

    private void open(String file) throws Exception {
        e = Elaborator.elaborate(Examples.all().stream().filter(x -> x.file().equals(file)).findFirst().orElseThrow().load());
        assertEquals(List.of(), e.diagnostics(), file);
        sim = new Simulator(e.netlist());
    }

    private void set(String input, long v) {
        e.inputs().get(input).set(sim, v);
        sim.settle();
    }

    private long out(String part) { return ((Probe) e.component(part)).value().asLong(); }

    @Test
    void aluAddsWithCarryAndComputesTheOtherOps() throws Exception {
        open("alu.silicon");
        set("a", 200);
        set("b", 100);
        set("op", 0);
        assertEquals(44, out("y"), "200 + 100 wraps to 44");
        assertEquals(1, out("carry"));
        set("op", 1);
        assertEquals(100, out("y"));
        assertEquals(0, out("zero"));
        set("b", 200);
        assertEquals(1, out("zero"), "a - a is zero");
        set("op", 6);
        assertEquals(55, out("y"), "NOT 200");
    }

    @Test
    void registerFileWritesOnClockAndReadsByAddress() throws Exception {
        open("register-file.silicon");
        for (String in : List.of("wdata", "waddr", "we", "clk", "raddr")) set(in, 0);
        set("wdata", 77);
        set("waddr", 2);
        set("we", 1);
        set("clk", 1);
        set("clk", 0);
        set("we", 0);
        set("wdata", 5);
        set("clk", 1);
        set("clk", 0);
        set("raddr", 2);
        assertEquals(77, out("rdata"), "register 2 kept 77; the write with we=0 did nothing");
        assertEquals(77, out("show2"));
        set("raddr", 1);
        assertEquals(0, out("rdata"));
    }
}
