package io.github.alenewport.silicon.os;

import static org.junit.jupiter.api.Assertions.*;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The guest benchmarks: each one checks its own result and reports the cycles it took. */
class BenchTest {
    static final String[] NAMES = {"arith", "sort", "matmul", "recurse", "compress", "image", "graph", "parallel"};

    @Test
    void everyBenchmarkPassesItsSelfCheck() {
        Guest g = Guest.booted();
        String out = g.command("bench", 40_000_000);
        for (String n : NAMES) {
            Matcher m = Pattern.compile("bench " + n + ": +ok +(\\d+) cycles").matcher(out);
            assertTrue(m.find(), () -> n + " did not pass:\n" + out);
            long cycles = Long.parseLong(m.group(1));
            assertTrue(cycles > 10_000 && cycles < 20_000_000, n + ": " + cycles + " cycles");
        }
        assertFalse(out.contains("FAILED"), out);
        assertTrue(out.contains("bench: 8 passed, 0 failed, "), out);
        assertTrue(out.contains("bench parallel: ok") && out.contains("(4 processes, 9592 primes)"), out);
    }

    @Test
    void aBenchmarkRunsOnItsOwnFromTheShell() {
        Guest g = Guest.booted();
        assertTrue(g.command("bench_recurse", 10_000_000).startsWith("bench recurse:  ok "));
    }
}
