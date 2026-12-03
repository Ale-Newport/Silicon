package io.github.alenewport.silicon.logic;

/**
 * An immutable four-state logic vector of 1 to 64 bits.
 *
 * <p>Each bit is encoded by two planes: {@code unk} (unknown) and {@code val}:
 * <pre>
 *   unk val   meaning
 *    0   0    0
 *    0   1    1
 *    1   0    Z  (high impedance: nobody drives the bit)
 *    1   1    X  (unknown or conflicting)
 * </pre>
 * Gates treat a Z input like X. Arithmetic is pessimistic: any unknown input bit makes the whole
 * result X, matching common RTL simulators.
 */
public final class Value {
    public static final int MAX_WIDTH = 64;

    private final int width;
    private final long val;
    private final long unk;

    private static final Value[] BIT = {new Value(1, 0, 0), new Value(1, 1, 0), new Value(1, 0, 1), new Value(1, 1, 1)};
    public static final Value ZERO = BIT[0];
    public static final Value ONE = BIT[1];
    public static final Value Z = BIT[2];
    public static final Value X = BIT[3];

    private Value(int width, long val, long unk) {
        this.width = width;
        this.val = val;
        this.unk = unk;
    }

    /** Mask with the low {@code width} bits set. */
    public static long mask(int width) {
        return width >= 64 ? -1L : (1L << width) - 1;
    }

    private static Value make(int width, long val, long unk) {
        long m = mask(width);
        val &= m;
        unk &= m;
        if (width == 1) return BIT[(int) (val | unk << 1)];
        return new Value(width, val, unk);
    }

    private static int checkWidth(int width) {
        if (width < 1 || width > MAX_WIDTH) throw new IllegalArgumentException("width must be 1..64: " + width);
        return width;
    }

    public static Value of(int width, long bits) {
        return make(checkWidth(width), bits, 0);
    }

    public static Value of(boolean bit) {
        return bit ? ONE : ZERO;
    }

    public static Value allX(int width) {
        return make(checkWidth(width), -1L, -1L);
    }

    public static Value allZ(int width) {
        return make(checkWidth(width), 0, -1L);
    }

    /** Builds a value from raw planes (see class comment). */
    public static Value raw(int width, long val, long unk) {
        return make(checkWidth(width), val, unk);
    }

    /** Parses text such as {@code 10XZ} (MSB first). Underscores are ignored. */
    public static Value parse(String bits) {
        String s = bits.replace("_", "");
        checkWidth(s.length());
        long v = 0, u = 0;
        for (char c : s.toCharArray()) {
            v <<= 1;
            u <<= 1;
            switch (Character.toUpperCase(c)) {
                case '0' -> { }
                case '1' -> v |= 1;
                case 'Z' -> u |= 1;
                case 'X' -> { v |= 1; u |= 1; }
                default -> throw new IllegalArgumentException("not a logic digit: " + c);
            }
        }
        return make(s.length(), v, u);
    }

    public int width() { return width; }
    public long val() { return val; }
    public long unk() { return unk; }

    public boolean isFullyKnown() { return unk == 0; }
    public boolean hasZ() { return (unk & ~val) != 0; }
    public boolean isAllZ() { return unk == mask(width) && val == 0; }

    /** The value as an unsigned integer; throws if any bit is X or Z. */
    public long asLong() {
        if (unk != 0) throw new IllegalStateException("value has unknown bits: " + this);
        return val;
    }

    /** Sign-extended integer value; throws if any bit is unknown. */
    public long asSigned() {
        long v = asLong();
        int shift = 64 - width;
        return (v << shift) >> shift;
    }

    public boolean isOne() { return width == 1 && unk == 0 && val == 1; }
    public boolean isZero() { return unk == 0 && val == 0; }

    /** Bit {@code i} as a single-bit value. */
    public Value bit(int i) {
        return BIT[(int) ((val >>> i) & 1 | ((unk >>> i) & 1) << 1)];
    }

    /** Bits {@code [lo, lo+w)} as a new value. */
    public Value slice(int lo, int w) {
        if (lo < 0 || w < 1 || lo + w > width) throw new IllegalArgumentException("bad slice " + lo + "+" + w + " of " + width);
        return make(w, val >>> lo, unk >>> lo);
    }

    /** Concatenates {@code high} above this value. */
    public Value concat(Value high) {
        int w = checkWidth(width + high.width);
        return make(w, val | high.val << width, unk | high.unk << width);
    }

    // Gate-level logic: per-bit, Z behaves like X on inputs.
    private long known0() { return ~unk & ~val & mask(width); }
    private long known1() { return ~unk & val; }

    private static Value fromKnown(int width, long k0, long k1) {
        long x = ~(k0 | k1);
        return make(width, k1 | x, x);
    }

    public Value and(Value o) {
        sameWidth(o);
        return fromKnown(width, known0() | o.known0(), known1() & o.known1());
    }

    public Value or(Value o) {
        sameWidth(o);
        return fromKnown(width, known0() & o.known0(), known1() | o.known1());
    }

    public Value xor(Value o) {
        sameWidth(o);
        long known = ~unk & ~o.unk;
        long r = val ^ o.val;
        return fromKnown(width, known & ~r, known & r);
    }

    public Value not() {
        return fromKnown(width, known1(), known0());
    }

    /** Wired resolution of two drivers on the same net: Z yields, conflicts give X. */
    public Value resolve(Value o) {
        sameWidth(o);
        long za = unk & ~val, zb = o.unk & ~o.val;
        long bothDriven = ~za & ~zb;
        long agree = bothDriven & ~unk & ~o.unk & ~(val ^ o.val);
        long conflict = bothDriven & ~agree;
        long v = (za & o.val) | (zb & ~za & val) | (agree & val) | conflict;
        long u = (za & o.unk) | (zb & ~za & unk) | conflict;
        return make(width, v, u);
    }

    /** Reduction AND/OR/XOR to a single bit. */
    public Value reduceAnd() {
        if (known0() != 0) return ZERO;
        return unk == 0 ? ONE : X;
    }

    public Value reduceOr() {
        if (known1() != 0) return ONE;
        return unk == 0 ? ZERO : X;
    }

    public Value reduceXor() {
        return unk == 0 ? of((Long.bitCount(val) & 1) == 1) : X;
    }

    /** Converts Z bits into X (what a gate input observes). */
    public Value zToX() {
        return make(width, val | unk, unk);
    }

    /** Zero-extends or truncates to {@code w} bits. */
    public Value resize(int w) {
        return make(checkWidth(w), val, unk);
    }

    private void sameWidth(Value o) {
        if (o.width != width) throw new IllegalArgumentException("width mismatch: " + width + " vs " + o.width);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Value v && v.width == width && v.val == val && v.unk == unk;
    }

    @Override
    public int hashCode() {
        return Long.hashCode(val * 31 + unk) * 31 + width;
    }

    /** Binary text, MSB first, using 0/1/X/Z. */
    public String toBinaryString() {
        StringBuilder sb = new StringBuilder(width);
        for (int i = width - 1; i >= 0; i--) {
            long u = (unk >>> i) & 1, v = (val >>> i) & 1;
            sb.append(u == 0 ? (char) ('0' + v) : v == 0 ? 'Z' : 'X');
        }
        return sb.toString();
    }

    /** Hex text when fully known, otherwise binary. */
    @Override
    public String toString() {
        if (width == 1 || unk != 0) return toBinaryString();
        return "0x" + Long.toHexString(val);
    }
}
