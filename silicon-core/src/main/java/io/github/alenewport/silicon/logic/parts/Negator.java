package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/** Two's-complement negation. Input: {@code a}. Output: {@code -a}. Pessimistic on X. */
public final class Negator extends Part {
    private final int width;

    public Negator(int width) {
        super(new int[]{width}, new int[]{width});
        this.width = width;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        out[0] = in[0].isFullyKnown() ? Value.of(width, -in[0].val()) : Value.allX(width);
    }

    @Override
    public String typeName() { return "NEGATOR"; }
}
