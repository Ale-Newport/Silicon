package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/** Two-valued arithmetic on raw {@code width}-bit integers, shared by the arithmetic parts and the ALU. */
final class Arith {
    private Arith() { }

    static long signExtend(long v, int width) {
        int s = 64 - width;
        return v << s >> s;
    }

    private static long msb(long v, int width) { return v >>> (width - 1) & 1; }

    /** Carry out of the top bit of {@code s = a + b (+ cin)}. */
    static long carry(long a, long b, long s, int width) { return msb(a & b | (a | b) & ~s, width); }

    /** Borrow out of the top bit of {@code d = a - b (- bin)}. */
    static long borrow(long a, long b, long d, int width) { return msb(~a & b | (~a | b) & d, width); }

    static long addOverflow(long a, long b, long s, int width) { return msb((a ^ s) & (b ^ s), width); }

    static long subOverflow(long a, long b, long d, int width) { return msb((a ^ b) & (a ^ d), width); }

    /** Bits {@code [width, 2*width)} of the full product of two {@code width}-bit operands. */
    static long productHigh(long a, long b, int width, boolean signed) {
        long x = signed ? signExtend(a, width) : a, y = signed ? signExtend(b, width) : b;
        long hi = signed ? Math.multiplyHigh(x, y) : Math.unsignedMultiplyHigh(x, y);
        if (width == 64) return hi;
        return (x * y >>> width | hi << (64 - width)) & Value.mask(width);
    }

    /**
     * Shifts each plane of {@code v}, so known bits stay known. Amounts at or above the width
     * shift everything out (sign fill for {@link Shifter.Kind#SRA}); rotations wrap modulo width.
     */
    static Value shift(Value v, long amount, Shifter.Kind kind) {
        int w = v.width();
        return Value.raw(w, shiftPlane(v.val(), w, amount, kind), shiftPlane(v.unk(), w, amount, kind));
    }

    private static long shiftPlane(long x, int w, long amount, Shifter.Kind kind) {
        long m = Value.mask(w);
        int a = (int) Math.min(amount, 64);
        return switch (kind) {
            case SHL -> a >= w ? 0 : x << a & m;
            case SHR -> a >= w ? 0 : x >>> a;
            case SRA -> signExtend(x, w) >> Math.min(a, 63) & m;
            case ROL, ROR -> {
                int r = (int) (amount % w);
                if (kind == Shifter.Kind.ROR) r = (w - r) % w;
                yield r == 0 ? x : (x << r | x >>> (w - r)) & m;
            }
        };
    }
}
