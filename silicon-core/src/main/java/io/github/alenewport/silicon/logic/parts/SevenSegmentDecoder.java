package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Hex digit to seven-segment pattern. Input: {@code digit} (4 bits). Output: {@code segments}
 * (7 bits, bit 0 = segment a ... bit 6 = segment g, 1 = lit). Unknown input bits light only the
 * segments common to every digit they could be.
 */
public final class SevenSegmentDecoder extends Part {
    static final int[] PATTERNS = {0x3F, 0x06, 0x5B, 0x4F, 0x66, 0x6D, 0x7D, 0x07, 0x7F, 0x6F, 0x77, 0x7C, 0x39, 0x5E, 0x79, 0x71};

    public SevenSegmentDecoder() { super(new int[]{4}, new int[]{7}); }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value r = null;
        for (int d = 0; d < 16; d++) {
            if (!Values.candidate(in[0], d)) continue;
            Value p = Value.of(7, PATTERNS[d]);
            r = r == null ? p : Values.merge(r, p);
        }
        out[0] = r;
    }

    @Override
    public String typeName() { return "7SEG_DECODER"; }
}
