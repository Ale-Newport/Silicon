package io.github.alenewport.silicon.logic.parts;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Value;
import java.math.BigInteger;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class AluTest {
    /** Reference model written independently with BigInteger and Java operators. */
    private static long[] reference(Alu.Op op, int w, long a, long b) {
        long m = Value.mask(w);
        a &= m;
        b &= m;
        BigInteger ua = new BigInteger(Long.toUnsignedString(a)), ub = new BigInteger(Long.toUnsignedString(b));
        long sa = a << (64 - w) >> (64 - w), sb = b << (64 - w) >> (64 - w);
        BigInteger ssa = BigInteger.valueOf(sa), ssb = BigInteger.valueOf(sb);
        BigInteger min = BigInteger.ONE.shiftLeft(w - 1).negate(), max = BigInteger.ONE.shiftLeft(w - 1).subtract(BigInteger.ONE);
        long amt = b & (Shifter.amountBits(w) == 64 ? -1 : (1L << Shifter.amountBits(w)) - 1);
        long r, c = 0, v = 0;
        switch (op) {
            case ADD -> {
                r = a + b;
                c = ua.add(ub).testBit(w) ? 1 : 0;
                BigInteger s = ssa.add(ssb);
                v = s.compareTo(min) < 0 || s.compareTo(max) > 0 ? 1 : 0;
            }
            case SUB -> {
                r = a - b;
                c = ua.compareTo(ub) < 0 ? 1 : 0;
                BigInteger d = ssa.subtract(ssb);
                v = d.compareTo(min) < 0 || d.compareTo(max) > 0 ? 1 : 0;
            }
            case AND -> r = a & b;
            case OR -> r = a | b;
            case XOR -> r = a ^ b;
            case NOR -> r = ~(a | b);
            case NOT -> r = ~a;
            case SLT -> r = sa < sb ? 1 : 0;
            case SLTU -> r = Long.compareUnsigned(a, b) < 0 ? 1 : 0;
            case SHL -> r = amt >= w ? 0 : a << amt;
            case SHR -> r = amt >= w ? 0 : a >>> amt;
            case SRA -> r = sa >> Math.min(amt, 63);
            case PASS -> r = a;
            default -> throw new AssertionError();
        }
        r &= m;
        return new long[]{r, r == 0 ? 1 : 0, r >>> (w - 1) & 1, c, v};
    }

    private static void check(PartBench bench, Alu.Op op, int w, long a, long b) {
        Value[] out = bench.apply(Value.of(w, a), Value.of(w, b), Value.of(4, op.ordinal()));
        long[] want = reference(op, w, a, b);
        for (int i = 0; i < 5; i++) assertEquals(want[i], out[i].asLong(), op + " w=" + w + " a=" + a + " b=" + b + " output " + i);
    }

    @Test
    void exhaustiveFourBit() {
        PartBench bench = new PartBench(new Alu(4));
        for (Alu.Op op : Alu.Op.values())
            for (int a = 0; a < 16; a++)
                for (int b = 0; b < 16; b++) check(bench, op, 4, a, b);
    }

    @Test
    void exhaustiveOneBit() {
        PartBench bench = new PartBench(new Alu(1));
        for (Alu.Op op : Alu.Op.values())
            for (int a = 0; a < 2; a++)
                for (int b = 0; b < 2; b++) check(bench, op, 1, a, b);
    }

    @Property(tries = 200)
    void randomWidths(@ForAll @IntRange(min = 1, max = 64) int w, @ForAll long a, @ForAll long b) {
        PartBench bench = new PartBench(new Alu(w));
        for (Alu.Op op : Alu.Op.values()) check(bench, op, w, a, b);
    }

    @Test
    void unknownInputs() {
        PartBench bench = new PartBench(new Alu(4));
        Value[] r = bench.apply("1X00", "0110", "0010"); // AND
        assertEquals("0X00", r[0].toBinaryString());
        assertEquals("X", r[1].toBinaryString());
        assertEquals("0", r[2].toBinaryString());
        r = bench.apply("1X00", "0110", "0011"); // OR keeps the known 1s
        assertEquals("1110", r[0].toBinaryString());
        assertEquals("0", r[1].toBinaryString(), "a known 1 bit means not zero");
        r = bench.apply("1X00", "0110", "0000"); // ADD is pessimistic
        assertEquals("XXXX", r[0].toBinaryString());
        assertEquals("X", r[3].toBinaryString());
        r = bench.apply("0011", "0001", "X000");
        assertEquals("XXXX", r[0].toBinaryString(), "unknown op");
        r = bench.apply("0011", "0001", "1101");
        assertEquals("XXXX", r[0].toBinaryString(), "undefined op code");
        r = bench.apply("1X01", "0001", "1001"); // SHL by 1 keeps known bits
        assertEquals("X010", r[0].toBinaryString());
    }
}
