package io.github.alenewport.silicon.mem;

/**
 * A memory-mapped region on the {@link Bus}. Offsets are relative to the mapping base. Sizes are
 * 1, 2, 4 or 8 bytes, little-endian; loads return the value zero-extended.
 */
public interface Device {
    String name();

    /** Size of the mapped window in bytes. */
    long size();

    long read(long offset, int size);

    void write(long offset, int size, long value);

    /** Advances device time by guest cycles; devices must never use host wall-clock time. */
    default void tick(long cycles) { }

    /** Restores power-on state. */
    default void reset() { }
}
