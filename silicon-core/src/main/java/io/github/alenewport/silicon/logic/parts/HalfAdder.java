package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/** One-bit half adder with gate-level X precision. Inputs: {@code a, b}. Outputs: {@code sum, carry}. */
public final class HalfAdder extends Part {
    public HalfAdder() { super(new int[]{1, 1}, new int[]{1, 1}); }

    @Override
    public void compute(Value[] in, Value[] out) {
        out[0] = in[0].xor(in[1]);
        out[1] = in[0].and(in[1]);
    }

    @Override
    public String typeName() { return "HALF_ADDER"; }
}
