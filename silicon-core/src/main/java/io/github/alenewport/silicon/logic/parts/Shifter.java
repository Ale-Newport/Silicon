package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Barrel shifter. Inputs: {@code in} (n bits), {@code amount} ({@link #amountBits(int)} bits,
 * unsigned). Output: {@code out}. Amounts at or above the width shift every bit out (SRA fills with
 * the sign); rotations wrap modulo the width. Known data bits stay known when the amount is known;
 * an unknown amount makes the output X.
 */
public final class Shifter extends Part {
    public enum Kind { SHL, SHR, SRA, ROL, ROR }

    private final int width;
    private final Kind kind;

    public Shifter(int width, Kind kind) {
        super(new int[]{width, amountBits(width)}, new int[]{width});
        this.width = width;
        this.kind = kind;
    }

    /** Width of the amount input: enough bits for every shift below {@code width}. */
    public static int amountBits(int width) { return indexBits(width); }

    @Override
    public void compute(Value[] in, Value[] out) {
        out[0] = in[1].isFullyKnown() ? Arith.shift(in[0].zToX(), in[1].val(), kind) : Value.allX(width);
    }

    @Override
    public String typeName() { return kind.name(); }
}
