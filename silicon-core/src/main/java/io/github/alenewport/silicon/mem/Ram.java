package io.github.alenewport.silicon.mem;

import io.github.alenewport.silicon.machine.PageSnapshot;
import io.github.alenewport.silicon.machine.Stateful;
import java.util.Arrays;

/**
 * Byte-addressable RAM (or ROM when read-only) with 4 KiB page dirty tracking, used for incremental
 * snapshots: a state saved with the previously saved (or restored) state as {@code previous} copies
 * only the pages written since. Saving and restoring consume the dirty set, so callers of
 * {@link #takeDirtyPages} and snapshots should not be mixed.
 */
public final class Ram implements Device, Stateful {
    private record RamState(PageSnapshot pages) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return pages.bytesExcluding(pagesOf(a), pagesOf(b)); }
    }
    public static final int PAGE_BITS = 12;

    private final String name;
    private final byte[] data;
    private final boolean readOnly;
    private final long[] dirty;
    private RamState synced; // the dirty set holds the pages written since this state was saved or restored

    public Ram(String name, int size, boolean readOnly) {
        if (size <= 0) throw new IllegalArgumentException("RAM size must be positive");
        this.name = name;
        this.data = new byte[size];
        this.readOnly = readOnly;
        this.dirty = new long[((size >>> PAGE_BITS) + 64) / 64 + 1];
    }

    public Ram(String name, int size) { this(name, size, false); }

    @Override public String name() { return name; }
    @Override public long size() { return data.length; }
    public boolean isReadOnly() { return readOnly; }

    /** Direct access for loaders, the debugger and fast CPU paths. Writes bypass dirty tracking. */
    public byte[] data() { return data; }

    @Override
    public long read(long offset, int size) {
        int o = (int) offset;
        long v = 0;
        for (int i = size - 1; i >= 0; i--) v = v << 8 | (data[o + i] & 0xFF);
        return v;
    }

    @Override
    public void write(long offset, int size, long value) {
        if (readOnly) throw new MemoryAccessException(offset, true, name + " is read-only");
        int o = (int) offset;
        for (int i = 0; i < size; i++) data[o + i] = (byte) (value >>> (8 * i));
        markDirty(o, size);
    }

    /** Copies bytes in (loader path, works on ROM too). */
    public void load(long offset, byte[] bytes) {
        if (offset < 0 || offset + bytes.length > data.length) throw new IllegalArgumentException("image does not fit in " + name);
        System.arraycopy(bytes, 0, data, (int) offset, bytes.length);
        markDirty((int) offset, bytes.length);
    }

    private void markDirty(int offset, int len) {
        if (len == 0) return;
        for (int p = offset >>> PAGE_BITS, last = (offset + len - 1) >>> PAGE_BITS; p <= last; p++) dirty[p >>> 6] |= 1L << p;
    }

    /** Returns and clears the set of dirty page indices. */
    public java.util.BitSet takeDirtyPages() {
        java.util.BitSet b = java.util.BitSet.valueOf(dirty);
        Arrays.fill(dirty, 0);
        return b;
    }

    @Override
    public State saveState(State previous) {
        RamState prev = Stateful.castOrNull(previous, RamState.class);
        java.util.BitSet written = takeDirtyPages();
        // Dirty tracking is only relative to the last saved/restored state; otherwise compare page contents.
        RamState s = new RamState(PageSnapshot.of(data, data.length, pagesOf(prev), prev != null && prev == synced ? written : null));
        synced = s;
        return s;
    }

    @Override
    public void restoreState(State state) {
        RamState s = Stateful.cast(state, RamState.class);
        if (s.pages.length() != data.length) throw new IllegalArgumentException("state is for a RAM of another size");
        s.pages.restoreInto(data);
        Arrays.fill(dirty, 0);
        synced = s;
    }

    private static PageSnapshot pagesOf(State s) { return s instanceof RamState r ? r.pages : null; }

    @Override
    public void reset() {
        if (!readOnly) {
            Arrays.fill(data, (byte) 0);
            Arrays.fill(dirty, -1L);
        }
    }
}
