package io.github.alenewport.silicon.dev;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.Ram;
import java.nio.charset.StandardCharsets;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class StorageAndRtcTest {
    static final long RAM = 0x8000_0000L, BLK = 0x1000_3000L, ROM = 0x1000L;
    final boolean[] irq = new boolean[1];
    final Ram ram = new Ram("ram", 64 * 1024);
    final Ram rom = new Ram("rom", 4096, true);
    final Bus bus = new Bus().map(RAM, ram).map(ROM, rom);
    final DiskImage disk = DiskImage.blank(16);
    final BlockDevice blk = new BlockDevice("blk", bus, disk, false, l -> irq[0] = l);

    { bus.map(BLK, blk); }

    void reg(int off, long v) { bus.store(BLK + off, 4, v); }
    long reg(int off) { return bus.load(BLK + off, 4); }

    int command(int cmd, long sector, long count, long buffer) {
        reg(BlockDevice.SECTOR, sector);
        reg(BlockDevice.COUNT, count);
        reg(BlockDevice.BUFFER, buffer);
        reg(BlockDevice.COMMAND, cmd);
        return (int) reg(BlockDevice.STATUS);
    }

    @Test
    void readDmaCompletesAfterDocumentedLatency() {
        disk.writeSector(3, "hello disk".getBytes(StandardCharsets.US_ASCII));
        disk.writeSector(4, new byte[] {7});
        reg(BlockDevice.CTRL, 1);
        assertEquals(16, reg(BlockDevice.CAPACITY));
        assertEquals(BlockDevice.ST_BUSY, command(BlockDevice.CMD_READ, 3, 2, RAM + 0x100));
        bus.tick(BlockDevice.BASE_LATENCY + 2 * BlockDevice.SECTOR_LATENCY - 1);
        assertEquals(BlockDevice.ST_BUSY, reg(BlockDevice.STATUS));
        assertEquals(0, ram.data()[0x100], "memory unchanged until completion");
        assertFalse(irq[0]);
        bus.tick(1);
        assertEquals(BlockDevice.ST_DONE, reg(BlockDevice.STATUS));
        assertTrue(irq[0]);
        assertEquals("hello disk", new String(ram.data(), 0x100, 10, StandardCharsets.US_ASCII));
        assertEquals(7, ram.data()[0x100 + 512]);
        assertTrue(ram.takeDirtyPages().get(0), "DMA marks pages dirty");
        reg(BlockDevice.STATUS, 0);
        assertEquals(BlockDevice.ST_IDLE, reg(BlockDevice.STATUS));
        assertFalse(irq[0]);
    }

    @Test
    void writeDmaCopiesMemoryToDisk() {
        for (int i = 0; i < 1024; i++) ram.data()[0x2000 + i] = (byte) i;
        command(BlockDevice.CMD_WRITE, 14, 2, RAM + 0x2000);
        command(BlockDevice.CMD_READ, 0, 1, RAM); // ignored while busy
        bus.tick(10_000);
        assertEquals(BlockDevice.ST_DONE, reg(BlockDevice.STATUS));
        assertEquals((byte) 200, disk.readSector(14)[200]);
        assertEquals((byte) (512 + 3), disk.readSector(15)[3]);
        assertEquals(2, disk.usedSectors());
        assertEquals(0, ram.data()[0], "busy-time command was ignored");
    }

    @Test
    void rejectsBadGuestArguments() {
        assertEquals(BlockDevice.ST_ERR_RANGE, command(BlockDevice.CMD_READ, 15, 2, RAM));
        assertEquals(BlockDevice.ST_ERR_RANGE, command(BlockDevice.CMD_READ, 0xFFFF_FFFFL, 2, RAM));
        assertEquals(BlockDevice.ST_ERR_RANGE, command(BlockDevice.CMD_READ, 0, 0, RAM));
        assertEquals(BlockDevice.ST_ERR_RANGE, command(BlockDevice.CMD_READ, 1, 0xFFFF_FFFFL, RAM));
        assertEquals(BlockDevice.ST_ERR_COMMAND, command(9, 0, 1, RAM));
        String[] cases = {"past end of RAM", "unmapped", "ROM", "MMIO"};
        long[] bufs = {RAM + 64 * 1024 - 256, 0x4000_0000L, ROM, BLK};
        for (int i = 0; i < bufs.length; i++) {
            assertEquals(BlockDevice.ST_BUSY, command(BlockDevice.CMD_READ, 0, 1, bufs[i]));
            bus.tick(5000);
            assertEquals(BlockDevice.ST_ERR_DMA, reg(BlockDevice.STATUS), cases[i]);
        }
        BlockDevice ro = new BlockDevice("ro", bus, disk, true, IrqLine.NONE);
        ro.write(BlockDevice.COUNT, 4, 1);
        ro.write(BlockDevice.COMMAND, 4, BlockDevice.CMD_WRITE);
        assertEquals(BlockDevice.ST_ERR_READONLY, ro.read(BlockDevice.STATUS, 4));
        assertEquals(BlockDevice.FLAG_READONLY, ro.read(BlockDevice.FLAGS, 4));
    }

    @Test
    void diskImageUtilities() {
        DiskImage d = DiskImage.of(new byte[700]);
        assertEquals(2, d.sectors());
        assertEquals(1, DiskImage.of(new byte[0]).sectors());
        d.writeSector(1, "AB".getBytes(StandardCharsets.US_ASCII));
        assertEquals(1, d.usedSectors());
        assertTrue(d.hexdump(1).startsWith("00000200  41 42 00"));
        assertTrue(d.hexdump(1).contains("|AB..............|"));
        assertEquals("2 sectors x 512 bytes = 1024 bytes, 1 non-empty", d.summary());
        byte[] copy = d.bytes();
        copy[512] = 0;
        assertEquals('A', d.readSector(1)[0], "bytes() is a copy");
        assertThrows(IllegalArgumentException.class, () -> d.readSector(2));
        assertThrows(IllegalArgumentException.class, () -> d.writeSector(0, new byte[513]));
        assertThrows(IllegalArgumentException.class, () -> DiskImage.blank(0));
    }

    @Test
    void rtcCountsCyclesAndFiresPeriodically() {
        boolean[] line = new boolean[1];
        Rtc rtc = new Rtc("rtc", 1000, l -> line[0] = l);
        rtc.setEpochSeconds(1_700_000_000L);
        rtc.write(Rtc.PERIOD, 4, 300);
        rtc.write(Rtc.CTRL, 4, 1);
        rtc.tick(299);
        assertFalse(line[0]);
        rtc.tick(1);
        assertTrue(line[0]);
        rtc.write(Rtc.STATUS, 4, 1);
        assertFalse(line[0]);
        rtc.tick(250);
        rtc.tick(100); // fires at 600 even though the tick overshoots
        assertTrue(line[0]);
        rtc.write(Rtc.STATUS, 4, 1);
        rtc.tick(249);
        assertFalse(line[0]);
        rtc.tick(1);
        assertTrue(line[0], "next period counted from 600, not from 650");
        rtc.tick(5_000_000_000L);
        assertEquals(5_000_000_900L & 0xFFFFFFFFL, rtc.read(Rtc.COUNT_LO, 4));
        assertEquals(1, rtc.read(Rtc.COUNT_HI, 4));
        assertEquals((1_700_000_000L + 5_000_000L) & 0xFFFFFFFFL, rtc.read(Rtc.SECONDS, 4));
        assertEquals(1000, rtc.read(Rtc.FREQ, 4));
        rtc.reset();
        assertEquals(0, rtc.read(Rtc.COUNT_LO, 4));
        assertFalse(line[0]);
    }

    @Property(tries = 200)
    void rtcFiresOncePerElapsedPeriodBoundary(@ForAll @IntRange(min = 1, max = 500) int period,
                                              @ForAll("steps") int[] steps) {
        Rtc rtc = new Rtc("rtc", 1, IrqLine.NONE);
        rtc.write(Rtc.PERIOD, 4, period);
        long t = 0;
        for (int s : steps) {
            rtc.tick(s);
            boolean crossed = (t + s) / period > t / period;
            assertEquals(crossed, rtc.read(Rtc.STATUS, 4) == 1, "t=" + t + " step=" + s);
            rtc.write(Rtc.STATUS, 4, 1);
            t += s;
        }
    }

    @net.jqwik.api.Provide
    net.jqwik.api.Arbitrary<int[]> steps() {
        return net.jqwik.api.Arbitraries.integers().between(0, 1000).array(int[].class).ofMaxSize(30);
    }
}
