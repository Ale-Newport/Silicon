package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * n-bit multiplier producing the full 2n-bit product. Inputs: {@code a, b}. Outputs: {@code lo, hi}.
 * Pessimistic on X.
 */
public final class Multiplier extends Part {
    private final int width;
    private final boolean signed;

    public Multiplier(int width, boolean signed) {
        super(new int[]{width, width}, new int[]{width, width});
        this.width = width;
        this.signed = signed;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        if (Values.anyUnknown(in[0], in[1])) {
            out[0] = out[1] = Value.allX(width);
            return;
        }
        long a = in[0].val(), b = in[1].val();
        out[0] = Value.of(width, a * b);
        out[1] = Value.of(width, Arith.productHigh(a, b, width, signed));
    }

    @Override
    public String typeName() { return "MULTIPLIER"; }
}
