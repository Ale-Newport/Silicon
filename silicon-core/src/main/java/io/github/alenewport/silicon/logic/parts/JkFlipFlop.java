package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/** Rising-edge JK flip-flop. Inputs: {@code j, k, clk}. Outputs: {@code q, qn}. */
public final class JkFlipFlop extends ClockedPart {
    public JkFlipFlop() { super(new int[]{1, 1, 1}, new int[]{1, 1}, 2, 1); }

    @Override
    protected Value onEdge(Value[] in) {
        Value j = in[0], k = in[1];
        return Values.choose(j, Values.choose(k, q.not(), Value.ONE), Values.choose(k, Value.ZERO, q));
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        out[0] = q;
        out[1] = q.not();
    }

    @Override
    public String typeName() { return "JKFF"; }
}
