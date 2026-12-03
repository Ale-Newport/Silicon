package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * n-bit adder. Inputs: {@code a, b, cin} (unconnected carry-in reads 0). Outputs: {@code sum, cout}.
 * Pessimistic: any unknown input bit makes both outputs X.
 */
public final class Adder extends Part {
    private final int width;

    public Adder(int width) {
        super(new int[]{width, width, 1}, new int[]{width, 1});
        this.width = width;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value cin = connected(2) ? in[2] : Value.ZERO;
        if (Values.anyUnknown(in[0], in[1], cin)) {
            out[0] = Value.allX(width);
            out[1] = Value.X;
            return;
        }
        long a = in[0].val(), b = in[1].val(), s = a + b + cin.val();
        out[0] = Value.of(width, s);
        out[1] = Value.of(Arith.carry(a, b, s, width) == 1);
    }

    @Override
    public String typeName() { return "ADDER"; }
}
