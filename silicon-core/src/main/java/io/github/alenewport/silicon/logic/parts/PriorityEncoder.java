package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Priority encoder. Inputs: {@code i0 .. i(2^n-1)}, one bit each (unconnected inputs read 0).
 * Outputs: {@code index} (n bits) of the highest input that is 1, and {@code valid}. With no input
 * set, index is 0 and valid is 0. Unknown inputs make the result as uncertain as they must.
 */
public final class PriorityEncoder extends Part {
    private final int selBits;

    public PriorityEncoder(int selBits) {
        super(widths(1 << checkSelectBits(selBits), 1), new int[]{selBits, 1});
        this.selBits = selBits;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value index = null;
        boolean certain = false;
        for (int i = in.length - 1; i >= 0 && !certain; i--) {
            Value b = connected(i) ? in[i] : Value.ZERO;
            if (b.isZero()) continue;
            certain = b.isOne();
            Value v = Value.of(selBits, i);
            index = index == null ? v : Values.merge(index, v);
        }
        Value none = Value.of(selBits, 0);
        if (index == null) {
            out[0] = none;
            out[1] = Value.ZERO;
        } else {
            out[0] = certain ? index : Values.merge(index, none);
            out[1] = certain ? Value.ONE : Value.X;
        }
    }

    @Override
    public String typeName() { return "ENCODER"; }
}
