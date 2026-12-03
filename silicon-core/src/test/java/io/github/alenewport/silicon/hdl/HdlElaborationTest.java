package io.github.alenewport.silicon.hdl;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Simulator;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class HdlElaborationTest {
    static String error(String src, String top) {
        return assertThrows(HdlException.class, () -> HdlDesign.elaborate("e.v", src, top, HdlRunner.Limits.DEFAULT)).getMessage();
    }

    static void has(String actual, String part) { assertTrue(actual.contains(part), actual); }

    static String error(String body) { return error("module t;\n" + body + "\nendmodule", "t"); }

    @Test
    void semanticErrorsAreLocated() {
        assertEquals("e.v:2:10: undeclared identifier 'b'", error("wire a = b;"));
        assertEquals("e.v:2:17: procedural assignment to net 'a' (declare it as reg)", error("wire a; initial a = 1;"));
        assertEquals("e.v:2:15: continuous assignment to variable 'r' (declare it as wire)", error("reg r; assign r = 1;"));
        has(error("wire [64:0] w;"), "at most 64 bits");
        has(error("wire [39:0] a, b; wire c = {a, b} == 0;"), "80 bits wide");
        has(error("wire [3:0] a; wire [1:0] b = a[5:4];"), "outside a[3:0]");
        has(error("wire [3:0] a; wire [1:0] b = a[0:1];"), "reversed");
        has(error("wire [3:0] a; reg i; wire [1:0] b = a[i:0];"), "part-select bounds must be constant");
        has(error("reg [3:0] a; initial a[a] = 1;"), "constant bit index");
        has(error("wire w; wire [w:0] v;"), "'w' is not a constant");
        has(error("parameter P = 1; assign P = 2;"), "cannot assign to parameter");
        has(error("initial $display(\"%d %d\", 1);"), "format needs 2 argument(s) but 1 follow");
        has(error("initial $fopen(\"x\");"), "unsupported system task $fopen");
        has(error("initial @* ;"), "@* has nothing to wait for");
        has(error("wire a; wire a;"), "duplicate declaration of 'a'");
        has(error("t2 u ();"), "unknown module 't2'");
        has(error("module x; endmodule", "y"), "no module named 'y'; defined: x");
    }

    @Test
    void portAndParameterErrors() {
        String sub = "module s #(parameter W = 2) (input [W-1:0] a, output [W-1:0] y); assign y = a; endmodule\n";
        has(error(sub + "module t; reg [1:0] r; s u (.a(r), .y(r)); endmodule", "t"), "'y' must connect to a net, but 'r' is a reg");
        has(error(sub + "module t; s u (.nope()); endmodule", "t"), "module 's' has no port 'nope'");
        has(error(sub + "module t; wire [1:0] w; s u (w, w, w); endmodule", "t"), "has only 2 port(s)");
        has(error(sub + "module t; s u (2'b01, 2'b10); endmodule", "t"), "output port 'y' of 's' must connect to");
        has(error(sub + "module t; s #(.V(1)) u (); endmodule", "t"), "no overridable parameter 'V'");
        has(error(sub + "module t; wire [1:0] w; s u (.a(w), .a(w)); endmodule", "t"), "connected twice");
        has(error("module a(x); input reg x; endmodule", "a"), "input port 'x' cannot be a reg");
        has(error("module a(x); endmodule", "a"), "port 'x' of module 'a' has no input/output declaration");
        has(error("module a; b u (); endmodule module b; a u (); endmodule", "a"), "recursive instantiation of module 'a'");
        has(error("module a(output reg [3:0] q, input c); always @(posedge c) q <= 1; endmodule module t; reg [3:0] r; a u(.q(r[0]), .c(1'b0)); endmodule", "t"),
                "continuous assignment to variable 'r'");
    }

    @Test
    void exponentialHierarchiesAreBounded() {
        StringBuilder src = new StringBuilder("module m0; wire a, b; endmodule\n");
        for (int i = 1; i <= 12; i++)
            src.append("module m").append(i).append("; m").append(i - 1).append(" a(), b(), c(), d(); endmodule\n");
        has(error(src.toString(), "m12"), "design exceeds");
    }

    @Test
    void snapshotsRewindProcessesAndVariables() {
        HdlDesign d = HdlDesign.elaborate(HdlExamplesTest.example("traffic_light").replace("$finish;", ""), "tb_traffic_light");
        Simulator sim = new Simulator(d.netlist());
        sim.runUntil(97);
        Simulator.Snapshot snap = sim.snapshot();
        List<String> first = new ArrayList<>(), second = new ArrayList<>();
        Simulator.Listener l = (t, n, v) -> first.add(t + " " + n.name() + "=" + v);
        sim.addListener(l);
        sim.runUntil(260);
        sim.removeListener(l);
        sim.restore(snap);
        sim.addListener((t, n, v) -> second.add(t + " " + n.name() + "=" + v));
        sim.runUntil(260);
        assertTrue(first.size() > 50);
        assertEquals(first, second);
    }
}
