package io.github.alenewport.silicon.mem.cache;

import java.util.Arrays;

/**
 * DRAM timing with per-bank row buffers and an open-page policy: a row stays open after an access
 * until another row of the same bank is needed. Addresses map as {@code [row | bank | column]}, so
 * consecutive row-sized chunks of the address space rotate across banks. One access transfers one
 * burst (a cache line). Refresh, rank/channel parallelism and bus turnaround are not modelled.
 */
public final class Dram implements CacheHierarchy.Memory {
    public enum RowOutcome { HIT, EMPTY, CONFLICT }

    /**
     * Timing in CPU cycles: column access (tCAS/CL), activate (tRCD), precharge (tRP) and burst transfer.
     */
    public record Config(int banks, int rowBytes, int tCas, int tRcd, int tRp, int tBurst) {
        /**
         * Illustrative DDR4-2400-class part seen from a 3 GHz core: CL = tRCD = tRP of about 14 ns
         * (42 cycles) and an 8-beat burst of about 3.3 ns (10 cycles), 16 banks, 8 KiB rows.
         */
        public static final Config DDR4_LIKE = new Config(16, 8192, 42, 42, 42, 10);

        public Config {
            if (banks <= 0 || Integer.bitCount(banks) != 1) throw new IllegalArgumentException("DRAM banks must be a positive power of two, got " + banks);
            if (rowBytes <= 0 || Integer.bitCount(rowBytes) != 1) throw new IllegalArgumentException("DRAM row size must be a positive power of two, got " + rowBytes);
            if (tCas < 0 || tRcd < 0 || tRp < 0 || tBurst < 0) throw new IllegalArgumentException("DRAM timings must be >= 0");
        }

        public int latency(RowOutcome o) {
            return switch (o) {
                case HIT -> tCas + tBurst;
                case EMPTY -> tRcd + tCas + tBurst;
                case CONFLICT -> tRp + tRcd + tCas + tBurst;
            };
        }
    }

    private final Config cfg;
    private final long[] openRow;
    private final long[] outcomes = new long[RowOutcome.values().length];
    private long reads, writes;

    public Dram(Config cfg) {
        this.cfg = cfg;
        openRow = new long[cfg.banks()];
        Arrays.fill(openRow, -1);
    }

    public Config config() { return cfg; }

    public int bank(long addr) { return (int) ((addr >>> Integer.numberOfTrailingZeros(cfg.rowBytes())) & (cfg.banks() - 1)); }

    public long row(long addr) { return addr >>> Integer.numberOfTrailingZeros(cfg.rowBytes()) >>> Integer.numberOfTrailingZeros(cfg.banks()); }

    /** What an access to {@code addr} would find right now, without changing state. */
    public RowOutcome classify(long addr) {
        long open = openRow[bank(addr)];
        return open == row(addr) ? RowOutcome.HIT : open < 0 ? RowOutcome.EMPTY : RowOutcome.CONFLICT;
    }

    @Override
    public int access(long addr, boolean write) {
        RowOutcome o = classify(addr);
        openRow[bank(addr)] = row(addr);
        outcomes[o.ordinal()]++;
        if (write) writes++; else reads++;
        return cfg.latency(o);
    }

    /** Open row of a bank, or -1 if precharged. */
    public long openRow(int bank) { return openRow[bank]; }

    public long count(RowOutcome o) { return outcomes[o.ordinal()]; }
    public long reads() { return reads; }
    public long writes() { return writes; }

    public void reset() {
        Arrays.fill(openRow, -1);
        Arrays.fill(outcomes, 0);
        reads = writes = 0;
    }
}
