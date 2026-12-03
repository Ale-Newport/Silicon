package io.github.alenewport.silicon.cc;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cc.rv32.RvCodegen;
import java.util.List;
import org.junit.jupiter.api.Test;

class RvCodegenTest {
    private static final String GOLDEN_SRC = """
            int counter;
            int* slots[] = {&counter, 0};
            char msg[] = "ok";
            int max(int a, int b) { return a > b ? a : b; }
            void uart_put(char c) { *(volatile uint*)0x10000000 = c; }
            int twice(int x) { counter++; return max(x, 0) * 2; }
            """;

    private static SiliconC.Result compile(SiliconC.Options o, String... srcs) {
        SiliconC.Result r = SiliconC.compile(Cc.sources(srcs), o);
        assertTrue(r.ok(), () -> r.diagnostics().toString());
        return r;
    }

    /** The text of one function, from its label up to and including its {@code ret}. */
    private static String function(String asm, String name) {
        int start = asm.indexOf("\n" + name + ":\n");
        assertTrue(start >= 0, "no function " + name);
        int end = asm.indexOf("\tret\n", start);
        return asm.substring(start + 1, end + 5);
    }

    @Test
    void goldenBranchyLeafFunction() {
        String asm = compile(SiliconC.Options.O1, GOLDEN_SRC).assembly();
        assertEquals("""
                max:
                \taddi sp, sp, -8
                \tsw ra, 4(sp)
                \tsw s0, 0(sp)
                \taddi s0, sp, 8
                \taddi sp, sp, -8
                \tmv t3, a0
                \tmv t4, a1
                .Lmax_0:
                \t# t0.sc:4
                \tbge t4, t3, .Lmax_2
                .Lmax_1:
                \t# t0.sc:4
                \tmv t5, t3
                \tj .Lmax_3
                .Lmax_2:
                \t# t0.sc:4
                \tmv t5, t4
                .Lmax_3:
                \t# t0.sc:4
                \tmv a0, t5
                .Lmax_ret:
                \tlw ra, -4(s0)
                \tmv t0, s0
                \tlw s0, -8(s0)
                \tmv sp, t0
                \tret
                """, function(asm, "max"));
    }

    @Test
    void goldenMemoryMappedStore() {
        String asm = compile(SiliconC.Options.O1, GOLDEN_SRC).assembly();
        assertEquals("""
                uart_put:
                \taddi sp, sp, -8
                \tsw ra, 4(sp)
                \tsw s0, 0(sp)
                \taddi s0, sp, 8
                \taddi sp, sp, -8
                \tmv t3, a0
                .Luart_put_0:
                \t# t0.sc:5
                \tli t0, 268435456
                \tsw t3, 0(t0)
                .Luart_put_ret:
                \tlw ra, -4(s0)
                \tmv t0, s0
                \tlw s0, -8(s0)
                \tmv sp, t0
                \tret
                """, function(asm, "uart_put"));
    }

    @Test
    void goldenCallAndGlobalUpdate() {
        String asm = compile(SiliconC.Options.O1, GOLDEN_SRC).assembly();
        assertTrue(function(asm, "twice").contains("""
                \tla t4, counter
                \tlw t5, 0(t4)
                \taddi a7, t5, 1
                \tsw a7, 0(t4)
                \tmv a0, t3
                \tli a1, 0
                \tcall max
                \tmv t4, a0
                \tslli t3, t4, 1
                \tmv a0, t3
                """), asm);
    }

    @Test
    void goldenDataSections() {
        String asm = compile(SiliconC.Options.O1, GOLDEN_SRC).assembly();
        assertTrue(asm.endsWith("""
                \t.data
                \t.globl slots
                \t.balign 4
                slots:
                \t.word counter
                \t.zero 4
                \t.globl msg
                msg:
                \t.byte 111
                \t.byte 107
                \t.zero 1

                \t.bss
                \t.globl counter
                \t.balign 4
                counter:
                \t.zero 4
                """), asm);
    }

    @Test
    void readOnlyDataAndStringLiterals() {
        String asm = compile(SiliconC.Options.O0, "const int primes[] = {2, 3, 5}; char* greet() { return \"hi\"; }").assembly();
        int ro = asm.indexOf("\t.section .rodata");
        assertTrue(ro > 0, asm);
        assertTrue(asm.indexOf("primes:\n\t.word 2\n\t.word 3\n\t.word 5\n", ro) > ro, asm);
        assertTrue(asm.indexOf(".Lstr0:\n\t.byte 104\n\t.byte 105\n\t.zero 1\n", ro) > ro, asm);
        assertTrue(asm.contains("\tla ") && asm.contains(", .Lstr0\n"), asm);
        assertFalse(asm.contains(".globl .Lstr0"), asm);
    }

    @Test
    void sourceMapPointsAtSourceLines() {
        SiliconC.Result r = compile(SiliconC.Options.O0, """
                extern int putchar(int c);
                int main() {
                    int x = 1;
                    putchar('A');
                    return x;
                }
                """);
        String[] lines = r.assembly().split("\n");
        boolean sawCall = false;
        for (RvCodegen.SourceLine sl : r.sourceMap()) {
            String text = lines[sl.asmLine() - 1];
            assertFalse(text.endsWith(":") || text.strip().startsWith("#"), "mapped a non-instruction: " + text);
            if (text.equals("\tcall putchar")) {
                assertEquals(4, sl.pos().line());
                sawCall = true;
            }
        }
        assertTrue(sawCall);
        assertTrue(r.assembly().contains("\t# t0.sc:4\n"));
    }

    @Test
    void bareMetalEntryPoint() {
        String asm = compile(SiliconC.Options.O1.withBareMetal(0x80100000, 0x00100000), "int z; int main() { return 7; }").assembly();
        assertTrue(asm.contains("""
                \t.globl _start
                _start:
                \tli sp, -2146435072
                """), asm);
        assertTrue(asm.contains("\tcall main\n\tli t1, 0x5555\n\tbeqz a0, .L__exit\n\tslli t1, a0, 16\n"), asm);
        assertTrue(asm.contains(".L__exit:\n\tli t0, 1048576\n\tsw t1, 0(t0)\n"), asm);
        assertTrue(asm.contains(".L__bss_start:") && asm.contains(".L__bss_end:"), asm);
        assertFalse(compile(SiliconC.Options.O1, "int main() { return 7; }").assembly().contains("_start"));
        SiliconC.Result noMain = SiliconC.compile(Cc.sources("int f() { return 1; }"), SiliconC.Options.O0.withBareMetal(0x1000, 0x2000));
        assertFalse(noMain.ok());
        assertEquals("t0.sc:1:1: error: bare-metal mode needs a definition of 'main'", noMain.errors().getFirst().toString());
    }

    @Test
    void variadicFunctionsSpillArgumentRegisters() {
        String asm = compile(SiliconC.Options.O1, "int first(int n, ...) { uint* ap = va_start(); return (int)ap[0]; }").assembly();
        String f = function(asm, "first");
        assertTrue(f.startsWith("first:\n\taddi sp, sp, -32\n\tsw a0, 0(sp)\n"), f);
        assertTrue(f.contains("\tsw a7, 28(sp)\n") && f.contains("addi s0, sp, 40"), f);
        assertTrue(f.contains("addi t4, s0, -28") || f.contains(", s0, -28"), f);
    }

    @Test
    void stackArgumentsAndIndirectCalls() {
        String asm = compile(SiliconC.Options.O1, """
                int nine(int a, int b, int c, int d, int e, int f, int g, int h, int i) { return i; }
                int call(int (*fp)(int, int, int, int, int, int, int, int, int)) { return fp(1, 2, 3, 4, 5, 6, 7, 8, 9); }
                """).assembly();
        assertTrue(function(asm, "nine").contains("\tlw t3, 0(s0)\n") || function(asm, "nine").contains(", 0(s0)\n"), asm);
        String call = function(asm, "call");
        assertTrue(call.contains("\tli t0, 9\n\tsw t0, 0(sp)\n"), call);
        assertTrue(call.contains("\tjalr ra, 0("), call);
    }

    @Test
    void inlineAsmIsEmittedVerbatim() {
        String asm = compile(SiliconC.Options.O1, """
                asm(".globl get_mcause\\nget_mcause:\\n  csrr a0, mcause\\n  ret");
                extern uint get_mcause();
                void idle() { asm("wfi"); asm("csrw mtvec, t0\\n  fence"); }
                """).assembly();
        assertTrue(asm.contains("get_mcause:\n  csrr a0, mcause\n  ret"), asm);
        String idle = function(asm, "idle");
        assertTrue(idle.contains("\twfi\n\tcsrw mtvec, t0\n\tfence\n"), idle);
    }

    @Test
    void largeFunctionsUseLongBranches() {
        StringBuilder sb = new StringBuilder("int big(int x) {\n");
        for (int k = 0; k < 300; k++) sb.append("  if (x == ").append(k).append(") x = x * 3 + ").append(k).append(";\n");
        sb.append("  return x;\n}\nint small(int x) { if (x) return 1; return 2; }\n");
        String asm = compile(SiliconC.Options.O1, sb.toString()).assembly();
        assertTrue(function(asm, "big").contains(".Lbig_s0:"), "expected long-branch form");
        assertFalse(function(asm, "small").contains("_s0:"));
    }

    @Test
    void largeFramesUseScratchForOffsets() {
        String asm = compile(SiliconC.Options.O0, "int f() { char big[5000]; big[4999] = 1; int x; int* p = &x; *p = 2; return big[4999] + x; }").assembly();
        String f = function(asm, "f");
        assertTrue(f.contains("li t6, "), f);
        assertTrue(f.contains("sub sp, sp") || f.contains("add sp, sp, t6"), f);
    }

    @Test
    void everyExampleCompilesToAssembly() {
        for (String e : ExamplesTest.EXAMPLES.keySet()) {
            for (SiliconC.Options o : List.of(SiliconC.Options.O0, SiliconC.Options.O1)) {
                SiliconC.Result r = compile(o, "examples/" + e + ".sc", "lib/string.sc", "lib/fmt.sc");
                for (var f : r.ir().functions) assertTrue(r.assembly().contains("\n" + f.name + ":\n"), e + ": " + f.name);
                assertFalse(r.sourceMap().isEmpty());
            }
        }
    }
}
