package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Joins fields into a bus, least significant field first. Inputs: one per field. Output:
 * {@code bus}. Bits pass through unchanged, Z included.
 */
public final class Joiner extends Part {
    public Joiner(int... fields) {
        super(fields, new int[]{total(fields)});
    }

    static int total(int[] fields) {
        if (fields.length < 1) throw new IllegalArgumentException("need at least one field");
        int sum = 0;
        for (int f : fields) {
            if (f < 1 || f > Value.MAX_WIDTH) throw new IllegalArgumentException("field width must be 1.." + Value.MAX_WIDTH + ": " + f);
            sum += f;
        }
        if (sum > Value.MAX_WIDTH) throw new IllegalArgumentException("fields add up to " + sum + " bits, max " + Value.MAX_WIDTH);
        return sum;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value bus = in[0];
        for (int i = 1; i < in.length; i++) bus = bus.concat(in[i]);
        out[0] = bus;
    }

    @Override
    public String typeName() { return "JOINER"; }
}
