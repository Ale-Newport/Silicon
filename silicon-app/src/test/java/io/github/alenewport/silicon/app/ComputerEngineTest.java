package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.alenewport.silicon.os.SiliconOs;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The SiliconOS worker: booting, serial input, frames rendered from state, and time travel. */
class ComputerEngineTest {
    private final ComputerEngine engine = new ComputerEngine();

    @AfterEach
    void close() { engine.close(); }

    private ComputerEngine.Frame waitFor(String what, Predicate<ComputerEngine.Frame> cond) throws InterruptedException {
        long end = System.nanoTime() + 60_000_000_000L;
        while (System.nanoTime() < end) {
            ComputerEngine.Frame f = engine.frame();
            if (f.error() != null) fail(f.error());
            if (cond.test(f)) return f;
            Thread.sleep(20);
        }
        fail("timed out waiting for " + what + "; terminal:\n" + engine.frame().terminal());
        return null;
    }

    private ComputerEngine.Frame bootAndList() throws InterruptedException {
        engine.setSpeed(20_000_000);
        engine.powerOn();
        waitFor("the shell prompt", f -> f.terminal().endsWith("$ "));
        engine.serial("ls\n");
        return waitFor("the ls output", f -> f.terminal().contains("readme.txt") && f.terminal().endsWith("$ "));
    }

    private ComputerEngine.Frame pause() {
        engine.setRunning(false);
        engine.sync();
        return engine.frame();
    }

    @Test
    void bootsToTheShellAndRunsCommands() throws Exception {
        ComputerEngine.Frame f = bootAndList();
        assertTrue(f.terminal().contains("SiliconOS shell"));
        assertTrue(f.terminal().contains("$ ls\n"));
        assertTrue(f.powered());
        assertEquals(320, f.width());
        assertEquals(320 * 240, f.pixels().length);
        assertTrue(f.cycles() > 0 && f.instret() > 0);
    }

    @Test
    void reverseStepGoesBackAndReplayRestoresTheExactScreenAndTerminal() throws Exception {
        bootAndList();
        ComputerEngine.Frame now = pause();
        assertFalse(now.running());
        assertFalse(now.instruction().isEmpty());
        assertFalse(now.recent().isEmpty());

        engine.reverseStep();
        engine.sync();
        ComputerEngine.Frame back = engine.frame();
        assertEquals(now.instret() - 1, back.instret());
        assertTrue(back.cycles() < now.cycles());

        engine.goTo(now.historyStart());
        engine.sync();
        ComputerEngine.Frame start = engine.frame();
        assertEquals(0, start.instret());
        assertEquals("", start.terminal(), "nothing printed before the first instruction");

        engine.goTo(now.historyEnd());
        engine.sync();
        ComputerEngine.Frame again = engine.frame();
        assertEquals(now.instret(), again.instret());
        assertEquals(now.cycles(), again.cycles());
        assertEquals(now.terminal(), again.terminal());
        assertArrayEquals(now.pixels(), again.pixels());

        engine.step();
        engine.sync();
        assertEquals(now.instret() + 1, engine.frame().instret());
    }

    @Test
    void reverseContinueStopsAtTheLastBreakpointHit() throws Exception {
        bootAndList();
        ComputerEngine.Frame now = pause();
        String line = now.recent().get(now.recent().size() - 4);
        long pc = Long.parseLong(line.trim().split("\\s+")[1], 16);
        engine.setBreakpoints(Set.of(pc));
        engine.reverseContinue();
        engine.sync();
        ComputerEngine.Frame hit = engine.frame();
        assertEquals(pc, hit.pc());
        assertTrue(hit.instret() < now.instret());
        assertTrue(hit.message().startsWith("Breakpoint"), hit.message());
    }

    @Test
    void inputWhilePausedIsNotDelivered() throws Exception {
        bootAndList();
        ComputerEngine.Frame now = pause();
        engine.serial("hello\n");
        engine.key(true, 'x');
        engine.sync();
        engine.step();
        engine.sync();
        assertEquals(now.terminal(), engine.frame().terminal());
    }

    @Test
    void savedDiskImagesBootAgainAndBadImagesAreRejected() throws Exception {
        bootAndList();
        Path dir = Files.createTempDirectory("silicon-disk");
        Path img = dir.resolve("disk.img"), bad = dir.resolve("bad.img");
        engine.saveDisk(img);
        engine.sync();
        assertNull(ComputerEngine.checkDisk(Files.readAllBytes(img)));
        assertTrue(engine.frame().message().contains("disk.img"));

        Files.write(bad, new byte[4096]);
        engine.bootFile(bad);
        engine.sync();
        assertTrue(engine.frame().error().contains("not an SFS image"), engine.frame().error());

        engine.bootFile(img);
        engine.sync();
        assertNull(engine.frame().error());
        assertEquals("disk.img", engine.frame().disk());
        waitFor("the prompt after booting the saved image", f -> f.terminal().endsWith("$ ") && f.instret() > 0);
        Files.delete(img);
        Files.delete(bad);
        Files.delete(dir);
    }

    @Test
    void bootRejectsFilesThatAreNotRegular() throws Exception {
        Path dir = Files.createTempDirectory("silicon-disk");
        engine.bootFile(dir);
        engine.sync();
        assertTrue(engine.frame().error().contains("not a regular file"), engine.frame().error());
        Files.delete(dir);
        Path zero = Path.of("/dev/zero"); // reports size 0 but never ends
        assumeTrue(Files.exists(zero));
        engine.bootFile(zero);
        engine.sync();
        assertTrue(engine.frame().error().contains("not a regular file"), engine.frame().error());
    }

    @Test
    void savingReplacesTheFileAndLeavesNoTemporaryFiles() throws Exception {
        bootAndList();
        Path dir = Files.createTempDirectory("silicon-disk");
        Path img = dir.resolve("disk.img");
        Files.write(img, new byte[] {1, 2, 3});
        engine.saveDisk(img);
        engine.sync();
        assertNull(engine.frame().error());
        assertNull(ComputerEngine.checkDisk(Files.readAllBytes(img)));
        try (var files = Files.list(dir)) {
            assertEquals(List.of(img), files.toList());
        }
        Files.delete(img);
        Files.delete(dir);
    }

    @Test
    void checksDiskImages() {
        assertNull(ComputerEngine.checkDisk(SiliconOs.buildDisk()));
        assertEquals("image size must be a multiple of 512 bytes and at least 1 KiB", ComputerEngine.checkDisk(new byte[100]));
        assertNotNull(ComputerEngine.checkDisk(new byte[(int) ComputerEngine.MAX_DISK_BYTES + 512]));
    }

    @Test
    void rendersTerminalOutput() {
        assertEquals("$ ls\n", ComputerEngine.renderTerminal("$ lx\b \bs\n".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("$ ", ComputerEngine.renderTerminal("old text\n\u001b[2J\u001b[H$ ".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("ab\n", ComputerEngine.renderTerminal("a\u001b[1mb\r\n\b".getBytes(StandardCharsets.US_ASCII)));
        String big = "line\n".repeat(20_000);
        String shown = ComputerEngine.renderTerminal(big.getBytes(StandardCharsets.US_ASCII));
        assertTrue(shown.length() <= ComputerEngine.TERMINAL_CHARS);
        assertTrue(shown.startsWith("line\n"));
    }

    @Test
    void rendersOnlyTheTailOfLongOutput() {
        byte[] out = ("old\n" + "\u0001".repeat(ComputerEngine.TERMINAL_BYTES) + "\nnew").getBytes(StandardCharsets.US_ASCII);
        assertEquals("new", ComputerEngine.renderTerminal(out), "output older than the rendered tail is not read");
    }

    @Test
    void terminalUpdatesAreThrottledWhileRunning() throws Exception {
        engine.setSpeed(20_000_000);
        long start = System.nanoTime();
        engine.powerOn();
        String shown = engine.frame().terminal();
        int changes = 0;
        while (!shown.endsWith("$ ")) {
            assertTrue(System.nanoTime() - start < 60_000_000_000L, "timed out waiting for the shell prompt");
            String t = engine.frame().terminal();
            if (t != shown) changes++;
            shown = t;
            Thread.sleep(2);
        }
        long tenths = (System.nanoTime() - start) / 100_000_000;
        assertTrue(changes <= tenths + 2, changes + " terminal updates in " + tenths + " tenths of a second");
    }
}
