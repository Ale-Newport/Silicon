package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.logic.Value;

/** Verilog operator semantics on four-state {@link Value}s (IEEE 1364 clause 5). */
final class Ops {
    private Ops() { }

    /** Zero- or sign-extends (or truncates) {@code v} to {@code w} bits; an X/Z sign bit extends as X/Z. */
    static Value ext(Value v, int w, boolean signed) {
        int vw = v.width();
        if (vw >= w || !signed) return vw == w ? v : v.resize(w);
        long hi = ~Value.mask(vw);
        long sv = v.val() >>> (vw - 1) & 1, su = v.unk() >>> (vw - 1) & 1;
        return Value.raw(w, v.val() | (sv != 0 ? hi : 0), v.unk() | (su != 0 ? hi : 0));
    }

    static long sx(long bits, int w) {
        int s = 64 - w;
        return bits << s >> s;
    }

    /** Truth value of a condition: 1 if any bit is 1, 0 if all are 0, otherwise X. */
    static Value truth(Value v) { return v.reduceOr(); }

    static boolean isTrue(Value v) { return v.reduceOr().isOne(); }

    static Value arith(String op, Value a, Value b, boolean signed) {
        int w = a.width();
        if (!a.isFullyKnown() || !b.isFullyKnown()) return Value.allX(w);
        long x = a.val(), y = b.val();
        return switch (op) {
            case "+" -> Value.of(w, x + y);
            case "-" -> Value.of(w, x - y);
            case "*" -> Value.of(w, x * y);
            case "/", "%" -> {
                if (y == 0) yield Value.allX(w);
                if (signed) {
                    long sx = sx(x, w), sy = sx(y, w);
                    yield Value.of(w, op.equals("/") ? sx / sy : sx % sy);
                }
                yield Value.of(w, op.equals("/") ? Long.divideUnsigned(x, y) : Long.remainderUnsigned(x, y));
            }
            default -> throw new IllegalArgumentException(op);
        };
    }

    static Value bitwise(String op, Value a, Value b) {
        return switch (op) {
            case "&" -> a.and(b);
            case "|" -> a.or(b);
            case "^" -> a.xor(b);
            case "~^", "^~" -> a.xor(b).not();
            default -> throw new IllegalArgumentException(op);
        };
    }

    static Value shift(String op, Value a, Value amount, boolean signed) {
        int w = a.width();
        if (!amount.isFullyKnown()) return Value.allX(w);
        long n = amount.val();
        boolean big = n < 0 || n >= w;
        int k = big ? 63 : (int) n;
        return switch (op) {
            case "<<", "<<<" -> big ? Value.of(w, 0) : Value.raw(w, a.val() << k, a.unk() << k);
            case ">>" -> big ? Value.of(w, 0) : Value.raw(w, a.val() >>> k, a.unk() >>> k);
            case ">>>" -> {
                if (!signed) yield big ? Value.of(w, 0) : Value.raw(w, a.val() >>> k, a.unk() >>> k);
                yield Value.raw(w, sx(a.val(), w) >> Math.min(k, 63), sx(a.unk(), w) >> Math.min(k, 63));
            }
            default -> throw new IllegalArgumentException(op);
        };
    }

    /** Relational and equality operators on equal-width operands; 1-bit result. */
    static Value compare(String op, Value a, Value b, boolean signed) {
        switch (op) {
            case "===" -> { return Value.of(a.equals(b)); }
            case "!==" -> { return Value.of(!a.equals(b)); }
            case "==", "!=" -> {
                long known = ~a.unk() & ~b.unk() & Value.mask(a.width());
                if (((a.val() ^ b.val()) & known) != 0) return Value.of(op.equals("!="));
                if (!a.isFullyKnown() || !b.isFullyKnown()) return Value.X;
                return Value.of(op.equals("=="));
            }
            default -> { }
        }
        if (!a.isFullyKnown() || !b.isFullyKnown()) return Value.X;
        int c = signed ? Long.compare(sx(a.val(), a.width()), sx(b.val(), b.width())) : Long.compareUnsigned(a.val(), b.val());
        return Value.of(switch (op) {
            case "<" -> c < 0;
            case "<=" -> c <= 0;
            case ">" -> c > 0;
            case ">=" -> c >= 0;
            default -> throw new IllegalArgumentException(op);
        });
    }

    static Value logical(String op, Value a, Value b) {
        Value x = truth(a), y = truth(b);
        if (op.equals("&&")) {
            if (x.isZero() || y.isZero()) return Value.ZERO;
            return x.isOne() && y.isOne() ? Value.ONE : Value.X;
        }
        if (x.isOne() || y.isOne()) return Value.ONE;
        return x.isZero() && y.isZero() ? Value.ZERO : Value.X;
    }

    static Value unary(String op, Value a) {
        return switch (op) {
            case "+" -> a;
            case "-" -> a.isFullyKnown() ? Value.of(a.width(), -a.val()) : Value.allX(a.width());
            case "~" -> a.not();
            case "!" -> truth(a).not();
            case "&" -> a.reduceAnd();
            case "~&" -> a.reduceAnd().not();
            case "|" -> a.reduceOr();
            case "~|" -> a.reduceOr().not();
            case "^" -> a.reduceXor();
            case "~^", "^~" -> a.reduceXor().not();
            default -> throw new IllegalArgumentException(op);
        };
    }

    /** {@code c ? t : f} where the condition is unknown: equal known bits survive, the rest are X. */
    static Value merge(Value t, Value f) {
        long same = ~t.unk() & ~f.unk() & ~(t.val() ^ f.val());
        return Value.raw(t.width(), t.val() | ~same, ~same);
    }

    /** Replaces bits [lo, lo+v.width) of {@code base} with {@code v}. */
    static Value insert(Value base, int lo, Value v) {
        long m = Value.mask(v.width()) << lo;
        return Value.raw(base.width(), base.val() & ~m | v.val() << lo & m, base.unk() & ~m | v.unk() << lo & m);
    }

    /** Case-item match: {@code kind} is case (exact), casez (Z is don't-care) or casex (X and Z are). */
    static boolean caseMatch(String kind, Value a, Value b) {
        long care = Value.mask(a.width());
        if (kind.equals("casez")) care &= ~(a.unk() & ~a.val()) & ~(b.unk() & ~b.val());
        else if (kind.equals("casex")) care &= ~a.unk() & ~b.unk();
        return ((a.val() ^ b.val()) & care) == 0 && ((a.unk() ^ b.unk()) & care) == 0;
    }
}
