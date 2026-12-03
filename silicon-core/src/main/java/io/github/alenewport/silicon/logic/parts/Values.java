package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/** Four-state helpers shared by the library parts. */
final class Values {
    private Values() { }

    /**
     * The value that is certain when the true value is either {@code a} or {@code b}: bits where
     * both are known and equal keep that bit, all others become X.
     */
    static Value merge(Value a, Value b) {
        long same = ~a.unk() & ~b.unk() & ~(a.val() ^ b.val());
        return Value.raw(a.width(), a.val() & same | ~same, ~same);
    }

    /** True when select value {@code index} is consistent with the known bits of {@code sel}. */
    static boolean candidate(Value sel, long index) {
        long known = ~sel.unk();
        return ((index ^ sel.val()) & known & Value.mask(sel.width())) == 0;
    }

    /** True when any value has an X or Z bit. */
    static boolean anyUnknown(Value... vs) {
        for (Value v : vs) if (!v.isFullyKnown()) return true;
        return false;
    }

    /** {@code ifOne} when {@code cond} is 1, {@code ifZero} when 0, otherwise what both agree on. */
    static Value choose(Value cond, Value ifOne, Value ifZero) {
        if (cond.isOne()) return ifOne;
        if (cond.isZero()) return ifZero;
        return merge(ifOne, ifZero);
    }

    /**
     * Rising-edge test with the same rules as {@link DFlipFlop}: 1 for a clean 0-to-1 transition,
     * -1 when the clock moved to X or Z (an edge may have happened), 0 otherwise.
     */
    static int risingEdge(Value prev, Value clk) {
        if (prev.isZero() && clk.isOne()) return 1;
        return !clk.isFullyKnown() && !prev.equals(clk) ? -1 : 0;
    }

    /** Pessimistic {@code v + delta} modulo the width. */
    static Value add(Value v, long delta) {
        return v.isFullyKnown() ? Value.of(v.width(), v.val() + delta) : Value.allX(v.width());
    }
}
