package io.github.alenewport.silicon.logic.parts;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Value;
import java.math.BigInteger;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class ArithmeticPartsTest {
    private static long m(int w) { return Value.mask(w); }

    private static long sx(long v, int w) { return v << (64 - w) >> (64 - w); }

    private static BigInteger big(long v, int w, boolean signed) {
        BigInteger b = new BigInteger(Long.toUnsignedString(v & m(w)));
        return signed && (v >>> (w - 1) & 1) == 1 ? b.subtract(BigInteger.ONE.shiftLeft(w)) : b;
    }

    @Test
    void halfAndFullAdderTruthTablesWithX() {
        String[] v = {"0", "1", "X", "Z"};
        PartBench h = new PartBench(new HalfAdder());
        PartBench f = new PartBench(new FullAdder());
        for (int a = 0; a < 2; a++)
            for (int b = 0; b < 2; b++) {
                h.apply(v[a], v[b]);
                assertEquals(String.valueOf((a + b) & 1), h.out(0));
                assertEquals(String.valueOf((a + b) >> 1), h.out(1));
                for (int c = 0; c < 2; c++) {
                    f.apply(v[a], v[b], v[c]);
                    assertEquals(String.valueOf((a + b + c) & 1), f.out(0));
                    assertEquals(String.valueOf((a + b + c) >> 1), f.out(1));
                }
            }
        h.apply("0", "X");
        assertEquals("X", h.out(0));
        assertEquals("0", h.out(1), "0 AND X is 0");
        f.apply("1", "1", "Z");
        assertEquals("X", f.out(0));
        assertEquals("1", f.out(1), "majority of two known ones");
        f.apply("0", "1", "X");
        assertEquals("X", f.out(1));
    }

    @Property(tries = 300)
    void adderMatchesJava(@ForAll @IntRange(min = 1, max = 64) int w, @ForAll long a, @ForAll long b, @ForAll boolean cin) {
        Value[] r = new PartBench(new Adder(w)).apply(Value.of(w, a), Value.of(w, b), Value.of(cin));
        BigInteger sum = big(a, w, false).add(big(b, w, false)).add(cin ? BigInteger.ONE : BigInteger.ZERO);
        assertEquals(sum.longValue() & m(w), r[0].asLong());
        assertEquals(sum.testBit(w), r[1].isOne());
    }

    @Property(tries = 300)
    void subtractorMatchesJava(@ForAll @IntRange(min = 1, max = 64) int w, @ForAll long a, @ForAll long b, @ForAll boolean bin) {
        Value[] r = new PartBench(new Subtractor(w)).apply(Value.of(w, a), Value.of(w, b), Value.of(bin));
        BigInteger d = big(a, w, false).subtract(big(b, w, false)).subtract(bin ? BigInteger.ONE : BigInteger.ZERO);
        assertEquals(d.longValue() & m(w), r[0].asLong());
        assertEquals(d.signum() < 0, r[1].isOne());
    }

    @Property(tries = 300)
    void multiplierMatchesBigInteger(@ForAll @IntRange(min = 1, max = 64) int w, @ForAll long a, @ForAll long b, @ForAll boolean signed) {
        Value[] r = new PartBench(new Multiplier(w, signed)).apply(Value.of(w, a), Value.of(w, b));
        BigInteger p = big(a, w, signed).multiply(big(b, w, signed));
        assertEquals(p.longValue() & m(w), r[0].asLong());
        assertEquals(p.shiftRight(w).longValue() & m(w), r[1].asLong());
    }

    @Property(tries = 300)
    void dividerMatchesJava(@ForAll @IntRange(min = 1, max = 64) int w, @ForAll long a, @ForAll long b, @ForAll boolean signed) {
        Value[] r = new PartBench(new Divider(w, signed)).apply(Value.of(w, a), Value.of(w, b));
        long x = a & m(w), y = b & m(w);
        if (y == 0) {
            assertEquals(m(w), r[0].asLong());
            assertEquals(x, r[1].asLong());
            assertTrue(r[2].isOne());
            return;
        }
        long q = signed ? sx(x, w) / sx(y, w) : Long.divideUnsigned(x, y);
        long rem = signed ? sx(x, w) % sx(y, w) : Long.remainderUnsigned(x, y);
        assertEquals(q & m(w), r[0].asLong());
        assertEquals(rem & m(w), r[1].asLong());
        assertTrue(r[2].isZero());
    }

    @Test
    void dividerEdgeCases() {
        PartBench s = new PartBench(new Divider(8, true));
        Value[] r = s.apply(Value.of(8, 0x80), Value.of(8, 0xFF));
        assertEquals(0x80, r[0].asLong(), "MIN / -1 = MIN");
        assertEquals(0, r[1].asLong());
        r = s.apply(Value.of(8, 7), Value.of(8, 0));
        assertEquals(0xFF, r[0].asLong());
        assertEquals(7, r[1].asLong());
        assertTrue(r[2].isOne());
        r = s.apply(Value.parse("0000000X"), Value.of(8, 0));
        assertEquals("XXXXXXXX", r[0].toBinaryString());
        assertTrue(r[2].isOne(), "the flag only depends on b");
    }

    @Property(tries = 200)
    void negatorAndComparator(@ForAll @IntRange(min = 1, max = 64) int w, @ForAll long a, @ForAll long b) {
        assertEquals(-a & m(w), new PartBench(new Negator(w)).apply(Value.of(w, a))[0].asLong());
        for (boolean signed : new boolean[]{false, true}) {
            Value[] r = new PartBench(new Comparator(w, signed)).apply(Value.of(w, a), Value.of(w, b));
            int c = signed ? Long.compare(sx(a, w), sx(b, w)) : Long.compareUnsigned(a & m(w), b & m(w));
            assertEquals(c == 0, r[0].isOne());
            assertEquals(c < 0, r[1].isOne());
            assertEquals(c > 0, r[2].isOne());
        }
    }

    @Test
    void comparatorWithUnknownBits() {
        PartBench c = new PartBench(new Comparator(4, false));
        Value[] r = c.apply("1X00", "0100");
        assertEquals("0", r[0].toBinaryString(), "known bits already differ");
        assertEquals("X", r[1].toBinaryString());
        r = c.apply("X100", "0100");
        assertEquals("X", r[0].toBinaryString());
    }

    @Property(tries = 300)
    void shifterMatchesJava(@ForAll @IntRange(min = 1, max = 64) int w, @ForAll long x, @ForAll @IntRange(min = 0, max = 127) int amount) {
        int bits = Shifter.amountBits(w);
        long amt = amount & m(bits);
        long v = x & m(w);
        for (Shifter.Kind k : Shifter.Kind.values()) {
            long got = new PartBench(new Shifter(w, k)).apply(Value.of(w, v), Value.of(bits, amt))[0].asLong();
            int r = (int) (amt % w);
            long want = switch (k) {
                case SHL -> amt >= w ? 0 : v << amt & m(w);
                case SHR -> amt >= w ? 0 : v >>> amt;
                case SRA -> sx(v, w) >> Math.min(amt, 63) & m(w);
                case ROL -> r == 0 ? v : (v << r | v >>> (w - r)) & m(w);
                case ROR -> r == 0 ? v : (v >>> r | v << (w - r)) & m(w);
            };
            assertEquals(want, got, k + " w=" + w + " amt=" + amt);
        }
    }

    @Test
    void shifterKeepsKnownBitsAndAmountBitsAreSized() {
        assertEquals(1, Shifter.amountBits(1));
        assertEquals(1, Shifter.amountBits(2));
        assertEquals(3, Shifter.amountBits(5));
        assertEquals(5, Shifter.amountBits(32));
        assertEquals(6, Shifter.amountBits(64));
        PartBench s = new PartBench(new Shifter(4, Shifter.Kind.SRA));
        assertEquals("XX10", s.apply("X10Z", "01")[0].toBinaryString(), "Z data reads as X");
        assertEquals("XXXX", s.apply("1100", "X0")[0].toBinaryString());
        PartBench rol = new PartBench(new Shifter(4, Shifter.Kind.ROL));
        assertEquals("X011", rol.apply("1X01", "01")[0].toBinaryString());
    }

    @Test
    void arithmeticIsPessimisticOnUnknownInputs() {
        Value[] r = new PartBench(new Adder(4)).apply("000X", "0000", "0");
        assertEquals("XXXX", r[0].toBinaryString());
        assertEquals("X", r[1].toBinaryString());
        r = new PartBench(new Multiplier(4, false)).apply("ZZZZ", "0000");
        assertEquals("XXXX", r[0].toBinaryString());
        assertEquals("XXXX", new PartBench(new Negator(4)).apply("1Z00")[0].toBinaryString());
    }
}
