package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * One-bit full adder with gate-level X precision (the carry is a majority vote, so two known
 * equal inputs decide it). Inputs: {@code a, b, cin}. Outputs: {@code sum, cout}.
 */
public final class FullAdder extends Part {
    public FullAdder() { super(new int[]{1, 1, 1}, new int[]{1, 1}); }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value a = in[0], b = in[1], c = in[2];
        out[0] = a.xor(b).xor(c);
        out[1] = a.and(b).or(a.and(c)).or(b.and(c));
    }

    @Override
    public String typeName() { return "FULL_ADDER"; }
}
