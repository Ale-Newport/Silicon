package io.github.alenewport.silicon.hdl;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.hdl.HdlRunner.Limits;
import io.github.alenewport.silicon.hdl.HdlRunner.Result;
import io.github.alenewport.silicon.hdl.HdlRunner.Stop;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.util.List;
import org.junit.jupiter.api.Test;

class HdlSimulationTest {
    static Result run(String src) {
        Result r = HdlRunner.run("t.v", src, "t", Limits.DEFAULT);
        assertNotEquals(Stop.ERROR, r.stop(), r.message());
        return r;
    }

    /** Wraps statements in a testbench module and returns its output. */
    static List<String> tb(String decls, String body) {
        return run("module t; " + decls + " initial begin " + body + " end endmodule").output();
    }

    @Test
    void literalsInAllForms() {
        List<String> out = tb("reg [7:0] a; reg [3:0] b; integer i;",
                "a = 8'hFF; $display(\"%b %h %d\", a, a, a); b = 4'b10xz; $display(\"%b\", b);"
                        + "i = 'd3; $display(\"%0d\", i); a = 8'bz; $display(\"%b\", a); a = 8'b1x; $display(\"%b\", a);"
                        + "i = 12; $display(\"%0d %0h %0b %o\", i, i, i, 8'o17); a = 8'sd5; $display(\"%0d\", -4'sd3);"
                        + "a = 4 'b 1_0_1; $display(\"%0d %0d\", a, 'hx);");
        assertEquals(List.of("11111111 ff 255", "10xz", "3", "zzzzzzzz", "0000001x", "12 c 1100 017", "-3", "5 x"), out);
    }

    @Test
    void widthAndSignRules() {
        List<String> out = tb("reg [3:0] a, b; reg [4:0] s; reg c; reg [7:0] w; reg signed [7:0] sv; integer i;",
                "a = 4'hF; b = 4'h1; s = a + b; {c, a} = a + b; $display(\"%0d %0d %0d\", s, c, a);"
                        + "w = 8'h80; sv = 8'h80; $display(\"%b %b\", w >>> 2, sv >>> 2);"
                        + "$display(\"%0d %0d\", sv < 0, w < 0);"           // signed vs unsigned compare
                        + "i = -7; $display(\"%0d %0d\", i / 2, i % 2);"
                        + "a = 4'd9; $display(\"%b %b\", a / 4'd0, a % 4'd0);"
                        + "$display(\"%b %b %b %b\", 4'b10x0 == 4'b10x0, 4'b10x0 === 4'b10x0, 4'b1000 == 4'b0x00, 4'b1x00 !== 4'b1x00);"
                        + "$display(\"%b %b\", 1'bx ? 4'b1100 : 4'b1010, {2{2'b10}});"
                        + "$display(\"%b %b %b %b\", &4'b1111, |4'b0000, ^4'b0111, ~^4'b0111);"
                        + "$display(\"%b %b\", !4'b0, 2'b01 && 2'bx0);"
                        + "a = 4'b0110; $display(\"%b %b %b\", a[2:1], a[0], {a[3], a[1:0], 1'b1});"
                        + "$display(\"%0d\", $signed(4'b1111) + 0);"
                        + "w = (8'd200 + 8'd100) >> 1; i = (8'd200 + 8'd100) >> 1; $display(\"%0d %0d\", w, i);"); // context width decides the carry
        assertEquals(List.of("16 1 0", "00100000 11100000", "1 0", "-3 -1", "xxxx xxxx", "x 1 0 0", "1xx0 1010",
                "1 0 1 0", "1 x", "11 0 0101", "-1", "22 150"), out);
    }

    @Test
    void nonBlockingAssignmentsSwapAndShift() {
        String src = """
                module t;
                  reg clk = 0, a = 0, b = 1;
                  reg [3:0] q1, q2, q3;
                  reg d;
                  always @(posedge clk) begin a <= b; b <= a; end
                  always @(posedge clk) q1 <= {q1[2:0], d};
                  always @(posedge clk) q2 <= q1;
                  always @(posedge clk) q3 <= q2;
                  initial begin
                    q1 = 0; q2 = 0; q3 = 0; d = 1;
                    repeat (3) begin #5 clk = 1; #5 clk = 0; $display("%b%b %b %b %b", a, b, q1, q2, q3); end
                    $finish;
                  end
                endmodule
                """;
        Result r = run(src);
        assertEquals(Stop.FINISH, r.stop());
        assertEquals(List.of("10 0001 0000 0000", "01 0011 0001 0000", "10 0111 0011 0001"), r.output());
    }

    @Test
    void blockingAssignmentsAreSeenImmediately() {
        assertEquals(List.of("3 3"), tb("reg [3:0] a, b;", "a = 1; a = a + 2; b = a; $display(\"%0d %0d\", a, b);"));
    }

    @Test
    void combinationalAlwaysCaseAndAssign() {
        String src = """
                module t;
                  reg [1:0] sel; reg [3:0] a, b, c, d; reg [3:0] y; wire [3:0] z;
                  always @* case (sel) 2'd0: y = a; 2'd1: y = b; 2'd2: y = c; default: y = d; endcase
                  assign #1 z = y ^ 4'b1111;
                  integer i;
                  initial begin
                    a = 1; b = 2; c = 3; d = 4;
                    for (i = 0; i < 4; i = i + 1) begin sel = i; #2 $display("%0d %0d %b", sel, y, z); end
                  end
                endmodule
                """;
        assertEquals(List.of("0 1 1110", "1 2 1101", "2 3 1100", "3 4 1011"), run(src).output());
    }

    @Test
    void casezAndCasexDontCares() {
        String src = """
                module t;
                  reg [3:0] v; reg [7:0] r1, r2;
                  always @* begin
                    casez (v) 4'b1???: r1 = 1; 4'b01??: r1 = 2; 4'b001?: r1 = 3; default: r1 = 0; endcase
                    casex (v) 4'b1x1x: r2 = 1; 4'bz1zz: r2 = 2; default: r2 = 9; endcase
                  end
                  initial begin
                    v = 4'b1010; #1 $display("%0d %0d", r1, r2);
                    v = 4'b0110; #1 $display("%0d %0d", r1, r2);
                    v = 4'b0011; #1 $display("%0d %0d", r1, r2);
                    v = 4'b0000; #1 $display("%0d %0d", r1, r2);
                  end
                endmodule
                """;
        assertEquals(List.of("1 1", "2 2", "3 9", "0 9"), run(src).output());
    }

    @Test
    void hierarchyParametersAndPrimitives() {
        String src = """
                module inv #(parameter W = 1) (input [W-1:0] a, output [W-1:0] y);
                  assign y = ~a;
                endmodule
                module ha(a, b, s, c);
                  input a, b; output s, c;
                  xor g1 (s, a, b);
                  and (c, a, b);
                endmodule
                module t;
                  reg [3:0] x; wire [3:0] nx; wire [7:0] wide; reg p, q; wire s, c, tb, en;
                  inv #(4) u1 (x, nx);
                  inv #(.W(8)) u2 (.a({x, x}), .y(wide));
                  ha h (.a(p), .b(q), .s(s), .c(c));
                  bufif1 (tb, p, q);
                  initial begin
                    x = 4'b0011; p = 1; q = 0;
                    #1 $display("%b %b %b%b %b", nx, wide, s, c, tb);
                    q = 1;
                    #1 $display("%b%b %b", s, c, tb);
                  end
                endmodule
                """;
        Result r = run(src);
        assertEquals(List.of("1100 11001100 10 z", "01 1"), r.output());
        assertEquals(Value.of(4, 0b1100), r.values().get("u1/y"));
        assertNotNull(r.design().net("h/s"));
    }

    @Test
    void loopsMonitorStrobeAndTime() {
        String src = """
                module t;
                  reg clk = 0; reg [3:0] n = 0; integer k;
                  always #5 clk = ~clk;
                  always @(posedge clk) n <= n + 1;
                  initial begin
                    $monitor("%t n=%0d", $time, n);
                    k = 0;
                    while (k < 2) begin @(negedge clk); k = k + 1; end
                    $strobe("strobe %0d", n);
                    wait (n == 4) $display("four at %0t", $time);
                    #1 $finish;
                  end
                endmodule
                """;
        Result r = run(src);
        assertEquals(Stop.FINISH, r.stop());
        assertEquals(List.of(
                "                   0 n=0", "                   5 n=1", "                  15 n=2", "strobe 2",
                "                  25 n=3", "four at 35", "                  35 n=4"), r.output());
        assertEquals(36, r.time());
    }

    @Test
    void runsAreBoundedAndErrorsLocated() {
        Result forever = HdlRunner.run("t.v", "module t; reg c = 0; always #1 c = ~c; endmodule", "t", new Limits(100, 1_000_000, 100, 100, 1000));
        assertEquals(Stop.TIME_LIMIT, forever.stop());
        assertEquals(100, forever.time());

        Result spin = HdlRunner.run("t.v", "module t; integer i; initial begin\n forever i = i + 1; end endmodule", "t", Limits.DEFAULT);
        assertEquals(Stop.ERROR, spin.stop());
        assertTrue(spin.message().startsWith("t.v:1:"), spin.message());

        Result chatty = HdlRunner.run("t.v", "module t; initial forever #1 $display(\"x\"); endmodule", "t", new Limits(1_000_000, 1_000_000, 10, 100, 1000));
        assertEquals(Stop.OUTPUT_LIMIT, chatty.stop());
        assertEquals(10, chatty.output().size());

        Result osc = HdlRunner.run("t.v", "module t; reg e = 0; wire a; assign a = ~(a & e); initial #1 e = 1; endmodule", "t", Limits.DEFAULT);
        assertEquals(Stop.ERROR, osc.stop());
        assertTrue(osc.message().contains("did not converge"), osc.message());
    }

    @Test
    void designsCanBeDrivenFromJava() {
        HdlDesign d = HdlDesign.elaborate("module m(input [3:0] a, b, output [4:0] s); assign s = a + b; endmodule", "m");
        Simulator sim = new Simulator(d.netlist());
        d.inputs().get("a").set(sim, 9);
        d.inputs().get("b").set(sim, 8);
        sim.settle();
        assertEquals(Value.of(5, 17), d.outputs().get("s").value());
    }
}
