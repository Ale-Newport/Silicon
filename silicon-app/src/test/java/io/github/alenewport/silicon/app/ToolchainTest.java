package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cc.Pos;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Building and running workspace programs without the UI. */
class ToolchainTest {
    private static Toolchain.Build build(String name, String text) {
        return Toolchain.build(new Toolchain.SourceFile(name, SourceLang.ofFile(name), text, null));
    }

    private static Target run(String name, String text) {
        Toolchain.Build b = build(name, text);
        assertTrue(b.ok(), () -> b.diagnostics().toString());
        return Target.load(b.program());
    }

    @Test
    void assemblyMainPrintsAndExitsThroughTheRuntime() {
        Target t = run("hello.s", """
                    .globl main
                main:
                    addi sp, sp, -16
                    sw ra, 12(sp)
                    li a0, 'H'
                    call putchar
                    li a0, 'i'
                    call putchar
                    lw ra, 12(sp)
                    addi sp, sp, 16
                    li a0, 42
                    ret
                """);
        assertEquals(Target.Stop.HALTED, Target.runToEnd(t, null, 10_000));
        assertEquals("Hi", t.takeOutput());
        assertEquals(42, t.exitCode());
        assertEquals(new Pos("hello.s", 5, 1), t.source(t.disassembly(0x8000_0000L, 0, 200).stream()
                .filter(l -> l.text().startsWith("li a0, 72") || l.text().startsWith("addi a0, zero, 72")).findFirst().orElseThrow().address()));
    }

    @Test
    void assemblyErrorsAreLocated() {
        Toolchain.Build b = build("bad.s", "main:\n    addi a0, a0\n");
        assertFalse(b.ok());
        Toolchain.Diag d = b.diagnostics().getFirst();
        assertEquals("bad.s", d.file());
        assertEquals(2, d.line());
        assertTrue(d.column() > 0, d.toString());
        assertEquals("define a global 'main' (called by the runtime) or '_start'", build("x.s", "nop\n").diagnostics().getFirst().message());
    }

    @Test
    void siliconCReadsTheConsoleAndMapsLines() {
        Target t = run("echo.sc", """
                extern int putchar(int c);
                extern int getchar();
                int main() {
                    int n = 0;
                    while (1) {
                        int c = getchar();
                        if (c == '\\n') break;
                        putchar(c + 1);
                        n++;
                    }
                    return n;
                }
                """);
        assertEquals(Target.Stop.WAITING_INPUT, Target.runToEnd(t, null, 100_000), "waits for input without using the budget");
        long waitingAt = t.instret();
        assertEquals(Target.Stop.WAITING_INPUT, t.run(1000));
        assertTrue(t.instret() - waitingAt < 10, "waiting does not spin");
        assertEquals(Target.Stop.HALTED, Target.runToEnd(t, "HAL 9000 and a line longer than the UART FIFO\n", 1_000_000));
        assertEquals("IBM!:111!boe!b!mjof!mpohfs!uibo!uif!VBSU!GJGP", t.takeOutput());
        assertEquals(45, t.exitCode());
        Pos p = t.source(t.pc());
        assertNull(p, "halted inside the runtime");
        assertTrue(t.disassembly(0x8000_0000L, 0, 400).stream().anyMatch(l -> l.source() != null && l.source().line() == 8 && l.source().file().equals("echo.sc")));
    }

    @Test
    void siliconCErrorsComeFromTheCompiler() {
        Toolchain.Build b = build("e.sc", "int main() {\n  return x;\n}\n");
        assertFalse(b.ok());
        assertEquals(List.of("e.sc:2:10: error: undeclared identifier 'x'"), b.diagnostics().stream().map(Object::toString).toList());
        assertEquals("define 'int main()': the runtime calls it and exits with its result", build("f.sc", "int f() { return 1; }").diagnostics().getFirst().message());
        Toolchain.Build link = build("g.sc", "extern int nothing(); int main() { return nothing(); }");
        assertFalse(link.ok());
        assertTrue(link.diagnostics().getFirst().message().contains("nothing"), link.diagnostics().toString());
    }

    @Test
    void trapsAndEndlessLoopsAreReported() {
        Target t = run("trap.s", ".globl main\nmain:\n  lw a0, 0(zero)\n  ret\n");
        assertEquals(Target.Stop.FAULT, Target.runToEnd(t, null, 1000));
        assertEquals("trap: load access fault at 0x80000000".length(), t.fault().indexOf(" (mtval"), t.fault());
        assertTrue(t.fault().startsWith("trap: load access fault at 0x8"), t.fault());

        Target loop = run("loop.s", ".globl main\nmain:\n  j main\n");
        assertEquals(Target.Stop.BUDGET, Target.runToEnd(loop, null, 5000));
        assertEquals(5000, loop.instret());
    }

    @Test
    void breakpointsStopBeforeTheInstruction() {
        Target t = run("bp.s", ".globl main\nmain:\n  li a0, 1\n  li a0, 2\n  li a0, 3\n  ret\n");
        long second = t.disassembly(t.pc(), 0, 50).stream().filter(l -> l.source() != null && l.source().line() == 4).findFirst().orElseThrow().address();
        t.setBreakpoints(Set.of(second));
        assertEquals(Target.Stop.BREAKPOINT, t.run(1000));
        assertEquals(second, t.pc());
        assertEquals(1, t.registers().stream().filter(r -> r.name().equals("a0")).findFirst().orElseThrow().value());
        assertEquals(Target.Stop.BUDGET, t.step());
        assertEquals(Target.Stop.HALTED, t.run(1000));
        assertEquals(3, t.exitCode());
    }

    @Test
    void isaProgramsRunOnTheChosenCpu() {
        Toolchain.Build b = Toolchain.build(new Toolchain.SourceFile("sum.asm", SourceLang.ISA_ASM, """
                    LD r0, #0
                    LD r1, #5
                loop:
                    ADD r0, r1
                    DEC r1
                    JNZ loop
                    HLT
                """, "byte8"));
        assertTrue(b.ok(), b.diagnostics().toString());
        Target t = Target.load(b.program());
        assertEquals(Target.Stop.HALTED, Target.runToEnd(t, null, 1000));
        assertEquals(15, t.registers().stream().filter(r -> r.name().equals("r0")).findFirst().orElseThrow().value());
        assertEquals(8, t.cellBits());
        assertEquals("loop", t.disassembly(4, 0, 0).getFirst().label());
        assertEquals(new Pos("sum.asm", 4, 1), t.source(4));

        Toolchain.Build bad = Toolchain.build(new Toolchain.SourceFile("bad.asm", SourceLang.ISA_ASM, "  FROB r9\n", "byte8"));
        assertFalse(bad.ok());
        assertEquals(1, bad.diagnostics().getFirst().line());
    }

    @Test
    void everyNewSourceTemplateBuildsAndRuns() {
        for (SourceLang lang : SourceLang.values())
            for (String isa : lang == SourceLang.ISA_ASM ? io.github.alenewport.silicon.isa.IsaLoader.BUNDLED : List.of("")) {
                String name = "t" + lang.extension;
                Toolchain.Build b = Toolchain.build(new Toolchain.SourceFile(name, lang, CodeTab.template(lang, isa), lang == SourceLang.ISA_ASM ? isa : null));
                assertTrue(b.ok(), lang + " " + isa + ": " + b.diagnostics());
                if (lang == SourceLang.VERILOG) {
                    assertEquals(List.of("a=1 b=1 y=1"), ProgramEngine.simulate((Toolchain.VerilogProgram) b.program()).output());
                    continue;
                }
                Target t = Target.load(b.program());
                assertEquals(Target.Stop.HALTED, Target.runToEnd(t, null, 100_000), lang + " " + isa + " " + t.fault());
                if (lang != SourceLang.ISA_ASM) assertTrue(t.takeOutput().startsWith("Hello from"), lang.toString());
            }
    }

    @Test
    void riscvDisassemblyShowsLocalLabels() {
        Target t = run("l.s", ".globl main\nmain:\n  li a0, 0\nloop:\n  addi a0, a0, 1\n  ret\n");
        assertEquals(List.of("main", "loop"), t.disassembly(t.symbol("main"), 0, 1).stream().map(Target.Line::label).toList());
    }

    @Test
    void verilogChecksAndPicksTheTestbench() {
        String v = """
                // module commented_out(input a);
                module inv(input a, output y);
                  assign y = ~a;
                endmodule
                module tb_inv;
                  reg a; wire y;
                  inv dut(a, y);
                  initial begin a = 0; #1 $display("y=%b", y); end
                endmodule
                """;
        assertEquals(List.of("inv", "tb_inv"), Toolchain.modules(v));
        assertEquals("tb_inv", Toolchain.defaultTop(v));
        Toolchain.Build b = build("inv.v", v);
        assertTrue(b.ok());
        assertEquals("tb_inv", ((Toolchain.VerilogProgram) b.program()).top());
        Toolchain.Build bad = build("bad.v", "module m(input a);\n  assign q = a;\nendmodule\n");
        assertFalse(bad.ok());
        assertEquals(2, bad.diagnostics().getFirst().line());
    }

    @Test
    void unclosedVerilogCommentsScanInLinearTime() {
        String v = "module m; endmodule\n" + "/* x\n".repeat(40_000); // 200 KB of unclosed comments
        assertEquals(List.of("m"), assertTimeoutPreemptively(Duration.ofSeconds(2), () -> Toolchain.modules(v)));
        assertEquals(List.of(), Toolchain.modules("/* module hidden;"), "an unclosed comment runs to the end");
    }
}
