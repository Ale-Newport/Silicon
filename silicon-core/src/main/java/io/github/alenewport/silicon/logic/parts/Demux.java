package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Demultiplexer. Inputs: {@code d}, {@code sel} (n bits). Outputs: {@code y0 .. y(2^n-1)}; the
 * selected output carries {@code d}, the others are 0. Outputs a partly unknown select could pick
 * are X wherever {@code d} is not 0.
 */
public final class Demux extends Part {
    private final int width;

    public Demux(int selBits, int width) {
        super(new int[]{width, checkSelectBits(selBits)}, widths(1 << selBits, width));
        this.width = width;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value d = in[0].zToX(), sel = in[1], zero = Value.of(width, 0);
        boolean exact = sel.isFullyKnown();
        for (int i = 0; i < out.length; i++)
            out[i] = !Values.candidate(sel, i) ? zero : exact ? d : Values.merge(d, zero);
    }

    @Override
    public String typeName() { return "DEMUX"; }
}
