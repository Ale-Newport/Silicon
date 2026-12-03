package io.github.alenewport.silicon.logic;

import static org.junit.jupiter.api.Assertions.*;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class ValueTest {
    private static Value v(String s) { return Value.parse(s); }

    @Test
    void fourStateTruthTables() {
        // rows/cols in order 0,1,X,Z
        String[] in = {"0", "1", "X", "Z"};
        String[][] and = {{"0", "0", "0", "0"}, {"0", "1", "X", "X"}, {"0", "X", "X", "X"}, {"0", "X", "X", "X"}};
        String[][] or = {{"0", "1", "X", "X"}, {"1", "1", "1", "1"}, {"X", "1", "X", "X"}, {"X", "1", "X", "X"}};
        String[][] xor = {{"0", "1", "X", "X"}, {"1", "0", "X", "X"}, {"X", "X", "X", "X"}, {"X", "X", "X", "X"}};
        String[][] res = {{"0", "X", "X", "0"}, {"X", "1", "X", "1"}, {"X", "X", "X", "X"}, {"0", "1", "X", "Z"}};
        for (int a = 0; a < 4; a++)
            for (int b = 0; b < 4; b++) {
                assertEquals(and[a][b], v(in[a]).and(v(in[b])).toBinaryString(), "AND " + in[a] + in[b]);
                assertEquals(or[a][b], v(in[a]).or(v(in[b])).toBinaryString(), "OR " + in[a] + in[b]);
                assertEquals(xor[a][b], v(in[a]).xor(v(in[b])).toBinaryString(), "XOR " + in[a] + in[b]);
                assertEquals(res[a][b], v(in[a]).resolve(v(in[b])).toBinaryString(), "resolve " + in[a] + in[b]);
            }
        assertEquals("10XX", v("01XZ").not().toBinaryString());
    }

    @Test
    void vectorsSliceAndConcat() {
        Value a = v("1X0Z");
        assertEquals(4, a.width());
        assertEquals("X0", a.slice(1, 2).toBinaryString());
        assertEquals("1X0Z11", Value.of(2, 3).concat(a).toBinaryString());
        assertEquals(0xABCDL, Value.of(16, 0xABCD).asLong());
        assertEquals(-1, Value.of(8, 0xFF).asSigned());
        assertThrows(IllegalStateException.class, a::asLong);
        assertEquals(Value.of(64, -1L).asLong(), -1L);
    }

    @Property
    void deMorganHoldsForKnownValues(@ForAll long a, @ForAll long b, @ForAll @IntRange(min = 1, max = 64) int w) {
        Value x = Value.of(w, a), y = Value.of(w, b);
        assertEquals(x.and(y).not(), x.not().or(y.not()));
        assertEquals(x.xor(y).asLong(), (a ^ b) & Value.mask(w));
    }

    @Property
    void resolveIsCommutative(@ForAll long a1, @ForAll long a2, @ForAll long b1, @ForAll long b2) {
        Value x = Value.raw(64, a1, a2), y = Value.raw(64, b1, b2);
        assertEquals(x.resolve(y), y.resolve(x));
        assertEquals(x, x.resolve(Value.allZ(64)));
    }
}
