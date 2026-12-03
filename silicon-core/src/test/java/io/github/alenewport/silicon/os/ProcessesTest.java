package io.github.alenewport.silicon.os;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Scheduling, isolation and system call error paths of SiliconOS. */
class ProcessesTest {
    @Test
    void timerPreemptsProcessesThatNeverYield() {
        Guest g = Guest.booted();
        assertEquals("[2] started\n", g.command("spin a 6 &"));
        g.type("spin b 6\n");
        g.until("spin b 6\n", 1_000_000);
        String out = g.until("[2] done, status 0\n", 20_000_000);
        String letters = out.substring(0, out.indexOf("[2] done")).replaceAll("[^ab]", "");
        assertEquals(12, letters.length(), out);
        // Both ran to completion and their output interleaves instead of running one after the other.
        assertTrue(letters.indexOf('b') < letters.lastIndexOf('a') && letters.indexOf('a') < letters.lastIndexOf('b'), letters);
        assertTrue(letters.contains("abab") || letters.contains("baba"), letters);
        assertTrue(g.command("ps").endsWith("    1     0 running      20 shell\n"));
    }

    @Test
    void faultingProcessesAreKilledAndTheSystemKeepsRunning() {
        Guest g = Guest.booted();
        String[][] cases = {
            {"kernel", "load page fault", "addr=80100000", "141"},
            {"null", "store page fault", "addr=0\n", "143"},
            {"code", "store page fault", "addr=1", "143"},
            {"stack", "store page fault", "addr=bee", "143"},
            {"illegal", "illegal instruction", "addr=0\n", "130"},
            {"mmio", "store page fault", "addr=10000000", "143"},
        };
        int pid = 2;
        for (String[] c : cases) {
            String out = g.command("fault " + c[0]);
            assertTrue(out.startsWith("fault: trying '" + c[0] + "'\n[kernel] pid " + pid + " (fault) killed: " + c[1] + " at pc="), out);
            assertTrue(out.contains(c[2]), out);
            assertTrue(out.endsWith("[" + pid + "] exit status " + c[3] + "\n"), out);
            assertFalse(out.contains("survived"), out);
            pid++;
        }
        // Everything the killed processes held was returned, and the shell still works.
        assertEquals("Hello from SiliconOS user space! (pid " + pid + ")\n", g.command("hello"));
        assertEquals("  PID  PPID STATE     PAGES NAME\n    1     0 running      20 shell\n", g.command("ps"));
    }

    @Test
    void systemCallsRejectBadArguments() {
        Guest g = Guest.booted();
        String out = g.command("errtest", 10_000_000);
        assertFalse(out.contains("FAIL"), out);
        assertTrue(out.contains("ok   write from kernel memory           -14\n"), out);
        assertTrue(out.contains("ok   grow past the last sector          -28\n"), out);
        assertTrue(out.endsWith("errtest: 40 checks, 0 failures\n"), out);
        // errtest removed its temporary files and closed every descriptor when it exited.
        assertFalse(g.command("ls").contains(".tmp"));
        assertEquals("", g.command("echo x > after.txt"));
    }
}
