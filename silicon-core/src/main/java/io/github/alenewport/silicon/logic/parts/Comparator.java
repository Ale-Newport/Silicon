package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Magnitude comparator. Inputs: {@code a, b}. Outputs: {@code eq, lt, gt} ({@code a} relative to
 * {@code b}). With unknown bits, {@code eq} is still 0 when some known bits differ; {@code lt} and
 * {@code gt} become X.
 */
public final class Comparator extends Part {
    private final int width;
    private final boolean signed;

    public Comparator(int width, boolean signed) {
        super(new int[]{width, width}, new int[]{1, 1, 1});
        this.width = width;
        this.signed = signed;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value a = in[0], b = in[1];
        if (Values.anyUnknown(a, b)) {
            boolean differ = ((a.val() ^ b.val()) & ~a.unk() & ~b.unk()) != 0;
            out[0] = differ ? Value.ZERO : Value.X;
            out[1] = out[2] = Value.X;
            return;
        }
        int c = signed ? Long.compare(Arith.signExtend(a.val(), width), Arith.signExtend(b.val(), width))
                : Long.compareUnsigned(a.val(), b.val());
        out[0] = Value.of(c == 0);
        out[1] = Value.of(c < 0);
        out[2] = Value.of(c > 0);
    }

    @Override
    public String typeName() { return "COMPARATOR"; }
}
