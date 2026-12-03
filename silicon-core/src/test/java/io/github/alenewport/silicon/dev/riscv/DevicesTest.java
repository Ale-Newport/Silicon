package io.github.alenewport.silicon.dev.riscv;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.dev.IrqLine;
import io.github.alenewport.silicon.mem.MemoryAccessException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DevicesTest {
    // ---- CLINT ----

    private final List<Boolean> soft = new ArrayList<>(), timer = new ArrayList<>();
    private final Clint clint = new Clint(soft::add, timer::add);

    private boolean timerLevel() { return timer.getLast(); }

    @Test
    void clintTimerFiresWhenMtimeReachesMtimecmp() {
        assertFalse(timerLevel());
        assertEquals(-1, clint.read(Clint.MTIMECMP, 8));
        assertEquals(-1, clint.cyclesUntilTimer());
        clint.write(Clint.MTIMECMP, 8, 100);
        assertEquals(100, clint.cyclesUntilTimer());
        clint.tick(99);
        assertFalse(timerLevel());
        assertEquals(99, clint.read(Clint.MTIME, 8));
        clint.tick(1);
        assertTrue(timerLevel());
        assertEquals(0, clint.cyclesUntilTimer());
        clint.write(Clint.MTIMECMP + 4, 4, 1); // high word: mtimecmp = 2^32 + 100
        assertFalse(timerLevel());
        assertEquals(0x1_0000_0064L, clint.mtimecmp());
        assertEquals(0x64, clint.read(Clint.MTIMECMP, 4));
        assertEquals(1, clint.read(Clint.MTIMECMP + 4, 4));
        clint.write(Clint.MTIME, 8, 0x1_0000_0064L); // writing mtime also re-evaluates
        assertTrue(timerLevel());
    }

    @Test
    void clintSoftwareInterrupt() {
        clint.write(Clint.MSIP, 4, 1);
        assertTrue(soft.getLast());
        assertEquals(1, clint.read(Clint.MSIP, 4));
        clint.write(Clint.MSIP, 4, 2); // only bit 0 is implemented
        assertFalse(soft.getLast());
    }

    @Test
    void clintRejectsBadAccesses() {
        assertThrows(MemoryAccessException.class, () -> clint.read(Clint.MSIP, 1));
        assertThrows(MemoryAccessException.class, () -> clint.read(Clint.MTIME + 2, 4));
        assertThrows(MemoryAccessException.class, () -> clint.read(0x8, 4));
        assertThrows(MemoryAccessException.class, () -> clint.write(Clint.MSIP, 8, 1));
    }

    @Test
    void clintReset() {
        clint.write(Clint.MTIMECMP, 8, 0);
        assertTrue(timerLevel());
        clint.reset();
        assertFalse(timerLevel());
        assertEquals(0, clint.mtime());
    }

    @Test
    void clintHasPerHartMsipAndMtimecmp() {
        List<Boolean> s1 = new ArrayList<>(), t0 = new ArrayList<>(), t1 = new ArrayList<>();
        Clint c = new Clint(new IrqLine[] {l -> { }, s1::add}, new IrqLine[] {t0::add, t1::add});
        assertEquals(2, c.harts());
        c.write(Clint.MSIP + 4, 4, 1);
        assertTrue(s1.getLast());
        assertEquals(0, c.read(Clint.MSIP, 4));
        assertEquals(1, c.read(Clint.MSIP + 4, 4));
        c.write(Clint.MTIMECMP + 8, 8, 50);
        assertEquals(-1, c.cyclesUntilTimer(0));
        assertEquals(50, c.cyclesUntilTimer(1));
        c.tick(50);
        assertTrue(t1.getLast());
        assertFalse(t0.getLast());
        assertThrows(MemoryAccessException.class, () -> c.read(Clint.MSIP + 8, 4));
        assertThrows(MemoryAccessException.class, () -> c.read(Clint.MTIMECMP + 16, 8));
    }

    // ---- UART ----

    @Test
    void uartTransmitsToBufferAndListener() {
        Uart uart = new Uart();
        List<Integer> seen = new ArrayList<>();
        uart.setTransmitListener(seen::add);
        for (char c : "hi".toCharArray()) uart.write(0, 1, c);
        assertEquals("hi", new String(uart.takeOutput()));
        assertEquals(List.of((int) 'h', (int) 'i'), seen);
        assertEquals(0, uart.takeOutput().length);
        assertEquals(0x60, uart.read(5, 1)); // THRE | TEMT, no data
    }

    @Test
    void uartReceiveFifo() {
        Uart uart = new Uart();
        for (int i = 0; i < Uart.RX_FIFO_SIZE; i++) assertTrue(uart.receive('a' + i));
        assertFalse(uart.receive('!'));
        assertEquals(0, uart.rxFree());
        assertEquals(1, uart.read(5, 1) & 1);
        assertEquals('a', uart.read(0, 1));
        assertEquals('b', uart.read(0, 1));
        uart.write(2, 1, 0x03); // enable + clear rx FIFO
        assertEquals(0, uart.read(5, 1) & 1);
        assertEquals(0, uart.read(0, 1)); // empty RBR reads 0
        assertEquals(0xC1, uart.read(2, 1)); // FIFOs enabled, no interrupt
    }

    @Test
    void uartLoopback() {
        Uart uart = new Uart();
        uart.write(4, 1, 0x10); // MCR loopback
        for (char c : "ok".toCharArray()) uart.write(0, 1, c);
        assertEquals(0, uart.takeOutput().length);
        assertEquals('o', uart.read(0, 1));
        assertEquals('k', uart.read(0, 1));
        for (int i = 0; i <= Uart.RX_FIFO_SIZE; i++) uart.write(0, 1, 'x');
        assertEquals(0x02, uart.read(5, 1) & 0x02); // overrun
        assertEquals(0, uart.read(5, 1) & 0x02); // cleared by reading LSR
    }

    @Test
    void uartRegistersAndInterruptLevel() {
        Uart uart = new Uart();
        uart.write(3, 1, 0x83); // DLAB
        uart.write(0, 1, 0x12);
        uart.write(1, 1, 0x34);
        assertEquals(0x12, uart.read(0, 1));
        assertEquals(0x34, uart.read(1, 1));
        uart.write(3, 1, 0x03);
        assertEquals(0, uart.read(1, 1));
        uart.write(7, 1, 0x5A);
        assertEquals(0x5A, uart.read(7, 1));
        assertFalse(uart.interruptPending());
        uart.write(1, 1, 1); // rx-data interrupt
        assertFalse(uart.interruptPending());
        uart.receive('z');
        assertTrue(uart.interruptPending());
        assertEquals(0x04, uart.read(2, 1));
        assertThrows(MemoryAccessException.class, () -> uart.read(0, 4));
    }

    @Test
    void uartOutputIsBounded() {
        Uart uart = new Uart(3);
        for (int i = 0; i < 5; i++) uart.write(0, 1, 'a');
        assertEquals(3, uart.takeOutput().length);
        assertEquals(2, uart.droppedOutput());
    }

    @Test
    void uartKeepsTheNewestOutputWhenFull() {
        Uart uart = new Uart();
        for (int i = 0; i <= Uart.DEFAULT_OUTPUT_LIMIT; i++) uart.write(0, 1, 'x');
        for (char c : "$ ".toCharArray()) uart.write(0, 1, c);
        String out = new String(uart.output(), StandardCharsets.ISO_8859_1);
        assertTrue(out.endsWith("x$ "), out.substring(Math.max(0, out.length() - 8)));
        assertTrue(out.length() <= Uart.DEFAULT_OUTPUT_LIMIT);
        assertEquals(Uart.DEFAULT_OUTPUT_LIMIT + 3L, out.length() + uart.droppedOutput());
    }

    // ---- syscon ----

    @Test
    void sysconPowersOffWithExitCode() {
        int[] calls = {0};
        Syscon s = new Syscon(() -> calls[0]++);
        s.write(0, 4, 0x1234); // ignored
        assertFalse(s.isPoweredOff());
        s.write(0, 4, Syscon.FAIL | 7 << 16);
        assertTrue(s.isPoweredOff());
        assertEquals(7, s.exitCode());
        assertEquals(1, calls[0]);
        s.reset();
        s.write(0, 4, Syscon.PASS);
        assertEquals(0, s.exitCode());
        assertThrows(MemoryAccessException.class, () -> s.write(4, 4, Syscon.PASS));
    }
}
