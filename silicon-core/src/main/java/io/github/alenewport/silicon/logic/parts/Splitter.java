package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Splits a bus into fields, least significant field first. Input: {@code bus}. Outputs: one per
 * field. Behaves like wiring: bits pass through unchanged, Z included. Use zero delay for a
 * pure wire.
 */
public final class Splitter extends Part {
    private final int[] fields;

    public Splitter(int... fields) {
        super(new int[]{Joiner.total(fields)}, fields);
        this.fields = fields.clone();
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        int lo = 0;
        for (int i = 0; i < fields.length; i++) {
            out[i] = in[0].slice(lo, fields[i]);
            lo += fields[i];
        }
    }

    @Override
    public String typeName() { return "SPLITTER"; }
}
