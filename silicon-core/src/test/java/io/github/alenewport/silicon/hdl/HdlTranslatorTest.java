package io.github.alenewport.silicon.hdl;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.schematic.*;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class HdlTranslatorTest {
    static final String ADD3 = """
                module add3(input a0, b0, a1, b1, a2, b2, cin, output s0, s1, s2, cout);
                  wire c1, c2;
                  full_adder f0 (a0, b0, cin, s0, c1);
                  full_adder f1 (.a(a1), .b(b1), .cin(c1), .sum(s1), .cout(c2));
                  full_adder f2 (.cin(c2), .a(a2), .b(b2), .cout(cout), .sum(s2));
                endmodule
                """;

    static final String SR = """
                module sr(input clk, input rst_n, input en, input d, output q3, output [1:0] pair);
                  reg q0, q1, q2, q3;
                  reg [1:0] pair;
                  always @(negedge clk or negedge rst_n)
                    if (!rst_n) begin q0 <= 0; q1 <= 1'b0; q2 <= 0; q3 <= 0; end
                    else if (en) begin q0 <= d; q1 <= q0; q2 <= q1; q3 <= ~q2 ^ d; end
                  always @(posedge clk) pair <= ~pair;
                endmodule
                """;

    static final String BUS = """
                module inv #(parameter W = 1) (input [W-1:0] a, output [W-1:0] y);
                  assign y = ~a;
                endmodule
                module bus(input [3:0] a, input [3:0] b, input e1, input e2, input p, input q, output [3:0] y, output [3:0] ny,
                           output [1:0] n2, output t, output wide, output k);
                  assign y = e1 ? a : 4'bz;
                  assign y = e2 ? b : 'bz;
                  inv #(4) i4 (.a(y), .y(ny));
                  inv #(.W(2)) i2 (2'b10, n2);
                  bufif0 (t, p, q);
                  bufif1 (t, q, p);
                  assign wide = p & q & e1 & e2 & p & q & e1 & e2 & ~p & 1'b1;
                  wire mid;
                  nand #2 (mid, p, q);
                  assign k = ~(mid ^ q) | 1'b0;
                endmodule
                """;

    static Project roundTrip(String src, String top, String... clocks) {
        Project p = HdlTranslator.translate("t.v", src, top);
        assertEquals(top, p.mainCircuit());
        Equivalence.check(Equivalence.of(HdlDesign.elaborate(src, top)), Equivalence.of(p), 42, Set.of(clocks), 0);
        noOverlaps(p);
        return p;
    }

    /** Part bodies never overlap, so the sheet is readable. */
    static void noOverlaps(Project p) {
        for (Schematic s : p.circuits().values()) {
            List<Part> parts = s.parts();
            for (int i = 0; i < parts.size(); i++)
                for (int j = i + 1; j < parts.size(); j++) {
                    Part a = parts.get(i), b = parts.get(j);
                    Point sa = p.typeOf(a, PartLibrary.standard()).size(a), sb = p.typeOf(b, PartLibrary.standard()).size(b);
                    boolean apart = a.position().x() + sa.x() < b.position().x() || b.position().x() + sb.x() < a.position().x()
                            || a.position().y() + sa.y() < b.position().y() || b.position().y() + sb.y() < a.position().y();
                    assertTrue(apart, s.name() + ": " + a.id() + " overlaps " + b.id());
                }
        }
    }

    @Test
    void gateLevelExamplesTranslateEquivalently() {
        roundTrip(HdlExamplesTest.example("half_adder"), "half_adder");
        roundTrip(HdlExamplesTest.example("full_adder"), "full_adder");
        Project p = roundTrip(HdlExamplesTest.example("full_adder") + ADD3, "add3");
        assertEquals(Set.of("add3", "full_adder"), p.circuits().keySet());
        assertEquals(3, p.circuit("add3").parts().stream().filter(x -> x.type().equals(PartLibrary.SUB)).count());
    }

    @Test
    void registersWithResetAndEnableTranslateToFlipFlops() {
        Project p = roundTrip(HdlExamplesTest.example("dff_reset"), "dff_reset", "clk");
        assertEquals(1, p.circuit("dff_reset").parts().stream().filter(x -> x.type().equals("DFF")).count());
        roundTrip(SR, "sr", "clk");
    }

    @Test
    void tristatesConstantsChainsAndParameters() {
        roundTrip(BUS, "bus");
    }

    static final String SELECTS = """
                module sel(input [7:0] a, input [3:0] b, input c, input [0:3] d,
                           output [7:0] y, output [3:0] z, output [11:0] w, output [7:0] r, output [1:0] p,
                           output [5:0] q, output e, output [2:0] t, output [3:0] u);
                  assign y = {a[3:0], a[7:4]};
                  assign z = ~b;
                  assign w = {b, a} ^ 12'h0f0;
                  assign r = b;
                  assign {p, q[5:2]} = {c, b[3], b};
                  assign q[1:0] = {2{c}};
                  assign e = d[0] & d[3];
                  assign t = a;
                  assign u[2] = c;
                endmodule
                """;

    @Test
    void selectsConcatenationsAndWidthChangesUseSplittersAndJoiners() {
        Project p = roundTrip(SELECTS, "sel");
        assertTrue(p.circuit("sel").parts().stream().anyMatch(x -> x.type().equals("SPLITTER")));
        assertTrue(p.circuit("sel").parts().stream().anyMatch(x -> x.type().equals("JOINER")));
    }

    @Test
    void vectorExamplesTranslateEquivalently() {
        roundTrip(HdlExamplesTest.example("ripple_adder4"), "ripple_adder4");
        // Unused padding inputs switch the checker to 400 random vectors, enough to fill all 8 bits.
        roundTrip(HdlExamplesTest.example("shift_register") + """
                module sr_padded(input clk, input en, input din, input [15:0] pad, output [7:0] q, output dout);
                  shift_register #(8) s (clk, en, din, q, dout);
                endmodule
                """, "sr_padded", "clk");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "counter4       | counter4       | operator '+'",
            "alu8           | alu8           | an always block",
            "mux            | mux2           | the conditional operator",
            "decoder        | decoder3to8    | the conditional operator",
            "traffic_light  | traffic_light  | a statement other than",
            "register_file  | register_file  | a statement other than",
            "half_adder     | tb_half_adder  | an initial block"})
    void unsupportedConstructsAreRejectedWithLocation(String file, String top, String construct) {
        HdlException e = assertThrows(HdlException.class, () -> HdlTranslator.translate(file + ".v", HdlExamplesTest.example(file), top));
        assertTrue(e.getMessage().startsWith(file + ".v:"), e.getMessage());
        assertTrue(e.getMessage().contains("cannot translate " + construct), e.getMessage());
    }

    @Test
    void widthChangesAndOtherShapesAreRejected() {
        String[][] cases = {
                {"module m(input signed [3:0] a, output signed [7:0] y); assign y = ~a; endmodule", "sign extension"},
                {"module m(input [3:0] a, input [1:0] i, output y); assign y = a[i]; endmodule", "a variable index"},
                {"module m(input a, b, output [1:0] y); assign y[1:0] = {a, b}; assign y[0] = a; endmodule", "overlapping drivers"},
                {"module m(inout a); endmodule", "inout port 'a'"},
                {"module m(input c, input d, output reg q); always @(posedge c) q = d; endmodule", "a blocking assignment"},
                {"module m(input c, r, d, output reg q); always @(posedge c or posedge r) if (r) q <= 1; else q <= d; endmodule", "a reset value other than 0"},
                {"module m(input c, d, output reg q); always @(posedge c) if (d) q <= 0; else q <= 1; endmodule", "if/else inside a register"},
                {"module m(input [1:0] e, a, output y); assign y = e ? a : 1'bz; endmodule", "a 2-bit tri-state enable"},
                {"module m(output y); assign y = 1'bx; endmodule", "a constant with x or z bits"},
                {"module m(input a, output y); reg r; assign y = a; endmodule", "variable 'r'"},
        };
        for (String[] c : cases) {
            HdlException e = assertThrows(HdlException.class, () -> HdlTranslator.translate("m.v", c[0], "m"), c[0]);
            assertTrue(e.getMessage().contains(c[1]), e.getMessage());
        }
    }
}
