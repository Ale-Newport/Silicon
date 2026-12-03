package io.github.alenewport.silicon.cc;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Bundled examples and runtime library, run in the IR interpreter at -O0 and -O1. */
class ExamplesTest {
    /** Example name to expected result of main. */
    static final Map<String, Integer> EXAMPLES = new LinkedHashMap<>();

    static {
        EXAMPLES.put("fib", 46368);
        EXAMPLES.put("factorial", 479001600);
        EXAMPLES.put("sort", 1);
        EXAMPLES.put("bsearch", 50);
        EXAMPLES.put("matmul", 996);
        EXAMPLES.put("strings", 1);
        EXAMPLES.put("sieve", 303);
        EXAMPLES.put("rle", 16);
        EXAMPLES.put("bfs", 18);
        EXAMPLES.put("linkedlist", 9050);
    }

    private static final Map<String, String> OUTPUT = Map.of(
            "fib", "0 1 1 2 3 5 8 13 21 34 55\n",
            "strings", "x=-42 hex=0000beef k|ab  |   7|%\n");

    @Test
    void examplesProduceExpectedResultsAtBothLevels() {
        for (var e : EXAMPLES.entrySet()) {
            String[] srcs = {"examples/" + e.getKey() + ".sc", "lib/string.sc", "lib/fmt.sc"};
            Cc.Outcome o0 = Cc.run(Cc.ir(SiliconC.Options.O0, srcs), "main");
            Cc.Outcome o1 = Cc.run(Cc.ir(SiliconC.Options.O1, srcs), "main");
            assertEquals(e.getValue(), o0.value(), e.getKey() + " at -O0");
            assertEquals(e.getValue(), o1.value(), e.getKey() + " at -O1");
            assertEquals(OUTPUT.getOrDefault(e.getKey(), ""), o0.out(), e.getKey());
            assertEquals(o0.out(), o1.out(), e.getKey());
            assertTrue(o1.steps() <= o0.steps(), e.getKey() + ": -O1 executed more IR steps than -O0");
        }
    }

    @Test
    void examplesCompileWithoutWarnings() {
        for (String e : EXAMPLES.keySet()) {
            var d = SiliconC.check(Cc.sources("examples/" + e + ".sc", "lib/string.sc", "lib/fmt.sc"));
            assertTrue(d.isEmpty(), e + ": " + d);
        }
        assertTrue(SiliconC.check(Cc.sources("lib/csr.sc")).isEmpty());
    }

    private static String printf(String fmtAndArgs) {
        String src = "extern int putchar(int c);\nint main() { return fmt_printf(putchar, " + fmtAndArgs + "); }";
        Cc.Outcome o = Cc.run(Cc.ir(SiliconC.Options.O1, src, "lib/string.sc", "lib/fmt.sc"), "main");
        assertEquals(o.out().length(), o.value(), "returned count");
        return o.out();
    }

    @Test
    void printfLite() {
        assertEquals("-2147483648 4294967295 7fffffff", printf("\"%d %u %x\", (int)0x80000000, 0xFFFFFFFFu, 0x7FFFFFFF"));
        assertEquals("[  -42][-0042][-42  ][0][ABC]", printf("\"[%5d][%05d][%-5d][%d][%X]\", -42, -42, -42, 0, 0xabc"));
        assertEquals("101 17 c (null) 100% %q", printf("\"%b %o %c %s 100%% %q\", 5, 15, 'c', null"));
        assertEquals("abc", printf("\"abc%\""));
    }

    @Test
    void vprintfForwardsVariadicArguments() {
        String src = """
                extern int putchar(int c);
                int log(const char* tag, const char* fmt, ...) {
                    int n = fmt_printf(putchar, "[%s] ", tag);
                    return n + fmt_vprintf(putchar, fmt, va_start());
                }
                int main() { return log("os", "%d+%x=%s", 2, 0xa, "twelve"); }
                """;
        Cc.Outcome o = Cc.run(Cc.ir(SiliconC.Options.O1, src, "lib/string.sc", "lib/fmt.sc"), "main");
        assertEquals("[os] 2+a=twelve", o.out());
        assertEquals(o.out().length(), o.value());
    }

    @Test
    void stringLibraryEdgeCases() {
        assertEquals(1, Cc.main("""
                int main() {
                    char a[16];
                    memset(a, 0, 16);
                    memset(a + 1, 'z', 13);
                    strncpy(a, "hey", 2);
                    char b[8] = "abcdefg";
                    memmove(b + 1, b, 6);
                    return a[0] == 'h' && a[1] == 'e' && a[2] == 'z' && a[13] == 'z' && a[14] == 0
                        && strcmp(b, "aabcdef") == 0 && strlen("") == 0 && memcmp("ab", "ac", 1) == 0
                        && memcmp("ab", "ac", 2) < 0 && strchr("abc", 0) != null;
                }
                """, "lib/string.sc"));
    }
}
