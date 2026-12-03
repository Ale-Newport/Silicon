package io.github.alenewport.silicon.mem.cache;

import java.util.List;

/**
 * Generic translation lookaside buffer timing model: a set-associative cache of page numbers. It
 * models hits and misses only; the page walk itself is a fixed {@code missPenalty}.
 */
public final class Tlb {
    private final Cache entries;
    private final int missPenalty;

    public Tlb(int entries, int ways, int pageBytes, ReplacementPolicy policy, long seed, int missPenalty) {
        if (missPenalty < 0) throw new IllegalArgumentException("TLB miss penalty must be >= 0");
        if (entries <= 0 || Integer.bitCount(entries) != 1) throw new IllegalArgumentException("TLB entries must be a positive power of two, got " + entries);
        this.entries = new Cache(new CacheConfig("TLB", (long) entries * pageBytes, pageBytes, ways, policy, true, true, 0, seed));
        this.missPenalty = missPenalty;
    }

    /** Looks up the page of {@code vaddr}, filling it on a miss; returns the added latency (0 on a hit). */
    public int access(long vaddr) { return entries.access(vaddr, false).hit() ? 0 : missPenalty; }

    public int missPenalty() { return missPenalty; }
    public Cache.Stats stats() { return entries.stats(); }
    public int entryCount() { return (int) (entries.config().sizeBytes() / entries.config().lineBytes()); }
    /** Entry state; {@code tag} is the virtual page number divided by the number of sets. */
    public List<Cache.LineState> entries() { return entries.lines(); }
    public void reset() { entries.reset(); }
}
