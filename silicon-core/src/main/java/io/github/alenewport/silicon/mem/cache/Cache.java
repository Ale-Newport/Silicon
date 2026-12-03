package io.github.alenewport.silicon.mem.cache;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Tag-only set-associative cache model: it tracks which lines are present, dirty and how recently
 * they were used, but holds no data (the backing memory stays authoritative). Accesses are line
 * granular: the line containing the first byte is looked up.
 */
public final class Cache {
    /** Outcome of one access. {@code victimAddress} is the evicted line's address, or -1 if none. */
    public record Result(boolean hit, long victimAddress, boolean victimDirty) {
        static final Result HIT = new Result(true, -1, false), MISS = new Result(false, -1, false);
    }

    /** Counters; {@code fills} counts allocations, so misses minus fills are no-write-allocate misses. */
    public record Stats(long reads, long writes, long readHits, long writeHits, long fills, long evictions, long writebacks) {
        public long accesses() { return reads + writes; }
        public long hits() { return readHits + writeHits; }
        public long misses() { return accesses() - hits(); }
        public double hitRate() { return accesses() == 0 ? 0 : (double) hits() / accesses(); }
    }

    /** One way of one set, for state viewers. {@code age} is the recency rank among valid lines, 0 = most recent. */
    public record LineState(int set, int way, boolean valid, boolean dirty, long tag, int age) { }

    private final CacheConfig cfg;
    private final int sets, ways, offsetBits, indexBits;
    private final long[] tags, lastUse, filledAt;
    private final boolean[] valid, dirty, plru;
    private SplittableRandom rng;
    private long clock, reads, writes, readHits, writeHits, fills, evictions, writebacks;

    public Cache(CacheConfig cfg) {
        this.cfg = cfg;
        sets = cfg.sets();
        ways = cfg.ways();
        offsetBits = Integer.numberOfTrailingZeros(cfg.lineBytes());
        indexBits = Integer.numberOfTrailingZeros(sets);
        int n = sets * ways;
        tags = new long[n];
        lastUse = new long[n];
        filledAt = new long[n];
        valid = new boolean[n];
        dirty = new boolean[n];
        plru = new boolean[sets * (ways - 1)];
        rng = new SplittableRandom(cfg.seed());
    }

    public CacheConfig config() { return cfg; }

    public Stats stats() { return new Stats(reads, writes, readHits, writeHits, fills, evictions, writebacks); }

    /** Address of the first byte of the line containing {@code addr}. */
    public long lineAddress(long addr) { return addr & -(long) cfg.lineBytes(); }

    public Result access(long addr, boolean write) {
        clock++;
        if (write) writes++; else reads++;
        long line = addr >>> offsetBits;
        int set = (int) (line & (sets - 1));
        long tag = line >>> indexBits;
        int base = set * ways;
        for (int w = 0; w < ways; w++) {
            int i = base + w;
            if (valid[i] && tags[i] == tag) {
                if (write) {
                    writeHits++;
                    if (cfg.writeBack()) dirty[i] = true;
                } else readHits++;
                touch(set, w);
                return Result.HIT;
            }
        }
        if (write && !cfg.writeAllocate()) return Result.MISS;
        int w = victim(set);
        int i = base + w;
        long victim = -1;
        boolean victimDirty = false;
        if (valid[i]) {
            evictions++;
            victim = ((tags[i] << indexBits) | set) << offsetBits;
            victimDirty = dirty[i];
            if (victimDirty) writebacks++;
        }
        fills++;
        valid[i] = true;
        tags[i] = tag;
        dirty[i] = write && cfg.writeBack();
        filledAt[i] = clock;
        touch(set, w);
        return new Result(false, victim, victimDirty);
    }

    /** True if the line holding {@code addr} is present; does not count as an access or update recency. */
    public boolean contains(long addr) {
        long line = addr >>> offsetBits;
        int set = (int) (line & (sets - 1));
        long tag = line >>> indexBits;
        for (int i = set * ways; i < (set + 1) * ways; i++) if (valid[i] && tags[i] == tag) return true;
        return false;
    }

    public int validLines() {
        int n = 0;
        for (boolean v : valid) if (v) n++;
        return n;
    }

    public int dirtyLines() {
        int n = 0;
        for (int i = 0; i < valid.length; i++) if (valid[i] && dirty[i]) n++;
        return n;
    }

    /** Snapshot of one set's ways. */
    public List<LineState> set(int set) {
        if (set < 0 || set >= sets) throw new IndexOutOfBoundsException("set " + set + " of " + sets);
        List<LineState> out = new ArrayList<>(ways);
        int base = set * ways;
        for (int w = 0; w < ways; w++) {
            int i = base + w, age = 0;
            if (valid[i]) for (int o = base; o < base + ways; o++) if (valid[o] && lastUse[o] > lastUse[i]) age++;
            out.add(new LineState(set, w, valid[i], valid[i] && dirty[i], tags[i], valid[i] ? age : -1));
        }
        return out;
    }

    /** Snapshot of every line, set by set. */
    public List<LineState> lines() {
        List<LineState> out = new ArrayList<>(sets * ways);
        for (int s = 0; s < sets; s++) out.addAll(set(s));
        return out;
    }

    /** Invalidates everything (dirty data is discarded), clears statistics and reseeds. */
    public void reset() {
        java.util.Arrays.fill(valid, false);
        java.util.Arrays.fill(dirty, false);
        java.util.Arrays.fill(plru, false);
        rng = new SplittableRandom(cfg.seed());
        clock = reads = writes = readHits = writeHits = fills = evictions = writebacks = 0;
    }

    private void touch(int set, int way) {
        lastUse[set * ways + way] = clock;
        int levels = Integer.numberOfTrailingZeros(ways), node = 0, base = set * (ways - 1);
        for (int l = levels - 1; l >= 0; l--) {
            int dir = (way >>> l) & 1;
            plru[base + node] = dir == 0; // point the victim search at the other half
            node = 2 * node + 1 + dir;
        }
    }

    private int victim(int set) {
        int base = set * ways;
        for (int w = 0; w < ways; w++) if (!valid[base + w]) return w;
        return switch (cfg.policy()) {
            case LRU -> oldest(base, lastUse);
            case FIFO -> oldest(base, filledAt);
            case RANDOM -> rng.nextInt(ways);
            case PLRU -> {
                int levels = Integer.numberOfTrailingZeros(ways), node = 0, way = 0, pb = set * (ways - 1);
                for (int l = 0; l < levels; l++) {
                    int dir = plru[pb + node] ? 1 : 0;
                    way = way << 1 | dir;
                    node = 2 * node + 1 + dir;
                }
                yield way;
            }
        };
    }

    private int oldest(int base, long[] stamp) {
        int best = 0;
        for (int w = 1; w < ways; w++) if (stamp[base + w] < stamp[base + best]) best = w;
        return best;
    }
}
