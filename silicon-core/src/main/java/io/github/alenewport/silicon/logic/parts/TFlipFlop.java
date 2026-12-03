package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/** Rising-edge toggle flip-flop. Inputs: {@code t, clk}. Outputs: {@code q, qn}. */
public final class TFlipFlop extends ClockedPart {
    public TFlipFlop() { super(new int[]{1, 1}, new int[]{1, 1}, 1, 1); }

    @Override
    protected Value onEdge(Value[] in) { return Values.choose(in[0], q.not(), q); }

    @Override
    public void compute(Value[] in, Value[] out) {
        out[0] = q;
        out[1] = q.not();
    }

    @Override
    public String typeName() { return "TFF"; }
}
