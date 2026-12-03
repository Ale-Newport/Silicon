package io.github.alenewport.silicon.dev;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.MemoryAccessException;
import org.junit.jupiter.api.Test;

class InputDevicesTest {
    static final long KBD = 0x1000_1000L, MOUSE = 0x1000_2000L;
    final Plic plic = new Plic("plic");
    final Keyboard kbd = new Keyboard("kbd", plic.line(2));
    final Mouse mouse = new Mouse("mouse", 320, 240, plic.line(3));
    final Bus bus = new Bus().map(0x0C00_0000L, plic).map(KBD, kbd).map(MOUSE, mouse);

    @Test
    void keyboardQueuesPressAndReleaseEventsInOrder() {
        assertEquals(0, bus.load(KBD + Keyboard.STATUS, 4));
        assertEquals(0, bus.load(KBD + Keyboard.DATA, 4), "empty FIFO reads 0 (VALID clear)");
        kbd.press('a');
        kbd.release('a');
        kbd.press(Keyboard.UP);
        assertEquals(Keyboard.STATUS_READY, bus.load(KBD + Keyboard.STATUS, 4));
        assertEquals(3, bus.load(KBD + Keyboard.COUNT, 4));
        assertEquals(0x8000_0061L, bus.load(KBD + Keyboard.DATA, 4));
        assertEquals(0x8000_0161L, bus.load(KBD + Keyboard.DATA, 4));
        assertEquals(0x8000_0080L, bus.load(KBD + Keyboard.DATA, 4));
        assertEquals(0, bus.load(KBD + Keyboard.STATUS, 4));
        assertThrows(IllegalArgumentException.class, () -> kbd.press(0));
        assertThrows(IllegalArgumentException.class, () -> kbd.press(256));
        assertThrows(MemoryAccessException.class, () -> bus.load(KBD + Keyboard.DATA, 1));
    }

    @Test
    void keyboardInterruptFollowsFifoAndEnable() {
        bus.store(0x0C00_0000L + 8, 4, 1);
        bus.store(0x0C00_0000L + Plic.ENABLE_BASE, 4, 1 << 2);
        kbd.press('x');
        assertFalse(plic.interruptPending(0), "interrupts disabled in the device");
        bus.store(KBD + Keyboard.CTRL, 4, 1);
        assertTrue(plic.interruptPending(0));
        bus.load(KBD + Keyboard.DATA, 4);
        assertFalse(plic.interruptPending(0), "draining the FIFO lowers the line");
    }

    @Test
    void keyboardOverflowIsStickyUntilCleared() {
        for (int i = 0; i < EventFifo.CAPACITY + 5; i++) kbd.press('k');
        assertEquals(EventFifo.CAPACITY, bus.load(KBD + Keyboard.COUNT, 4));
        assertEquals(Keyboard.STATUS_READY | Keyboard.STATUS_OVERFLOW, bus.load(KBD + Keyboard.STATUS, 4));
        bus.store(KBD + Keyboard.STATUS, 4, Keyboard.STATUS_OVERFLOW);
        assertEquals(Keyboard.STATUS_READY, bus.load(KBD + Keyboard.STATUS, 4));
        bus.reset();
        assertEquals(0, bus.load(KBD + Keyboard.COUNT, 4));
    }

    @Test
    void mouseReportsClampedPositionAndButtonSnapshots() {
        mouse.move(10, 20);
        mouse.move(10, 20); // no change, no event
        mouse.press(Mouse.LEFT);
        mouse.move(-5, 999);
        mouse.release(Mouse.LEFT);
        assertEquals(0, bus.load(MOUSE + Mouse.X, 4));
        assertEquals(239, bus.load(MOUSE + Mouse.Y, 4));
        assertEquals(0, bus.load(MOUSE + Mouse.BUTTONS, 4));
        assertEquals(4, bus.load(MOUSE + Mouse.COUNT, 4));
        assertEquals(0x8000_0000L | 20 << 12 | 10, bus.load(MOUSE + Mouse.EVENT, 4));
        assertEquals(0x8000_0000L | 1 << 24 | 20 << 12 | 10, bus.load(MOUSE + Mouse.EVENT, 4));
        assertEquals(0x8000_0000L | 1 << 24 | 239 << 12, bus.load(MOUSE + Mouse.EVENT, 4));
        assertEquals(0x8000_0000L | 239 << 12, bus.load(MOUSE + Mouse.EVENT, 4));
        assertEquals(0, bus.load(MOUSE + Mouse.EVENT, 4));
        assertThrows(IllegalArgumentException.class, () -> mouse.press(3));
    }

    @Test
    void mouseInterrupt() {
        bus.store(0x0C00_0000L + 12, 4, 1);
        bus.store(0x0C00_0000L + Plic.ENABLE_BASE + Plic.ENABLE_STRIDE, 4, 1 << 3);
        bus.store(MOUSE + Mouse.CTRL, 4, 1);
        mouse.press(Mouse.RIGHT);
        assertTrue(plic.interruptPending(1));
        assertEquals(3, plic.claim(1));
        bus.load(MOUSE + Mouse.EVENT, 4);
        plic.complete(3);
        assertFalse(plic.interruptPending(1));
    }
}
