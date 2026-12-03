package io.github.alenewport.silicon.os;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SFS ("Silicon File System"): the flat, contiguous-allocation file system used by SiliconOS
 * disk images. All integers are little-endian u32.
 *
 * <pre>
 * sector 0          superblock: "SFS1", version, totalSectors, dirSectors, dataStart,
 *                   kernelStart, kernelSize (bytes), nextFree
 * sectors 1..D      directory: 64-byte entries {name[48] NUL-padded, start, size, flags, reserved}
 *                   an entry with name[0] == 0 is free
 * sectors D+1..     file data, each file contiguous; the kernel is stored first
 * </pre>
 * Contiguous allocation keeps the guest driver tiny; deleted space is not reused (documented).
 */
public final class SfsImage {
    public static final int SECTOR = 512, ENTRY = 64, NAME_MAX = 47, MAGIC = 0x31534653; // "SFS1"
    public static final int FLAG_EXEC = 1;
    public static final int MAX_SECTORS = 1 << 20; // 512 MiB, bounds untrusted images

    /** A file read back from an image. */
    public record FileEntry(String name, int start, int size, int flags) { }

    private SfsImage() { }

    /**
     * Builds an image holding {@code kernel} (may be empty) and {@code files}.
     *
     * @param executables names whose entries get {@link #FLAG_EXEC}
     */
    public static byte[] build(byte[] kernel, Map<String, byte[]> files, java.util.Set<String> executables, int totalSectors, int dirSectors) {
        if (totalSectors < 2 || totalSectors > MAX_SECTORS) throw new IllegalArgumentException("total sectors must be 2.." + MAX_SECTORS);
        if (dirSectors < 1 || files.size() > dirSectors * (SECTOR / ENTRY)) throw new IllegalArgumentException("directory too small for " + files.size() + " files");
        ByteBuffer img = ByteBuffer.allocate(totalSectors * SECTOR).order(ByteOrder.LITTLE_ENDIAN);
        int next = 1 + dirSectors;
        int kernelStart = next;
        next = put(img, next, kernel, totalSectors, "kernel");
        int e = 0;
        for (Map.Entry<String, byte[]> f : files.entrySet()) {
            byte[] name = f.getKey().getBytes(StandardCharsets.UTF_8);
            if (name.length == 0 || name.length > NAME_MAX || f.getKey().contains("\0")) throw new IllegalArgumentException("bad file name: " + f.getKey());
            int start = next;
            next = put(img, next, f.getValue(), totalSectors, f.getKey());
            int off = SECTOR + e++ * ENTRY;
            img.put(off, name);
            img.putInt(off + 48, start).putInt(off + 52, f.getValue().length).putInt(off + 56, executables.contains(f.getKey()) ? FLAG_EXEC : 0);
        }
        img.putInt(0, MAGIC).putInt(4, 1).putInt(8, totalSectors).putInt(12, dirSectors).putInt(16, 1 + dirSectors)
                .putInt(20, kernelStart).putInt(24, kernel.length).putInt(28, next);
        return img.array();
    }

    private static int put(ByteBuffer img, int sector, byte[] data, int total, String what) {
        int sectors = (data.length + SECTOR - 1) / SECTOR;
        if ((long) sector + sectors > total) throw new IllegalArgumentException("disk full while adding " + what);
        img.put(sector * SECTOR, data);
        return sector + sectors;
    }

    /** Lists the files of an image, validating every field. */
    public static List<FileEntry> list(byte[] image) {
        ByteBuffer b = header(image);
        int dirSectors = b.getInt(12);
        List<FileEntry> out = new ArrayList<>();
        for (int off = SECTOR; off < SECTOR * (1 + dirSectors); off += ENTRY) {
            if (b.get(off) == 0) continue;
            int len = 0;
            while (len < NAME_MAX && b.get(off + len) != 0) len++;
            String name = new String(image, off, len, StandardCharsets.UTF_8);
            int start = b.getInt(off + 48), size = b.getInt(off + 52);
            if (start < 1 + dirSectors || size < 0 || (long) start * SECTOR + size > image.length)
                throw new IllegalArgumentException("directory entry '" + name + "' points outside the image");
            out.add(new FileEntry(name, start, size, b.getInt(off + 56)));
        }
        return out;
    }

    /** Contents of every file, by name. */
    public static Map<String, byte[]> read(byte[] image) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (FileEntry f : list(image)) {
            byte[] data = new byte[f.size()];
            System.arraycopy(image, f.start() * SECTOR, data, 0, f.size());
            files.put(f.name(), data);
        }
        return files;
    }

    /** The kernel stored in the image. */
    public static byte[] kernel(byte[] image) {
        ByteBuffer b = header(image);
        int start = b.getInt(20), size = b.getInt(24);
        if (start < 1 || size < 0 || (long) start * SECTOR + size > image.length) throw new IllegalArgumentException("kernel location is outside the image");
        byte[] k = new byte[size];
        System.arraycopy(image, start * SECTOR, k, 0, size);
        return k;
    }

    private static ByteBuffer header(byte[] image) {
        if (image.length < 2 * SECTOR || image.length % SECTOR != 0) throw new IllegalArgumentException("image size must be a multiple of 512 bytes and at least 1 KiB");
        ByteBuffer b = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN);
        if (b.getInt(0) != MAGIC) throw new IllegalArgumentException("not an SFS image (bad magic)");
        int total = b.getInt(8), dir = b.getInt(12);
        if (total != image.length / SECTOR) throw new IllegalArgumentException("superblock sector count does not match image size");
        if (dir < 1 || dir >= total) throw new IllegalArgumentException("bad directory size");
        return b;
    }
}
