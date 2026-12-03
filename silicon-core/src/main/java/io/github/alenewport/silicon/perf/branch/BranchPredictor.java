package io.github.alenewport.silicon.perf.branch;

/**
 * Conditional-branch direction predictor. Tables are indexed by {@code pc >>> 2}; with compressed
 * instructions two branches 2 bytes apart share an entry. Statistics count {@link #update} calls.
 */
public final class BranchPredictor {
    public enum Kind { STATIC_NOT_TAKEN, STATIC_BTFN, ONE_BIT, TWO_BIT, GSHARE }

    private static final int MAX_BITS = 24;

    private final Kind kind;
    private final byte[] table;
    private final int mask, historyBits;
    private int history;
    private long predictions, mispredictions;

    private BranchPredictor(Kind kind, int bits, int historyBits) {
        if (bits < 0 || bits > MAX_BITS) throw new IllegalArgumentException("table index bits must be 0.." + MAX_BITS + ", got " + bits);
        this.kind = kind;
        this.table = new byte[1 << bits];
        this.mask = (1 << bits) - 1;
        this.historyBits = historyBits;
        reset();
    }

    /** Always predicts not taken. */
    public static BranchPredictor staticNotTaken() { return new BranchPredictor(Kind.STATIC_NOT_TAKEN, 0, 0); }

    /** Backward taken, forward not taken (by the sign of the branch offset). */
    public static BranchPredictor btfn() { return new BranchPredictor(Kind.STATIC_BTFN, 0, 0); }

    /** Last outcome per entry; {@code entries} must be a power of two. */
    public static BranchPredictor oneBit(int entries) { return new BranchPredictor(Kind.ONE_BIT, log2(entries), 0); }

    /** Two-bit saturating counters, initially weakly not taken. */
    public static BranchPredictor twoBit(int entries) { return new BranchPredictor(Kind.TWO_BIT, log2(entries), 0); }

    /** McFarling gshare: 2-bit counters indexed by {@code (pc >>> 2) xor globalHistory}, 2^historyBits entries. */
    public static BranchPredictor gshare(int historyBits) {
        if (historyBits < 1 || historyBits > MAX_BITS) throw new IllegalArgumentException("gshare history bits must be 1.." + MAX_BITS + ", got " + historyBits);
        return new BranchPredictor(Kind.GSHARE, historyBits, historyBits);
    }

    public Kind kind() { return kind; }

    public String name() {
        return switch (kind) {
            case STATIC_NOT_TAKEN -> "static not-taken";
            case STATIC_BTFN -> "static BTFN";
            case ONE_BIT -> "1-bit (" + table.length + ")";
            case TWO_BIT -> "2-bit (" + table.length + ")";
            case GSHARE -> "gshare (" + historyBits + " history bits)";
        };
    }

    /** Predicted direction of the conditional branch at {@code pc} whose taken target is {@code target}. */
    public boolean predict(long pc, long target) {
        return switch (kind) {
            case STATIC_NOT_TAKEN -> false;
            case STATIC_BTFN -> Long.compareUnsigned(target, pc) <= 0;
            case ONE_BIT -> table[index(pc)] != 0;
            case TWO_BIT, GSHARE -> table[index(pc)] >= 2;
        };
    }

    /** Records the resolved outcome: updates statistics (against the prediction made now) and trains. */
    public void update(long pc, long target, boolean taken) {
        predictions++;
        if (predict(pc, target) != taken) mispredictions++;
        switch (kind) {
            case STATIC_NOT_TAKEN, STATIC_BTFN -> { }
            case ONE_BIT -> table[index(pc)] = (byte) (taken ? 1 : 0);
            case TWO_BIT, GSHARE -> {
                int i = index(pc);
                table[i] = (byte) (taken ? Math.min(3, table[i] + 1) : Math.max(0, table[i] - 1));
                if (kind == Kind.GSHARE) history = (history << 1 | (taken ? 1 : 0)) & mask;
            }
        }
    }

    private int index(long pc) {
        int i = (int) (pc >>> 2) & mask;
        return kind == Kind.GSHARE ? (i ^ history) & mask : i;
    }

    public long predictions() { return predictions; }
    public long mispredictions() { return mispredictions; }
    /** Fraction predicted correctly; 1 when nothing was predicted. */
    public double accuracy() { return predictions == 0 ? 1 : 1 - (double) mispredictions / predictions; }

    public void reset() {
        java.util.Arrays.fill(table, (byte) (kind == Kind.ONE_BIT ? 0 : 1));
        history = 0;
        predictions = mispredictions = 0;
    }

    private static int log2(int entries) {
        if (entries <= 0 || Integer.bitCount(entries) != 1) throw new IllegalArgumentException("predictor entries must be a positive power of two, got " + entries);
        return Integer.numberOfTrailingZeros(entries);
    }
}
