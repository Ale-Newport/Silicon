package io.github.alenewport.silicon.hdl;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.schematic.*;
import java.util.Set;
import org.junit.jupiter.api.Test;

class VerilogExporterTest {
    /** Joins a pin to every other pin tagged {@code net} by dropping a tunnel onto it. */
    static void tag(Project p, Schematic s, String partId, String pin, String net) {
        Part part = s.part(partId);
        for (PartType.Pin x : p.typeOf(part, PartLibrary.standard()).pins(part))
            if (x.name().equals(pin)) {
                s.add(new Part(s.newId("tun"), PartLibrary.TUNNEL, part.pinPosition(x.offset())).set("label", net).set("width", x.width()));
                return;
            }
        throw new IllegalArgumentException("no pin " + pin);
    }

    static Part port(Schematic s, String type, String name, int width, int x, int y) {
        return s.add(new Part(name, type, new Point(x, y)).set("label", name).set("width", width));
    }

    /** A sheet exercising every exportable part, wires with a T-junction and a crossing, and two subcircuits. */
    static Project sample() {
        Project p = new Project("sample");
        Schematic top = p.addCircuit(new Schematic("top"));
        Schematic half = p.addCircuit(new Schematic("half adder"));
        port(half, PartLibrary.PIN_IN, "a", 1, 0, 0);
        port(half, PartLibrary.PIN_IN, "b", 1, 0, 4);
        port(half, PartLibrary.PIN_OUT, "s", 1, 40, 0);
        port(half, PartLibrary.PIN_OUT, "c", 1, 40, 4);
        half.add(new Part("x", "XOR", new Point(10, 0)).set("delay", 2));
        half.add(new Part("n", "AND", new Point(10, 10)).set("delay", 0));
        for (String[] t : new String[][]{{"a", "out", "a"}, {"b", "out", "b"}, {"x", "in0", "a"}, {"x", "in1", "b"}, {"n", "in0", "a"},
                {"n", "in1", "b"}, {"x", "out", "s"}, {"s", "in", "s"}, {"n", "out", "c"}, {"c", "in", "c"}})
            tag(p, half, t[0], t[1], t[2]);

        String[][] ins = {{"a", "1"}, {"b", "1"}, {"c", "1"}, {"clk", "1"}, {"rst", "1"}, {"en", "1"}, {"x", "4"}, {"y", "4"}};
        for (int i = 0; i < ins.length; i++) {
            port(top, PartLibrary.PIN_IN, ins[i][0], Integer.parseInt(ins[i][1]), 0, 4 * i);
            tag(p, top, ins[i][0], "out", ins[i][0]);
        }
        top.add(new Part("g1", "AND", new Point(20, 0)).set("inputs", 3).set("delay", 2));
        tag(p, top, "g1", "in0", "a");
        tag(p, top, "g1", "in1", "b");
        tag(p, top, "g1", "in2", "c");
        tag(p, top, "g1", "out", "and3");
        top.add(new Part("g2", "NAND", new Point(20, 10)).set("delay", 0));
        tag(p, top, "g2", "in0", "a");
        tag(p, top, "g2", "in1", "b");
        tag(p, top, "g2", "out", "nand");
        top.add(new Part("g3", "XNOR", new Point(20, 20)).set("width", 4));
        tag(p, top, "g3", "in0", "x");
        tag(p, top, "g3", "in1", "y");
        tag(p, top, "g3", "out", "xn");
        top.add(new Part("g4", "NOR", new Point(20, 30)).set("width", 4).set("inputs", 2));
        tag(p, top, "g4", "in0", "x");
        tag(p, top, "g4", "in1", "k");
        tag(p, top, "g4", "out", "o_nor");
        top.add(new Part("k1", "CONST", new Point(10, 40)).set("width", 4).set("value", "0xA"));
        tag(p, top, "k1", "out", "k");
        top.add(new Part("one", "CONST", new Point(10, 44)).set("value", "1"));
        tag(p, top, "one", "out", "one");
        top.add(new Part("zero", "CONST", new Point(10, 48)).set("value", "0"));
        tag(p, top, "zero", "out", "zero");
        top.add(new Part("buf", "BUFFER", new Point(20, 40)).set("delay", 2));
        tag(p, top, "buf", "in", "nand");
        tag(p, top, "buf", "out", "o_buf");
        top.add(new Part("t1", "TRISTATE", new Point(20, 50)).set("width", 4));
        tag(p, top, "t1", "in", "x");
        tag(p, top, "t1", "en", "a");
        tag(p, top, "t1", "out", "bus");
        top.add(new Part("t2", "TRISTATE", new Point(20, 60)).set("width", 4).set("delay", 3));
        tag(p, top, "t2", "in", "y");
        tag(p, top, "t2", "en", "b");
        tag(p, top, "t2", "out", "bus");
        top.add(new Part("d1", "DFF", new Point(20, 70)).set("width", 4));
        tag(p, top, "d1", "D", "xn");
        tag(p, top, "d1", "CLK", "clk");
        tag(p, top, "d1", "EN", "en");
        tag(p, top, "d1", "RST", "rst");
        tag(p, top, "d1", "Q", "q1");
        top.add(new Part("d2", "DFF", new Point(20, 80)).set("edge", "falling"));
        tag(p, top, "d2", "D", "and3");
        tag(p, top, "d2", "CLK", "clk");
        tag(p, top, "d2", "EN", "one");
        tag(p, top, "d2", "RST", "zero");
        tag(p, top, "d2", "Q", "q2");
        top.add(new Part("u1", PartLibrary.SUB, new Point(20, 90)).set("circuit", "half adder"));
        tag(p, top, "u1", "a", "a");
        tag(p, top, "u1", "b", "q2");
        tag(p, top, "u1", "s", "hs");
        top.add(new Part("u2", PartLibrary.SUB, new Point(20, 100)).set("circuit", "half adder"));
        tag(p, top, "u2", "a", "b");   // u2.b and u2.c left open
        tag(p, top, "u2", "s", "hs2");
        top.add(new Part("probe", "PROBE", new Point(30, 100)).set("width", 4));
        tag(p, top, "probe", "in", "bus");
        top.add(new Part("led", "LED", new Point(30, 104)));
        tag(p, top, "led", "in", "hs");

        // Real wires: NOT at (40,0) whose output (43,1) runs right to a T-junction feeding two output
        // pins, crossed (without connecting) by a vertical wire of another net.
        top.add(new Part("inv", "NOT", new Point(40, 0)).set("delay", 3));
        tag(p, top, "inv", "in", "and3");
        top.wire(43, 1, 60, 1);
        port(top, PartLibrary.PIN_OUT, "o_not", 1, 60, 1);
        top.wire(50, 1, 50, 6);
        port(top, PartLibrary.PIN_OUT, "o_not2", 1, 50, 6);
        port(top, PartLibrary.PIN_OUT, "o_cross", 1, 55, -4);
        top.wire(55, -4, 55, 8);
        top.add(new Part("in_cross", PartLibrary.TUNNEL, new Point(55, 8)).set("label", "nand"));
        for (String o : new String[]{"o_buf", "xn", "o_nor", "bus", "q1", "q2", "hs", "hs2"}) {
            Part out = port(top, PartLibrary.PIN_OUT, o, o.equals("xn") || o.equals("o_nor") || o.equals("bus") || o.equals("q1") ? 4 : 1, 70, 0);
            out.moveTo(new Point(70, 4 * top.parts().size()));
            tag(p, top, o, "in", o);
        }
        return p;
    }

    @Test
    void exportedVerilogMatchesTheSchematicIncludingDelays() {
        Project p = sample();
        String v = VerilogExporter.export(p);
        assertTrue(v.contains("module half_adder(input a, input b, output s, output c);"), v);
        assertTrue(v.contains("assign #2 s = a ^ b;"), v);
        assertTrue(v.contains("assign o_not2 = o_not;") || v.contains("assign o_not = o_not2;"), v);
        assertTrue(v.contains("@(clk or zero);"), v);
        HdlDesign d = HdlDesign.elaborate("export.v", v, "top", HdlRunner.Limits.DEFAULT);
        Equivalence.check(Equivalence.of(p), Equivalence.of(d), 7, Set.of("clk"), 4);
    }

    @Test
    void translatedDesignsSurviveExportBothWays() {
        String[][] designs = {
                {HdlExamplesTest.example("half_adder"), "half_adder", ""},
                {HdlExamplesTest.example("full_adder") + HdlTranslatorTest.ADD3, "add3", ""},
                {HdlExamplesTest.example("dff_reset"), "dff_reset", "clk"},
                {HdlTranslatorTest.SR, "sr", "clk"},
                {HdlTranslatorTest.BUS, "bus", ""}};
        for (String[] t : designs) {
            Set<String> clocks = t[2].isEmpty() ? Set.of() : Set.of(t[2]);
            Project p = HdlTranslator.translate("t.v", t[0], t[1]);
            String v = VerilogExporter.export(p);
            HdlDesign exported = HdlDesign.elaborate("export.v", v, t[1], HdlRunner.Limits.DEFAULT);
            // Schematic -> Verilog keeps exact timing; HDL -> schematic -> Verilog keeps behaviour
            // (a register's NBA becomes a flip-flop with one unit of delay).
            Equivalence.check(Equivalence.of(p), Equivalence.of(exported), 11, clocks, 3);
            Equivalence.check(Equivalence.of(HdlDesign.elaborate(t[0], t[1])), Equivalence.of(exported), 13, clocks, 0);
        }
    }

    @Test
    void identifiersAreSanitized() {
        Project p = new Project("p");
        Schematic s = p.addCircuit(new Schematic("2 module"));
        port(s, PartLibrary.PIN_IN, "wire", 1, 0, 0);
        port(s, PartLibrary.PIN_IN, "a b", 1, 0, 4);
        port(s, PartLibrary.PIN_OUT, "out-1", 1, 20, 0);
        s.add(new Part("and", "AND", new Point(10, 0)));
        tag(p, s, "wire", "out", "n");
        tag(p, s, "and", "in0", "n");
        tag(p, s, "a b", "out", "m");
        tag(p, s, "and", "in1", "m");
        tag(p, s, "and", "out", "o");
        tag(p, s, "out-1", "in", "o");
        String v = VerilogExporter.export(p);
        assertTrue(v.contains("module _2_module(input wire_, input a_b, output out_1);"), v);
        assertTrue(v.contains("assign #1 out_1 = wire_ & a_b;"), v);
        HdlDesign.elaborate(v, "_2_module");
    }

    @Test
    void partsWithoutFaithfulVerilogAreRefused() {
        record Case(String type, String expect) { }
        for (Case c : new Case[]{new Case("SWITCH", "interactive inputs"), new Case("BUTTON", "interactive inputs"),
                new Case("CLOCK", "free-running clocks")}) {
            Project p = new Project("p");
            Schematic s = p.addCircuit(new Schematic("m"));
            s.add(new Part("src", c.type, new Point(0, 0)));
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> VerilogExporter.export(p));
            assertEquals("circuit 'm', part 'src' (" + c.type + "): " + e.getMessage().substring(e.getMessage().indexOf("): ") + 3), e.getMessage());
            assertTrue(e.getMessage().contains(c.expect), e.getMessage());
        }

        PartLibrary lib = HdlPartsTest.library();
        HdlParts.register(lib, "module bb(input a, output y); assign y = a; endmodule", "bb");
        Project p = new Project("p");
        p.addCircuit(new Schematic("m")).add(new Part("u", "HDL:bb", new Point(0, 0)));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> VerilogExporter.export(p, "m", lib)).getMessage().contains("black boxes"));

        Project dff = new Project("p");
        Schematic s = dff.addCircuit(new Schematic("m"));
        s.add(new Part("r", "DFF", new Point(0, 0)));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> VerilogExporter.export(dff)).getMessage().contains("EN is not driven"));

        Project shorted = new Project("p");
        Schematic t = shorted.addCircuit(new Schematic("m"));
        port(t, PartLibrary.PIN_IN, "a", 1, 0, 0);
        port(t, PartLibrary.PIN_IN, "b", 1, 0, 4);
        t.wire(2, 0, 2, 4);
        t.wire(2, 4, 4, 4);
        t.wire(4, 4, 4, 0);
        t.wire(4, 0, 2, 0);
        t.part("b").moveTo(new Point(2, 2));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> VerilogExporter.export(shorted)).getMessage().contains("shorted"));

        Project dup = new Project("p");
        Schematic u = dup.addCircuit(new Schematic("m"));
        port(u, PartLibrary.PIN_IN, "a", 1, 0, 0);
        u.add(new Part("a2", PartLibrary.PIN_IN, new Point(0, 4)).set("label", "a"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> VerilogExporter.export(dup)).getMessage().contains("two ports are named 'a'"));

        Project bad = new Project("p");
        Schematic w = bad.addCircuit(new Schematic("m"));
        port(w, PartLibrary.PIN_IN, "a", 4, 0, 0);
        port(w, PartLibrary.PIN_OUT, "y", 1, 2, 0);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> VerilogExporter.export(bad)).getMessage().contains("schematic has errors"));
    }

    @Test
    void longWiredChainExportsQuickly() {
        int n = 100_000;
        Project p = new Project("chain");
        Schematic s = p.addCircuit(new Schematic("chain"));
        port(s, PartLibrary.PIN_IN, "a", 1, -12, 0);   // pin at (-10, 0)
        s.wire(-10, 0, 0, 0);
        for (int i = 0; i < n; i++) {
            s.parts().add(new Part("g" + i, "NOT", new Point(10 * i, -1)));  // in (10i, 0), out (10i + 3, 0); ids are unique
            s.wire(10 * i + 3, 0, 10 * i + 10, 0);
        }
        port(s, PartLibrary.PIN_OUT, "y", 1, 10 * n, 0);
        String v = assertTimeoutPreemptively(java.time.Duration.ofSeconds(20), () -> VerilogExporter.export(p));
        assertTrue(v.contains("output y") && v.contains("endmodule"), "exported");
    }
}
