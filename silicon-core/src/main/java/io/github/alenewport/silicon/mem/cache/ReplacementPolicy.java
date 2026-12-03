package io.github.alenewport.silicon.mem.cache;

/** How a full set picks the line to evict. Invalid ways are always filled first, lowest way first. */
public enum ReplacementPolicy {
    /** True least-recently-used. */
    LRU,
    /** Oldest fill is evicted; hits do not refresh a line. */
    FIFO,
    /** Binary-tree pseudo-LRU: {@code ways - 1} bits per set, each pointing away from the last use. */
    PLRU,
    /** Uniformly random way from a seeded generator, so runs are reproducible. */
    RANDOM
}
