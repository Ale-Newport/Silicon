package io.github.alenewport.silicon.cpu.riscv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs the official riscv-tests (rv32/rv64 ui, um, ua; "p" environment) on the hart. Images are
 * built from the vendored sources by tools/riscv-tests/build.sh. A test passes by writing 1 to
 * {@code tohost}; any other non-zero value encodes the number of the failing check. The one
 * expected deviation, ma_data, is checked explicitly below.
 */
class RiscvTestsConformanceTest {
    private static final long MAX_STEPS = 2_000_000;

    record Case(String name, int xlen, long entry, long tohost, int memsize) {
        @Override public String toString() { return name; }
    }

    static Stream<Case> cases() throws IOException {
        return text("manifest.txt").lines().filter(l -> !l.isBlank() && !l.startsWith("#")).map(l -> {
            String[] f = l.trim().split("\\s+");
            return new Case(f[0], Integer.parseInt(f[1]), Long.decode(f[2]), Long.decode(f[3]), Integer.parseInt(f[5]));
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void passes(Case c) throws IOException {
        byte[] image = bytes(c.name + ".img");
        RiscvMachine m = new RiscvMachine(c.xlen, Math.max(c.memsize, 64 << 10));
        assertEquals(RiscvMachine.RAM_BASE, c.entry, "images are linked at the start of RAM");
        m.loadBinary(image);
        long result = 0;
        for (long n = 0; n < MAX_STEPS && result == 0; n += 1000) {
            m.run(1000);
            result = m.bus().load(c.tohost, 4);
        }
        assertTrue(result != 0, c.name + " did not finish within " + MAX_STEPS + " steps (pc=0x" + Long.toHexString(m.cpu().pc()) + ")");
        if (c.name.endsWith("-ma_data")) {
            // ma_data needs hardware misaligned loads/stores. This hart traps on them instead, which the
            // privileged spec permits; the p environment reports that unexpected trap as 1337.
            assertEquals(1337, result, c.name);
            long cause = m.cpu().readCsr(Csr.MCAUSE);
            assertTrue(cause == Cause.LOAD_MISALIGNED || cause == Cause.STORE_MISALIGNED, "trapped on a misaligned access, mcause=" + cause);
            return;
        }
        assertEquals(1, result, c.name + " failed check #" + (result >> 1));
    }

    private static byte[] bytes(String name) throws IOException {
        try (InputStream in = RiscvTestsConformanceTest.class.getResourceAsStream("/riscv-tests/" + name)) {
            assertNotNull(in, "missing test resource " + name);
            return in.readAllBytes();
        }
    }

    private static String text(String name) throws IOException { return new String(bytes(name), StandardCharsets.UTF_8); }
}
