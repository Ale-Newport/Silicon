package io.github.alenewport.silicon.toolchain;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.cc.ir.IrInterpreter;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine.StopReason;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * SiliconC programs through the whole toolchain (compiler, assembler, ELF object, linker, ELF
 * executable, loader) on the RISC-V machine, at -O0 and -O1. The machine must agree with the IR
 * interpreter and both optimization levels must agree with each other.
 */
class SiliconCProgramsTest {
    private static final String RECURSION = """
            // Towers of Hanoi and Ackermann: deep recursion, many calls, stack arguments.
            int moves;
            void hanoi(int n, char from, char to, char via) {
                if (n == 0) return;
                hanoi(n - 1, from, via, to);
                moves++;
                if (n == 3) { putchar(from); putchar('>'); putchar(to); putchar(' '); }
                hanoi(n - 1, via, to, from);
            }
            int ack(int m, int n) {
                if (m == 0) return n + 1;
                if (n == 0) return ack(m - 1, 1);
                return ack(m - 1, ack(m, n - 1));
            }
            int sum9(int a, int b, int c, int d, int e, int f, int g, int h, int i) { return a + b + c + d + e + f + g + h + i * 100; }
            int main() {
                hanoi(6, 'A', 'C', 'B');
                putchar('\\n');
                return moves * 1000 + ack(2, 3) * 10 + sum9(1, 1, 1, 1, 1, 1, 1, 1, 0) - 8 + sum9(0, 0, 0, 0, 0, 0, 0, 0, 1) / 100;
            }
            """;

    private static final String FORMAT = """
            // printf-style formatting of every conversion, widths and flags, through putchar.
            struct Point { int x; int y; };
            struct Point pts[3] = { {1, -2}, {30, 40}, {-500, 600} };
            const char* names[] = { "first", "second", "third" };
            int main() {
                int total = 0;
                for (int i = 0; i < 3; i++)
                    total += fmt_printf(putchar, "%-7s(%4d,%-5d)|%08x|%b|%o|%c%%\\n", names[i], pts[i].x, pts[i].y, (uint)pts[i].x, (uint)i + 4, 64u + (uint)i, 'a' + i);
                char buf[40];
                fmt_utoa(0xFFFFFFFFu, 16, buf);
                puts(buf);
                fmt_itoa(-2147483647 - 1, buf);
                puts(buf);
                return total;
            }
            """;

    private static final String SORT = """
            // Insertion sort of strings through a comparison function pointer, then a checksum.
            typedef int (*cmp_fn)(const char* a, const char* b);
            void sort(const char** v, int n, cmp_fn cmp) {
                for (int i = 1; i < n; i++) {
                    const char* k = v[i];
                    int j = i - 1;
                    while (j >= 0 && cmp(v[j], k) > 0) { v[j + 1] = v[j]; j--; }
                    v[j + 1] = k;
                }
            }
            int by_length(const char* a, const char* b) {
                int d = (int)strlen(a) - (int)strlen(b);
                return d != 0 ? d : strcmp(a, b);
            }
            int main() {
                const char* words[8] = { "pear", "fig", "banana", "apple", "kiwi", "date", "cherry", "plum" };
                sort(words, 8, strcmp);
                for (int i = 0; i < 8; i++) fmt_printf(putchar, "%s%c", words[i], i < 7 ? ' ' : '\\n');
                sort(words, 8, by_length);
                for (int i = 0; i < 8; i++) fmt_printf(putchar, "%s%c", words[i], i < 7 ? ' ' : '\\n');
                return (int)strlen(words[7]) * 100 + (int)strlen(words[0]);
            }
            """;

    private record Expected(int value, String out) { }

    /** Runs main in the IR interpreter, with putchar and puts as host functions. */
    private static Expected interpret(SiliconC.Options level, Source program) {
        SiliconC.Result r = SiliconC.compile(List.of(program, Source.resource("lib/string.sc"), Source.resource("lib/fmt.sc"),
                new Source("io.sc", "extern int putchar(int c);\nextern int puts(const char* s);")), level);
        assertTrue(r.ok(), () -> r.diagnostics().toString());
        IrInterpreter vm = new IrInterpreter(r.ir(), 1 << 20, 100_000_000);
        StringBuilder out = new StringBuilder();
        vm.defineNative("putchar", (v, a) -> { out.append((char) (a[0] & 0xFF)); return a[0] & 0xFF; });
        vm.defineNative("puts", (v, a) -> {
            int n = 0;
            for (int c; (c = v.load(a[0] + n, 1)) != 0; n++) out.append((char) c);
            out.append('\n');
            return n + 1;
        });
        return new Expected(vm.call("main"), out.toString());
    }

    private static void check(String name, Source program) {
        Pipeline.Run o0 = Pipeline.runC(SiliconC.Options.O0, program);
        Pipeline.Run o1 = Pipeline.runC(SiliconC.Options.O1, program);
        Expected expected = interpret(SiliconC.Options.O0, program);
        for (Pipeline.Run r : List.of(o0, o1)) {
            assertEquals(StopReason.HALTED, r.stop(), name);
            assertEquals(expected.value(), r.a0(), name + ": main's result");
            assertEquals(expected.value() & 0xFFFF, r.exitCode(), name + ": exit code");
            assertEquals(expected.out(), r.out(), name + ": output");
        }
        assertEquals(o0.out(), o1.out(), name + ": -O0 and -O1 output");
        assertTrue(o1.steps() <= o0.steps(), name + ": -O1 should not execute more instructions than -O0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"fib", "factorial", "sort", "bsearch", "matmul", "strings", "sieve", "rle", "bfs", "linkedlist"})
    void bundledExamplesMatchTheInterpreter(String example) {
        check(example, Source.resource("examples/" + example + ".sc"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"recursion", "format", "sort"})
    void programsMatchTheInterpreter(String name) {
        String text = switch (name) {
            case "recursion" -> RECURSION;
            case "format" -> FORMAT;
            default -> SORT;
        };
        check(name, new Source(name + ".sc", text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"O0", "O1"})
    void knownOutputs(String level) {
        SiliconC.Options o = level.equals("O0") ? SiliconC.Options.O0 : SiliconC.Options.O1;
        Pipeline.Run fib = Pipeline.runC(o, Source.resource("examples/fib.sc"));
        assertEquals("0 1 1 2 3 5 8 13 21 34 55\n", fib.out());
        assertEquals(46368, fib.a0());
        Pipeline.Run sort = Pipeline.runC(o, new Source("sort.sc", SORT));
        assertEquals("apple banana cherry date fig kiwi pear plum\nfig date kiwi pear plum apple banana cherry\n", sort.out());
        assertEquals(603, sort.a0());
    }

    @ParameterizedTest
    @ValueSource(strings = {"O0", "O1"})
    void readsUartInputUntilEndOfInput(String level) {
        SiliconC.Options o = level.equals("O0") ? SiliconC.Options.O0 : SiliconC.Options.O1;
        String upper = """
                // Upper-cases its input and counts lines.
                int main() {
                    int lines = 0;
                    for (int c = getchar(); c != -1; c = getchar()) {
                        if (c >= 'a' && c <= 'z') c = c - 'a' + 'A';
                        if (c == '\\n') lines++;
                        putchar(c);
                    }
                    return lines;
                }
                """;
        String input = "hello, uart\nthe rx fifo holds only sixteen bytes, so this line needs refilling\n";
        Pipeline.Run r = Pipeline.run(Pipeline.build(Pipeline.compile(o, new Source("upper.sc", upper))), input);
        assertEquals(StopReason.HALTED, r.stop());
        assertEquals(input.toUpperCase(java.util.Locale.ROOT), r.out());
        assertEquals(2, r.exitCode());
    }
}
