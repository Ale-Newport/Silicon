package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Seven-segment display model. Input: {@code segments} (bit 0 = a ... bit 6 = g). A segment is
 * lit only when its bit is a known 1.
 */
public final class SevenSegmentDisplay extends Part {
    public SevenSegmentDisplay() { super(new int[]{7}, new int[0]); }

    /** True when segment {@code s} (0 = a ... 6 = g) is lit. */
    public boolean lit(int s) {
        if (input(0) == null) return false;
        Value v = input(0).value();
        return ((~v.unk() & v.val()) >>> s & 1) == 1;
    }

    /** Three lines of ASCII art. */
    public String render() {
        return " " + seg(0, '_') + " \n"
                + seg(5, '|') + seg(6, '_') + seg(1, '|') + "\n"
                + seg(4, '|') + seg(3, '_') + seg(2, '|');
    }

    private char seg(int s, char c) { return lit(s) ? c : ' '; }

    @Override
    public void compute(Value[] in, Value[] out) { }

    @Override
    public String typeName() { return "7SEG_DISPLAY"; }
}
