package io.github.alenewport.silicon.debug;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.dev.Keyboard;
import io.github.alenewport.silicon.dev.Mouse;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SnapshotTest {
    /** Runs {@code steps} single steps, pressing a key and moving the mouse at fixed points. */
    private static void drive(RiscvComputer c, int steps) {
        for (int i = 0; i < steps; i++) {
            if (i % 7_000 == 3_000) c.keyboard().press('a' + i % 26);
            if (i % 9_000 == 4_000) c.mouse().move(i % 300, i % 200);
            c.run(1);
        }
    }

    @Test
    void computerSnapshotRestoresEveryDevice() {
        RiscvComputer c = Workload.computer();
        drive(c, 20_000);
        RiscvComputer.Snapshot s = c.snapshot();
        long h0 = StateHash.of(c);
        drive(c, 40_000);
        long h1 = StateHash.of(c);
        byte[] out = c.machine().uart().output();
        assertNotEquals(h0, h1);
        assertTrue(new String(out).contains("."), "program printed");
        assertTrue(c.gpu().stats().commands() > 10, "GPU executed queued commands");
        assertTrue(Arrays.stream(c.framebuffer().pixels()).anyMatch(p -> p != 0), "pixels written");
        assertNotEquals(Workload.computer().disk().disk().bytes()[0], c.disk().disk().bytes()[0], "disk written by DMA");

        for (int round = 0; round < 2; round++) { // a state can be restored any number of times
            c.restore(s);
            assertEquals(h0, StateHash.of(c));
            drive(c, 40_000);
            assertEquals(h1, StateHash.of(c));
            assertArrayEquals(out, c.machine().uart().output());
        }
    }

    @Test
    void restoreMidDiskTransferAndWithPendingInput() {
        RiscvComputer c = Workload.computer();
        c.run(30); // the boot-time disk read is in flight
        c.keyboard().press(Keyboard.ENTER);
        c.mouse().press(Mouse.LEFT);
        RiscvComputer.Snapshot s = c.snapshot();
        long h = StateHash.of(c);
        drive(c, 5_000);
        long after = StateHash.of(c);
        c.restore(s);
        assertEquals(h, StateHash.of(c));
        drive(c, 5_000);
        assertEquals(after, StateHash.of(c));
    }

    @Test
    void incrementalSnapshotsShareUnchangedPages() {
        RiscvComputer c = Workload.computer();
        drive(c, 2_000);
        RiscvComputer.Snapshot full = c.snapshot();
        long h1 = StateHash.of(c);
        c.run(500);
        RiscvComputer.Snapshot inc = c.snapshot(full);
        long h2 = StateHash.of(c);
        long fullBytes = full.bytes(), incBytes = inc.bytesExcluding(full, null);
        assertTrue(fullBytes > (1 << 20) + 4 * 320 * 240 * 2, "full copy holds RAM and pixels: " + fullBytes);
        assertTrue(incBytes < fullBytes / 10, "incremental " + incBytes + " vs full " + fullBytes);
        assertEquals(inc.bytes(), fullBytes, fullBytes / 50, "an incremental snapshot is still complete");
        c.restore(full);
        assertEquals(h1, StateHash.of(c));
        c.restore(inc);
        assertEquals(h2, StateHash.of(c));
    }

    @Test
    void machineSnapshotCoversTimerAndUart() {
        RiscvMachine m = Workload.machine();
        m.run(300);
        m.uart().receive('x');
        RiscvMachine.Snapshot s = m.snapshot();
        long h = StateHash.of(m);
        assertEquals(RiscvMachine.StopReason.HALTED, m.run(1_000_000));
        long end = StateHash.of(m);
        String out = new String(m.uart().output());
        assertTrue(out.contains("x"), out);
        m.restore(s);
        assertEquals(h, StateHash.of(m));
        assertFalse(m.cpu().isHalted());
        assertEquals(RiscvMachine.StopReason.HALTED, m.run(1_000_000));
        assertEquals(end, StateHash.of(m));
        assertEquals(out, new String(m.uart().output()));
        assertEquals(0, m.exitCode());
    }

    @Test
    void foreignStatesAreRejected() {
        RiscvMachine m = Workload.machine();
        RiscvMachine.Snapshot s = m.snapshot();
        assertThrows(IllegalArgumentException.class, () -> m.cpu().restoreState(s.ram()));
        assertThrows(IllegalArgumentException.class, () -> new RiscvMachine(32, 1 << 16).restore(s));
        assertThrows(IllegalArgumentException.class, () -> new RiscvMachine(64, 1 << 20).restore(s));
    }
}
