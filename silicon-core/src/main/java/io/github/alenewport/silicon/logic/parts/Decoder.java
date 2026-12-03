package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Binary to one-hot decoder. Inputs: {@code sel} (n bits), {@code en} (unconnected = enabled).
 * Outputs: {@code y0 .. y(2^n-1)}, one bit each.
 */
public final class Decoder extends Part {
    public Decoder(int selBits) {
        super(new int[]{checkSelectBits(selBits), 1}, widths(1 << selBits, 1));
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value sel = in[0];
        Value en = connected(1) ? in[1].zToX() : Value.ONE;
        Value hit = sel.isFullyKnown() ? en : en.and(Value.X);
        for (int i = 0; i < out.length; i++) out[i] = Values.candidate(sel, i) ? hit : Value.ZERO;
    }

    @Override
    public String typeName() { return "DECODER"; }
}
