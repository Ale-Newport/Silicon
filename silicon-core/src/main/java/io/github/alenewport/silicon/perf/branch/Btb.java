package io.github.alenewport.silicon.perf.branch;

import java.util.Arrays;

/** Direct-mapped branch target buffer with full-PC tags, indexed by {@code pc >>> 2}. */
public final class Btb {
    private final long[] tags, targets;
    private final int mask;
    private long lookups, hits;

    public Btb(int entries) {
        if (entries <= 0 || Integer.bitCount(entries) != 1) throw new IllegalArgumentException("BTB entries must be a positive power of two, got " + entries);
        tags = new long[entries];
        targets = new long[entries];
        mask = entries - 1;
        reset();
    }

    /** Predicted target of the control transfer at {@code pc}, or -1 if not present. */
    public long lookup(long pc) {
        lookups++;
        int i = (int) (pc >>> 2) & mask;
        if (tags[i] != pc) return -1;
        hits++;
        return targets[i];
    }

    public void update(long pc, long target) {
        int i = (int) (pc >>> 2) & mask;
        tags[i] = pc;
        targets[i] = target;
    }

    public int entries() { return tags.length; }
    public long lookups() { return lookups; }
    public long hits() { return hits; }

    public void reset() {
        Arrays.fill(tags, -1);
        lookups = hits = 0;
    }
}
