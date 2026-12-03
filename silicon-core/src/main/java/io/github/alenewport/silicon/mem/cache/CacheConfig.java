package io.github.alenewport.silicon.mem.cache;

import java.util.Objects;

/**
 * Geometry and policies of one cache. Size, line size and associativity must be powers of two, and
 * the cache must hold at least one full set.
 *
 * @param latency cycles charged when this level is looked up (hit or miss)
 * @param seed    seed of the {@link ReplacementPolicy#RANDOM} generator, ignored by other policies
 */
public record CacheConfig(String name, long sizeBytes, int lineBytes, int ways, ReplacementPolicy policy,
                          boolean writeBack, boolean writeAllocate, int latency, long seed) {
    /** Upper bound on lines so the model's arrays stay reasonable (64 Mi lines). */
    static final long MAX_LINES = 1L << 26;

    public CacheConfig {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(policy, "policy");
        requirePowerOfTwo(name, "size", sizeBytes);
        requirePowerOfTwo(name, "line size", lineBytes);
        requirePowerOfTwo(name, "associativity", ways);
        if (sizeBytes < (long) lineBytes * ways)
            throw new IllegalArgumentException(name + ": " + sizeBytes + " bytes cannot hold one set of " + ways + " x " + lineBytes + "-byte lines");
        if (sizeBytes / lineBytes > MAX_LINES) throw new IllegalArgumentException(name + ": more than " + MAX_LINES + " lines");
        if (latency < 0) throw new IllegalArgumentException(name + ": latency must be >= 0");
    }

    /** LRU, write-back, write-allocate, 1-cycle latency. */
    public static CacheConfig of(String name, long sizeBytes, int lineBytes, int ways) {
        return new CacheConfig(name, sizeBytes, lineBytes, ways, ReplacementPolicy.LRU, true, true, 1, 0);
    }

    public CacheConfig withPolicy(ReplacementPolicy p) { return new CacheConfig(name, sizeBytes, lineBytes, ways, p, writeBack, writeAllocate, latency, seed); }
    public CacheConfig withWritePolicy(boolean wb, boolean wa) { return new CacheConfig(name, sizeBytes, lineBytes, ways, policy, wb, wa, latency, seed); }
    public CacheConfig withLatency(int l) { return new CacheConfig(name, sizeBytes, lineBytes, ways, policy, writeBack, writeAllocate, l, seed); }
    public CacheConfig withSeed(long s) { return new CacheConfig(name, sizeBytes, lineBytes, ways, policy, writeBack, writeAllocate, latency, s); }

    public int sets() { return (int) (sizeBytes / lineBytes / ways); }

    private static void requirePowerOfTwo(String name, String what, long v) {
        if (v <= 0 || (v & (v - 1)) != 0) throw new IllegalArgumentException(name + ": " + what + " must be a positive power of two, got " + v);
    }
}
