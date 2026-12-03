package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Switch-level p-channel MOSFET: like {@link Nmos} but conducts when the gate is 0. Inputs:
 * {@code gate, source}. Output: {@code drain}.
 */
public final class Pmos extends Part {
    public Pmos() { super(new int[]{1, 1}, new int[]{1}); }

    static Value conduct(Value gate, Value source, Value on) {
        if (gate.equals(on)) return source;
        if (gate.isFullyKnown()) return Value.Z;
        return source.isAllZ() ? Value.Z : Value.X;
    }

    @Override
    public void compute(Value[] in, Value[] out) { out[0] = conduct(in[0], in[1], Value.ZERO); }

    @Override
    public String typeName() { return "PMOS"; }
}
