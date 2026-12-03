package io.github.alenewport.silicon.hdl;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.hdl.Ast.*;
import io.github.alenewport.silicon.logic.Value;
import java.util.Map;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.StringLength;
import org.junit.jupiter.api.Test;

class ParserTest {
    static HdlException error(String src) {
        return assertThrows(HdlException.class, () -> Parser.parse("f.v", src));
    }

    @Test
    void parsesAnsiAndNonAnsiModulesWithParameters() {
        Map<String, ModuleDecl> m = Parser.parse("f.v", """
                `timescale 1ns/1ps
                module a #(parameter W = 8, N = 2) (input wire [W-1:0] x, y, output reg signed [3:0] q = 0);
                  localparam [1:0] S0 = 2'd0, S1 = 2'd1;
                  always @(posedge x[0] or negedge y[0]) q <= {N{2'b01}};
                endmodule
                /* block
                   comment */
                module b(p, q);
                  input p; output q; reg q;
                  a #(.W(4)) u (.x(), .y(4'hF), .q());
                  and #2 g1 (q, p, p), g2 (q, p, p);
                endmodule
                """);
        assertEquals(java.util.List.of("a", "b"), java.util.List.copyOf(m.keySet()));
        ModuleDecl a = m.get("a");
        assertEquals(java.util.List.of("x", "y", "q"), a.ports());
        assertEquals(2, a.headerParams().size());
        Decl q = (Decl) a.items().get(2);
        assertTrue(q.reg() && q.signed() && q.init() != null);
        ModuleDecl b = m.get("b");
        assertTrue(b.items().stream().anyMatch(i -> i instanceof ModInst mi && mi.module().equals("a") && mi.ports().size() == 3));
        assertEquals(2, b.items().stream().filter(i -> i instanceof GateInst).count());
    }

    @Test
    void lexesNumbersPrecisely() {
        ModuleDecl m = Parser.parse("f.v", "module m; localparam A = 4'b10xz, B = 'hF, C = 8'sd200, D = 12, E = 16'h?_1; endmodule").get("m");
        Value[] v = m.items().stream().map(i -> ((Num) ((Decl) i).init()).value()).toArray(Value[]::new);
        assertEquals("10XZ", v[0].toBinaryString());
        assertEquals(Value.of(32, 15), v[1]);
        assertEquals(Value.of(8, 200), v[2]);
        assertTrue(((Num) ((Decl) m.items().get(2)).init()).signed());
        assertEquals(Value.of(32, 12), v[3]);
        assertEquals("ZZZZZZZZZZZZ0001", v[4].toBinaryString());
    }

    @Test
    void errorsCarryFileLineAndColumn() {
        HdlException e = error("module m;\n  assign y = a +;\nendmodule");
        assertEquals("f.v", e.file());
        assertEquals(2, e.line());
        assertEquals(17, e.column());
        assertTrue(e.getMessage().startsWith("f.v:2:17: expected an expression"), e.getMessage());

        assertTrue(error("module m;\n  wire [3:0] a\nendmodule").getMessage().startsWith("f.v:3:1: expected ';'"));
        assertTrue(error("module m; /* never closed").getMessage().contains("unterminated block comment"));
        assertTrue(error("module m; initial $display(\"oops); endmodule").getMessage().contains("unterminated string"));
        assertTrue(error("module m; wire a; ").getMessage().contains("no matching 'endmodule'"));
        assertTrue(error("module m; endmodule module m; endmodule").getMessage().contains("duplicate module 'm'"));
        assertTrue(error("module m; localparam X = 65'd1; endmodule").getMessage().contains("64-bit limit"));
        assertTrue(error("module m; localparam X = 4'b102; endmodule").getMessage().contains("invalid digit '2'"));
        assertTrue(error("`define X 1\nmodule m; endmodule").getMessage().contains("`define is not supported"));
    }

    @Test
    void unsupportedConstructsAreNamed() {
        assertTrue(error("module m; genvar i; endmodule").getMessage().contains("generate blocks are not supported"));
        assertTrue(error("module m; function f; endfunction endmodule").getMessage().contains("function declarations are not supported"));
        assertTrue(error("module m; reg [7:0] mem [0:3]; endmodule").getMessage().contains("arrays (memories)"));
        assertTrue(error("module m; reg a; initial a = #5 1; endmodule").getMessage().contains("intra-assignment"));
        assertTrue(error("module m; wire [7:0] a; wire b = a[0+:2]; endmodule").getMessage().contains("indexed part-selects"));
        assertTrue(error("module m; initial fork join endmodule").getMessage().contains("'fork' is not supported"));
        assertTrue(error("module m; wire a = 2 ** 3; endmodule").getMessage().contains("**"));
    }

    @Test
    void deepNestingIsRejectedNotOverflowed() {
        String deep = "module m; wire a = " + "(".repeat(5000) + "1" + ")".repeat(5000) + "; endmodule";
        assertTrue(error(deep).getMessage().contains("nesting deeper"));
        String stmts = "module m; initial " + "begin ".repeat(5000) + "end ".repeat(5000) + "endmodule";
        assertTrue(error(stmts).getMessage().contains("nesting deeper"));
        String unary = "module m; wire a = " + "~".repeat(100_000) + "1; endmodule";
        assertTrue(error(unary).getMessage().contains("nesting deeper"));
        String chain = "module m; wire a = " + "1+".repeat(5000) + "1; endmodule";
        assertTrue(error(chain).getMessage().contains("nesting deeper"));
    }

    @Test
    void hugeDecimalLiteralIsRejectedQuicklyWithoutEchoingIt() {
        String digits = "9".repeat(1_000_000);
        for (String lit : new String[]{digits, "32'd" + digits}) {
            HdlException e = assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> error("module m; wire [31:0] a = " + lit + "; endmodule"));
            assertTrue(e.getMessage().contains("does not fit in 64 bits") && e.getMessage().length() < 200);
        }
        assertDoesNotThrow(() -> Parser.parse("f.v", "module m; wire [31:0] a = " + "0".repeat(40) + "5; endmodule"));
    }

    @Property(tries = 300)
    void arbitraryInputNeverCrashesTheParser(@ForAll @StringLength(max = 200) String junk) {
        try {
            Parser.parse("f.v", "module m; " + junk);
        } catch (HdlException expected) {
            assertTrue(expected.line() >= 1 && expected.column() >= 1);
        }
    }
}
