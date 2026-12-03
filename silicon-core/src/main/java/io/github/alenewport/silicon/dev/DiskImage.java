package io.github.alenewport.silicon.dev;

import java.util.Arrays;
import java.util.HexFormat;

/**
 * An in-memory disk of 512-byte sectors. The host reads or writes image files itself and passes
 * bytes in and out; this class never touches the file system.
 */
public final class DiskImage {
    public static final int SECTOR_SIZE = 512;
    public static final int MAX_SECTORS = Integer.MAX_VALUE / SECTOR_SIZE;

    private static final java.util.concurrent.atomic.AtomicLong VERSIONS = new java.util.concurrent.atomic.AtomicLong();

    private final byte[] data;
    /** Changes (to a never reused value) on every write, so snapshots can skip comparing unchanged disks. */
    long version = VERSIONS.incrementAndGet();

    private DiskImage(byte[] data) { this.data = data; }

    void written() { version = VERSIONS.incrementAndGet(); }

    /** A zero-filled disk. */
    public static DiskImage blank(int sectors) {
        if (sectors < 1 || sectors > MAX_SECTORS) throw new IllegalArgumentException("sectors must be 1.." + MAX_SECTORS);
        return new DiskImage(new byte[sectors * SECTOR_SIZE]);
    }

    /** A disk holding a copy of {@code bytes}, zero-padded to a whole number of sectors (at least one). */
    public static DiskImage of(byte[] bytes) {
        long sectors = Math.max(1, (bytes.length + (long) SECTOR_SIZE - 1) / SECTOR_SIZE);
        if (sectors > MAX_SECTORS) throw new IllegalArgumentException("image too large");
        return new DiskImage(Arrays.copyOf(bytes, (int) sectors * SECTOR_SIZE));
    }

    public int sectors() { return data.length / SECTOR_SIZE; }

    /** A copy of the whole image, for saving. */
    public byte[] bytes() { return data.clone(); }

    /** Live backing array, for the block device. */
    byte[] raw() { return data; }

    public byte[] readSector(int sector) {
        int at = offset(sector);
        return Arrays.copyOfRange(data, at, at + SECTOR_SIZE);
    }

    /** Writes up to one sector; shorter data leaves the rest of the sector unchanged. */
    public void writeSector(int sector, byte[] bytes) {
        if (bytes.length > SECTOR_SIZE) throw new IllegalArgumentException("more than one sector of data");
        System.arraycopy(bytes, 0, data, offset(sector), bytes.length);
        written();
    }

    /** Number of sectors containing at least one non-zero byte. */
    public int usedSectors() {
        int used = 0;
        for (int s = 0; s < sectors(); s++)
            for (int i = s * SECTOR_SIZE, end = i + SECTOR_SIZE; i < end; i++)
                if (data[i] != 0) {
                    used++;
                    break;
                }
        return used;
    }

    /** Classic 16-bytes-per-line hex dump of one sector. */
    public String hexdump(int sector) {
        int at = offset(sector);
        StringBuilder sb = new StringBuilder();
        HexFormat hex = HexFormat.of();
        for (int i = 0; i < SECTOR_SIZE; i += 16) {
            sb.append(String.format("%08x  ", (long) at + i));
            for (int j = 0; j < 16; j++) sb.append(hex.toHexDigits(data[at + i + j])).append(j == 7 ? "  " : " ");
            sb.append(" |");
            for (int j = 0; j < 16; j++) {
                int c = data[at + i + j] & 0xFF;
                sb.append(c >= 0x20 && c < 0x7F ? (char) c : '.');
            }
            sb.append("|\n");
        }
        return sb.toString();
    }

    public String summary() {
        return sectors() + " sectors x " + SECTOR_SIZE + " bytes = " + data.length + " bytes, " + usedSectors() + " non-empty";
    }

    private int offset(int sector) {
        if (sector < 0 || sector >= sectors()) throw new IllegalArgumentException("sector " + sector + " outside 0.." + (sectors() - 1));
        return sector * SECTOR_SIZE;
    }
}
