package io.github.alenewport.silicon.machine;

import java.util.Arrays;
import java.util.BitSet;

/**
 * An immutable copy of a {@code byte[]} or {@code int[]} prefix, kept as 4 KiB pages. A snapshot
 * taken with a {@code previous} snapshot reuses the previous page objects for pages known to be
 * unchanged, so consecutive snapshots of a mostly idle memory cost only the pages that changed.
 * Each snapshot is still complete on its own.
 */
public final class PageSnapshot {
    public static final int PAGE_BYTES = 4096;

    private final Object[] pages; // byte[] or int[], all full-sized except maybe the last
    private final int length;     // elements
    private final boolean bytes;

    private PageSnapshot(Object[] pages, int length, boolean bytes) {
        this.pages = pages;
        this.length = length;
        this.bytes = bytes;
    }

    /**
     * Copies {@code array[0..length)}. A page is shared with {@code previous} when it has the same
     * extent there and either {@code dirty} is non-null and its bit is clear (the caller guarantees the
     * page was not written since {@code previous}), or {@code dirty} is null and its contents are equal.
     */
    public static PageSnapshot of(Object array, int length, PageSnapshot previous, BitSet dirty) {
        boolean isBytes = array instanceof byte[];
        if (!isBytes && !(array instanceof int[])) throw new IllegalArgumentException("byte[] or int[] expected");
        int per = isBytes ? PAGE_BYTES : PAGE_BYTES / 4;
        Object[] pages = new Object[Math.ceilDiv(length, per)];
        for (int p = 0; p < pages.length; p++) {
            int from = p * per, to = Math.min(length, from + per);
            Object old = previous != null && previous.bytes == isBytes && p < previous.pages.length ? previous.pages[p] : null;
            boolean same = old != null && sizeOf(old) == to - from
                    && (dirty != null ? !dirty.get(p) : equal(array, from, to, old));
            pages[p] = same ? old : isBytes ? Arrays.copyOfRange((byte[]) array, from, to) : Arrays.copyOfRange((int[]) array, from, to);
        }
        return new PageSnapshot(pages, length, isBytes);
    }

    /** Number of saved elements. */
    public int length() { return length; }

    /** Copies the saved elements back to the start of {@code array}, which must be of the same type and large enough. */
    public void restoreInto(Object array) {
        if ((array instanceof byte[]) != bytes || java.lang.reflect.Array.getLength(array) < length)
            throw new IllegalArgumentException("snapshot does not fit the target array");
        int per = bytes ? PAGE_BYTES : PAGE_BYTES / 4;
        for (int p = 0; p < pages.length; p++) System.arraycopy(pages[p], 0, array, p * per, sizeOf(pages[p]));
    }

    /** Heap bytes of pages not shared with {@code a} or {@code b} (either may be null), plus the page table. */
    public long bytesExcluding(PageSnapshot a, PageSnapshot b) {
        long n = 16 + 8L * pages.length;
        for (int p = 0; p < pages.length; p++)
            if (!sharedWith(a, p) && !sharedWith(b, p)) n += 16 + (long) sizeOf(pages[p]) * (bytes ? 1 : 4);
        return n;
    }

    private boolean sharedWith(PageSnapshot o, int p) { return o != null && p < o.pages.length && o.pages[p] == pages[p]; }

    private static int sizeOf(Object page) { return page instanceof byte[] b ? b.length : ((int[]) page).length; }

    private static boolean equal(Object array, int from, int to, Object page) {
        if (array instanceof byte[] a) return Arrays.equals(a, from, to, (byte[]) page, 0, to - from);
        return Arrays.equals((int[]) array, from, to, (int[]) page, 0, to - from);
    }
}
