package io.github.alenewport.silicon.dev;

import io.github.alenewport.silicon.mem.Device;
import io.github.alenewport.silicon.mem.MemoryAccessException;

/** Helpers shared by memory-mapped devices. */
public final class Mmio {
    private Mmio() { }

    /**
     * Checks that a register access is an aligned 32-bit access and returns the register offset.
     * Anything else is refused with a {@link MemoryAccessException}, which the CPU reports as an
     * access fault.
     */
    public static int reg(Device d, long offset, int size, boolean write) {
        if (size != 4 || (offset & 3) != 0)
            throw new MemoryAccessException(offset, write, d.name() + " registers need aligned 32-bit accesses");
        return (int) offset;
    }

    /** Little-endian load of {@code size} bytes at byte offset {@code off} of an int-backed memory. */
    public static long readWords(int[] mem, long off, int size) {
        long v = 0;
        for (int i = size - 1; i >= 0; i--) {
            long b = off + i;
            v = v << 8 | (mem[(int) (b >>> 2)] >>> (8 * (b & 3))) & 0xFF;
        }
        return v;
    }

    /** Little-endian store of {@code size} bytes at byte offset {@code off} of an int-backed memory. */
    public static void writeWords(int[] mem, long off, int size, long value) {
        for (int i = 0; i < size; i++) {
            long b = off + i;
            int w = (int) (b >>> 2), sh = (int) (8 * (b & 3));
            mem[w] = mem[w] & ~(0xFF << sh) | (int) (value >>> (8 * i) & 0xFF) << sh;
        }
    }
}
