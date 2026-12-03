package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Zero- or sign-extends (or truncates) a value. Input: {@code in}. Output: {@code out}. Sign
 * extension replicates the top bit as it is, including X or Z.
 */
public final class BitExtender extends Part {
    private final int inWidth, outWidth;
    private final boolean signed;

    public BitExtender(int inWidth, int outWidth, boolean signed) {
        super(new int[]{inWidth}, new int[]{outWidth});
        this.inWidth = inWidth;
        this.outWidth = outWidth;
        this.signed = signed;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value v = in[0];
        if (!signed || outWidth <= inWidth) {
            out[0] = v.resize(outWidth);
            return;
        }
        long ext = Value.mask(outWidth) & ~Value.mask(inWidth);
        long val = v.val() | ((v.val() >>> (inWidth - 1) & 1) != 0 ? ext : 0);
        long unk = v.unk() | ((v.unk() >>> (inWidth - 1) & 1) != 0 ? ext : 0);
        out[0] = Value.raw(outWidth, val, unk);
    }

    @Override
    public String typeName() { return signed ? "SIGN_EXTEND" : "ZERO_EXTEND"; }
}
