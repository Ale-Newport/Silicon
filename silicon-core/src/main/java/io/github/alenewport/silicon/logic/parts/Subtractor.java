package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * n-bit subtractor computing {@code a - b - bin}. Inputs: {@code a, b, bin} (unconnected borrow-in
 * reads 0). Outputs: {@code diff, bout} (1 when the unsigned result wrapped). Pessimistic on X.
 */
public final class Subtractor extends Part {
    private final int width;

    public Subtractor(int width) {
        super(new int[]{width, width, 1}, new int[]{width, 1});
        this.width = width;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value bin = connected(2) ? in[2] : Value.ZERO;
        if (Values.anyUnknown(in[0], in[1], bin)) {
            out[0] = Value.allX(width);
            out[1] = Value.X;
            return;
        }
        long a = in[0].val(), b = in[1].val(), d = a - b - bin.val();
        out[0] = Value.of(width, d);
        out[1] = Value.of(Arith.borrow(a, b, d, width) == 1);
    }

    @Override
    public String typeName() { return "SUBTRACTOR"; }
}
