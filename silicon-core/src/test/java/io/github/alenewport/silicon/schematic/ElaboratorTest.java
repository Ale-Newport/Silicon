package io.github.alenewport.silicon.schematic;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Probe;
import org.junit.jupiter.api.Test;

class ElaboratorTest {
    /** Half adder: inputs a (0,0) and b (0,4); XOR at (10,0), AND at (10,6). */
    static Schematic halfAdder(String name, boolean ports) {
        Schematic s = new Schematic(name);
        String in = ports ? PartLibrary.PIN_IN : "SWITCH", out = ports ? PartLibrary.PIN_OUT : "LED";
        // Inputs: PIN_IN pin at (x+2, y); SWITCH pin at (x+3, y+1).
        s.add(new Part("a", in, ports ? new Point(0, 0) : new Point(-1, -1)).set("label", "a"));
        s.add(new Part("b", in, ports ? new Point(0, 4) : new Point(-1, 3)).set("label", "b"));
        s.add(new Part("x", "XOR", new Point(10, 0)));   // in0 (10,0) in1 (10,2) out (14,1)
        s.add(new Part("c", "AND", new Point(10, 6)));   // in0 (10,6) in1 (10,8) out (14,7)
        s.add(new Part("s", out, ports ? new Point(20, 1) : new Point(20, 0)).set("label", "sum"));
        s.add(new Part("co", out, ports ? new Point(20, 7) : new Point(20, 6)).set("label", "carry"));
        s.wire(2, 0, 10, 0);       // a -> xor.in0
        s.wire(6, 0, 6, 6);        // T-junction down from a's wire
        s.wire(6, 6, 10, 6);       // -> and.in0
        s.wire(2, 4, 8, 4);        // b
        s.wire(8, 2, 8, 8);        // vertical through (8,4): crosses nothing it shouldn't
        s.wire(8, 2, 10, 2);       // -> xor.in1
        s.wire(8, 8, 10, 8);       // -> and.in1
        s.wire(14, 1, 20, 1);
        s.wire(14, 7, 20, 7);
        return s;
    }

    @Test
    void halfAdderSheetSimulates() {
        Project p = new Project("t");
        p.addCircuit(halfAdder("ha", false));
        Elaboration e = Elaborator.elaborate(p);
        assertEquals(java.util.List.of(), e.diagnostics());
        Simulator sim = new Simulator(e.netlist());
        for (int a = 0; a < 2; a++)
            for (int b = 0; b < 2; b++) {
                e.inputs().get("a").set(sim, a);
                e.inputs().get("b").set(sim, b);
                sim.settle();
                assertEquals(Value.of((a ^ b) == 1), ((Probe) e.component("s")).value(), "sum " + a + b);
                assertEquals(Value.of((a & b) == 1), ((Probe) e.component("co")).value(), "carry " + a + b);
            }
        assertNotNull(e.wireNet("", 0));
        assertSame(e.wireNet("", 0), e.wireNet("", 2), "T-junction joins the branch");
    }

    @Test
    void unwiredFlipFlopEnableAndResetUseTheirDefaults() {
        Project p = new Project("ff");
        Schematic s = p.addCircuit(new Schematic("ff"));
        s.add(new Part("d", PartLibrary.PIN_IN, new Point(-12, 1)).set("label", "d"));    // pin (-10, 1)
        s.add(new Part("clk", PartLibrary.PIN_IN, new Point(-12, 3)).set("label", "clk")); // pin (-10, 3)
        s.add(new Part("r", "DFF", new Point(0, 0)));                                     // D (0,1) CLK (0,3) Q (5,1)
        s.add(new Part("q", PartLibrary.PIN_OUT, new Point(10, 1)).set("label", "q"));
        s.wire(-10, 1, 0, 1).wire(-10, 3, 0, 3).wire(5, 1, 10, 1);
        Elaboration e = Elaborator.elaborate(p);
        assertEquals(java.util.List.of(), e.diagnostics());
        Simulator sim = new Simulator(e.netlist());
        Probe q = (Probe) e.component("q");
        for (int bit : new int[]{1, 0, 1}) {
            e.inputs().get("d").set(sim, bit);
            e.inputs().get("clk").set(sim, 0);
            sim.settle();
            e.inputs().get("clk").set(sim, 1);
            sim.settle();
            assertEquals(Value.of(bit == 1), q.value(), "EN unwired means enabled, RST unwired means not reset");
        }
    }

    @Test
    void longInverterChainElaboratesQuickly() {
        int n = 100_001;  // odd, so the output is the inverted input
        Project p = new Project("chain");
        Schematic s = p.addCircuit(new Schematic("chain"));
        s.add(new Part("in", PartLibrary.PIN_IN, new Point(-12, 0)).set("label", "in"));  // pin at (-10, 0)
        s.wire(-10, 0, 0, 0);
        for (int i = 0; i < n; i++) {
            s.parts().add(new Part("g" + i, "NOT", new Point(10 * i, -1)));  // in (10i, 0), out (10i + 3, 0); ids are unique
            s.wire(10 * i + 3, 0, 10 * i + 10, 0);
        }
        s.add(new Part("out", PartLibrary.PIN_OUT, new Point(10 * n, 0)).set("label", "out"));
        Elaboration e = assertTimeoutPreemptively(java.time.Duration.ofSeconds(20), () -> Elaborator.elaborate(p));
        assertEquals(java.util.List.of(), e.diagnostics());
        Simulator sim = new Simulator(e.netlist());
        e.inputs().get("in").set(sim, 0);
        sim.settle();
        assertEquals(Value.of(true), ((Probe) e.component("out")).value(), "odd number of inverters");
    }

    @Test
    void fullAdderFromTwoHalfAdderSubcircuits() {
        Project p = new Project("fa");
        Schematic top = p.addCircuit(new Schematic("full"));
        p.addCircuit(halfAdder("ha", true));
        // SUB pins: inputs a (x,y+1) b (x,y+3); outputs sum (x+6,y+1) carry (x+6,y+3)
        top.add(new Part("A", PartLibrary.PIN_IN, new Point(0, 0)).set("label", "A"));
        top.add(new Part("B", PartLibrary.PIN_IN, new Point(0, 2)).set("label", "B"));
        top.add(new Part("CI", PartLibrary.PIN_IN, new Point(0, 10)).set("label", "CI"));
        top.add(new Part("h1", PartLibrary.SUB, new Point(10, -1)).set("circuit", "ha"));
        top.add(new Part("h2", PartLibrary.SUB, new Point(30, 9)).set("circuit", "ha"));
        top.add(new Part("or", "OR", new Point(50, 2)));  // in0 (50,2) in1 (50,4) out (54,3)
        top.add(new Part("S", PartLibrary.PIN_OUT, new Point(60, 10)).set("label", "S"));
        top.add(new Part("CO", PartLibrary.PIN_OUT, new Point(60, 3)).set("label", "CO"));
        top.wire(2, 0, 10, 0).wire(2, 2, 10, 2);              // A, B into h1
        top.wire(16, 0, 24, 0).wire(24, 0, 24, 10).wire(24, 10, 30, 10); // h1.sum -> h2.a
        top.wire(2, 10, 20, 10).wire(20, 10, 20, 12).wire(20, 12, 30, 12); // CI -> h2.b
        top.wire(16, 2, 50, 2);                                // h1.carry -> or.in0
        top.wire(36, 12, 44, 12).wire(44, 12, 44, 4).wire(44, 4, 50, 4); // h2.carry -> or.in1
        top.wire(54, 3, 60, 3);
        top.wire(36, 10, 60, 10);
        Elaboration e = Elaborator.elaborate(p);
        assertEquals(java.util.List.of(), e.diagnostics());
        assertNotNull(e.component("h1/x"), "hierarchical names");
        Simulator sim = new Simulator(e.netlist());
        for (int v = 0; v < 8; v++) {
            e.inputs().get("A").set(sim, v & 1);
            e.inputs().get("B").set(sim, v >> 1 & 1);
            e.inputs().get("CI").set(sim, v >> 2);
            sim.settle();
            int sum = (v & 1) + (v >> 1 & 1) + (v >> 2);
            assertEquals(Value.of((sum & 1) == 1), ((Probe) e.component("S")).value(), "S for " + v);
            assertEquals(Value.of(sum >= 2), ((Probe) e.component("CO")).value(), "CO for " + v);
        }
    }

    @Test
    void reportsWidthMismatchUnknownTypesAndRecursion() {
        Project p = new Project("bad");
        Schematic s = p.addCircuit(new Schematic("main"));
        s.add(new Part("w", "SWITCH", new Point(0, 0)).set("width", 4));  // out (3,1)
        s.add(new Part("n", "NOT", new Point(3, 0)));                     // in (3,1) is 1 bit
        s.add(new Part("q", "NOPE", new Point(9, 9)));
        Elaboration e = Elaborator.elaborate(p);
        assertTrue(e.diagnostics().stream().anyMatch(d -> d.message().contains("4 bits") || d.message().contains("1 bits")), e.diagnostics().toString());
        assertTrue(e.diagnostics().stream().anyMatch(d -> d.message().contains("unknown part type NOPE")));

        Project r = new Project("rec");
        Schematic loop = r.addCircuit(new Schematic("loop"));
        loop.add(new Part("self", PartLibrary.SUB, new Point(0, 0)).set("circuit", "loop"));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> Elaborator.elaborate(r));
        assertTrue(ex.getMessage().contains("recursive"));
    }

    @Test
    void tunnelsJoinByLabelAndCrossingWiresDoNot() {
        Project p = new Project("t");
        Schematic s = p.addCircuit(new Schematic("main"));
        s.add(new Part("sw", "SWITCH", new Point(0, 0)));               // out (3,1)
        s.add(new Part("t1", PartLibrary.TUNNEL, new Point(5, 1)).set("label", "x"));
        s.add(new Part("t2", PartLibrary.TUNNEL, new Point(40, 1)).set("label", "x"));
        s.add(new Part("led", "LED", new Point(45, 0)));                // in (45,1)
        s.wire(3, 1, 5, 1).wire(40, 1, 45, 1);
        s.wire(20, -5, 20, 5).wire(15, 0, 25, 0);                         // a cross, no junction dot
        Elaboration e = Elaborator.elaborate(p);
        assertEquals(java.util.List.of(), e.diagnostics());
        Simulator sim = new Simulator(e.netlist());
        e.inputs().get("sw").set(sim, 1);
        sim.settle();
        assertEquals(Value.ONE, ((Probe) e.component("led")).value());
        assertNull(e.wireNet("", 2), "floating wires have no net");
    }

    @Test
    void unlabelledTunnelUsesTheLabelTheInspectorShows() {
        Project p = new Project("t");
        Schematic s = p.addCircuit(new Schematic("main"));
        s.add(new Part("sw", "SWITCH", new Point(0, 0)));               // out (3,1)
        s.add(new Part("t1", PartLibrary.TUNNEL, new Point(3, 1)));     // label unset: shows "net"
        s.add(new Part("t2", PartLibrary.TUNNEL, new Point(20, 1)).set("label", "net"));
        s.add(new Part("led", "LED", new Point(20, 0)));                // in (20,1)
        Elaboration e = Elaborator.elaborate(p);
        assertEquals(java.util.List.of(), e.diagnostics());
        Simulator sim = new Simulator(e.netlist());
        e.inputs().get("sw").set(sim, 1);
        sim.settle();
        assertEquals(Value.ONE, ((Probe) e.component("led")).value());
    }

    @Test
    void subcircuitWithTwoPortsOfTheSameNameIsReported() {
        Project p = new Project("dup");
        Schematic top = p.addCircuit(new Schematic("top"));
        Schematic child = p.addCircuit(new Schematic("child"));
        child.add(new Part("i1", PartLibrary.PIN_IN, new Point(0, 0)).set("label", "a"));
        child.add(new Part("i2", PartLibrary.PIN_IN, new Point(0, 4)).set("label", "a"));
        top.add(new Part("u1", PartLibrary.SUB, new Point(10, 0)).set("circuit", "child"));
        Elaboration e = Elaborator.elaborate(p);
        assertTrue(e.diagnostics().stream().anyMatch(d -> d.partId().equals("u1") && d.message().contains("two ports are named 'a'")),
                e.diagnostics().toString());
    }

    @Test
    void subcircuitWithABadPortWidthIsADiagnosticNotACrash() {
        Project p = new Project("wide");
        Schematic top = p.addCircuit(new Schematic("top"));
        Schematic child = p.addCircuit(new Schematic("child"));
        child.add(new Part("i", PartLibrary.PIN_IN, new Point(0, 0)).set("width", 999));
        top.add(new Part("u1", PartLibrary.SUB, new Point(10, 0)).set("circuit", "child"));
        Elaboration e = Elaborator.elaborate(p);
        assertTrue(e.diagnostics().stream().anyMatch(d -> d.partId().equals("u1") && d.message().contains("Bit width")),
                e.diagnostics().toString());
    }

    @Test
    void totalMemorySizeIsBounded() {
        Project p = new Project("mem");
        Schematic s = p.addCircuit(new Schematic("main"));
        int n = 17;  // 2^24 words fill sixteen 2^20-word RAMs
        for (int i = 0; i < n; i++) s.add(new Part("r" + i, "RAM", new Point(0, 20 * i)).set("addrBits", 20));
        Elaboration e = Elaborator.elaborate(p);
        assertEquals(1, e.diagnostics().size(), e.diagnostics().toString());
        assertTrue(e.diagnostics().getFirst().message().contains("words in total"));
    }
}
