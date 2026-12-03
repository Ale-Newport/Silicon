package io.github.alenewport.silicon.mem.cache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Split L1 (instruction and data; pass the same cache twice for a unified L1) over any number of
 * lower levels (typically L2 and L3) and main memory. The hierarchy is non-inclusive
 * non-exclusive: every demand miss fills each level it passes through, and an eviction from a
 * lower level never invalidates the copies above it.
 *
 * <p>Timing is serial look-up: an access pays the latency of every level it visits plus the
 * memory latency if it misses everywhere. Writebacks and write-through traffic go to the next level
 * through an assumed write buffer, so they update state and statistics but add no latency.
 */
public final class CacheHierarchy {
    public enum Kind { FETCH, READ, WRITE }

    /** Main memory timing: returns the latency in cycles of one line-sized access. */
    @FunctionalInterface
    public interface Memory {
        int access(long lineAddress, boolean write);
    }

    public static Memory fixedLatency(int cycles) {
        if (cycles < 0) throw new IllegalArgumentException("memory latency must be >= 0");
        return (a, w) -> cycles;
    }

    private final Cache l1i, l1d;
    private final List<Cache> lower;
    private final Memory memory;
    private long accesses, totalLatency, memoryReads, memoryWrites;

    public CacheHierarchy(Cache l1i, Cache l1d, List<Cache> lower, Memory memory) {
        this.l1i = Objects.requireNonNull(l1i, "l1i");
        this.l1d = Objects.requireNonNull(l1d, "l1d");
        this.lower = List.copyOf(lower);
        this.memory = Objects.requireNonNull(memory, "memory");
        Map<Cache, Boolean> seen = new IdentityHashMap<>();
        seen.put(l1i, true);
        seen.put(l1d, true);
        int line = Math.max(l1i.config().lineBytes(), l1d.config().lineBytes());
        for (Cache c : this.lower) {
            if (seen.put(c, true) != null) throw new IllegalArgumentException(c.config().name() + " appears twice in the hierarchy");
            if (c.config().lineBytes() < line)
                throw new IllegalArgumentException(c.config().name() + ": line size " + c.config().lineBytes() + " is smaller than the level above (" + line + ")");
            line = c.config().lineBytes();
        }
    }

    /** Performs a demand access and returns its latency in cycles. Only the line holding {@code addr} is touched. */
    public int access(Kind kind, long addr) {
        int lat = lookup(kind == Kind.FETCH ? l1i : l1d, 0, addr, kind == Kind.WRITE, false);
        accesses++;
        totalLatency += lat;
        return lat;
    }

    private int lookup(Cache c, int next, long addr, boolean write, boolean fullLine) {
        CacheConfig cfg = c.config();
        Cache.Result r = c.access(addr, write);
        if (r.victimDirty()) below(next, r.victimAddress(), true, true);
        boolean allocate = cfg.writeAllocate();
        if (write && (!cfg.writeBack() || !r.hit() && !allocate)) below(next, addr, true, false);
        if (r.hit() || write && (fullLine || !allocate)) return cfg.latency();
        return cfg.latency() + below(next, c.lineAddress(addr), false, false);
    }

    private int below(int next, long addr, boolean write, boolean fullLine) {
        if (next < lower.size()) return lookup(lower.get(next), next + 1, addr, write, fullLine);
        if (write) memoryWrites++; else memoryReads++;
        return memory.access(addr, write);
    }

    /** Every distinct cache, top-down: L1I, L1D (if separate), then the lower levels. */
    public List<Cache> levels() {
        List<Cache> all = new ArrayList<>();
        all.add(l1i);
        if (l1d != l1i) all.add(l1d);
        all.addAll(lower);
        return Collections.unmodifiableList(all);
    }

    public Cache l1i() { return l1i; }
    public Cache l1d() { return l1d; }
    /** Levels below L1, top-down. */
    public List<Cache> lower() { return lower; }

    public long accesses() { return accesses; }
    public long totalLatency() { return totalLatency; }
    public double averageLatency() { return accesses == 0 ? 0 : (double) totalLatency / accesses; }
    public long memoryReads() { return memoryReads; }
    public long memoryWrites() { return memoryWrites; }

    /** Empties every cache and clears counters (main memory timing state is not owned here). */
    public void reset() {
        for (Cache c : levels()) c.reset();
        accesses = totalLatency = memoryReads = memoryWrites = 0;
    }
}
