package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Multiplexer. Inputs: {@code d0 .. d(2^n-1)}, then {@code sel} (n bits). Output: {@code y}.
 * With a partly unknown select, {@code y} keeps only the bits on which every input the select
 * could pick agrees.
 */
public final class Mux extends Part {
    private final int dataInputs;

    public Mux(int selBits, int width) {
        super(append(widths(1 << checkSelectBits(selBits), width), selBits), new int[]{width});
        this.dataInputs = 1 << selBits;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value sel = in[dataInputs];
        Value y = null;
        for (int i = 0; i < dataInputs; i++) {
            if (!Values.candidate(sel, i)) continue;
            Value d = in[i].zToX();
            y = y == null ? d : Values.merge(y, d);
        }
        out[0] = y;
    }

    @Override
    public String typeName() { return "MUX"; }
}
