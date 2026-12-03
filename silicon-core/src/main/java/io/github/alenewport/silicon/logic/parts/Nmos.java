package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Switch-level n-channel MOSFET, modelled as a one-way switch from source to drain. Inputs:
 * {@code gate, source}. Output: {@code drain}. Conducts (drain = source, Z included) when the gate
 * is 1; open (Z) when 0. With an unknown gate the drain is X unless the source is Z.
 */
public final class Nmos extends Part {
    public Nmos() { super(new int[]{1, 1}, new int[]{1}); }

    @Override
    public void compute(Value[] in, Value[] out) { out[0] = Pmos.conduct(in[0], in[1], Value.ONE); }

    @Override
    public String typeName() { return "NMOS"; }
}
