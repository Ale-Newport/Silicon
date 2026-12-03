package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * n-bit divider, truncating toward zero. Inputs: {@code a, b}. Outputs: {@code quotient, remainder,
 * divByZero}. Division by zero is defined (as in RISC-V): quotient all ones, remainder {@code a},
 * flag 1. Signed {@code MIN / -1} gives quotient MIN, remainder 0. Pessimistic on X.
 */
public final class Divider extends Part {
    private final int width;
    private final boolean signed;

    public Divider(int width, boolean signed) {
        super(new int[]{width, width}, new int[]{width, width, 1});
        this.width = width;
        this.signed = signed;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        if (Values.anyUnknown(in[0], in[1])) {
            out[0] = out[1] = Value.allX(width);
            out[2] = in[1].isFullyKnown() ? Value.of(in[1].isZero()) : Value.X;
            return;
        }
        long a = in[0].val(), b = in[1].val();
        long q, r;
        if (b == 0) {
            q = -1;
            r = a;
        } else if (signed) {
            long x = Arith.signExtend(a, width), y = Arith.signExtend(b, width);
            q = x / y;
            r = x % y;
        } else {
            q = Long.divideUnsigned(a, b);
            r = Long.remainderUnsigned(a, b);
        }
        out[0] = Value.of(width, q);
        out[1] = Value.of(width, r);
        out[2] = Value.of(b == 0);
    }

    @Override
    public String typeName() { return "DIVIDER"; }
}
