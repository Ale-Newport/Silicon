package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * n-bit up/down counter that wraps around. Inputs: {@code clk, en, up, load, d, rst}. Outputs:
 * {@code q, carry}. Unconnected controls default to en=1, up=1, load=0, rst=0.
 *
 * <p>On a rising edge: {@code load} copies {@code d} (regardless of {@code en}); otherwise, when
 * enabled, the count steps up or down. {@code rst} asynchronously clears to 0. {@code carry} is 1
 * when the next enabled count will wrap: {@code en & (up ? q == max : q == 0)}.
 */
public final class Counter extends ClockedPart {
    public static final int CLK = 0, EN = 1, UP = 2, LOAD = 3, D = 4, RST = 5;

    public Counter(int width) { super(new int[]{1, 1, 1, 1, width, 1}, new int[]{width, 1}, CLK, width); }

    private Value pin(Value[] in, int i, Value dflt) { return connected(i) ? in[i] : dflt; }

    @Override
    protected Value onEdge(Value[] in) {
        Value count = Values.choose(pin(in, UP, Value.ONE), Values.add(q, 1), Values.add(q, -1));
        Value counted = Values.choose(pin(in, EN, Value.ONE), count, q);
        return Values.choose(pin(in, LOAD, Value.ZERO), in[D].zToX(), counted);
    }

    @Override
    protected Value async(Value[] in, Value state) {
        return Values.choose(pin(in, RST, Value.ZERO), Value.of(state.width(), 0), state);
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        out[0] = q;
        Value wraps = Values.choose(pin(in, UP, Value.ONE), q.reduceAnd(), q.reduceOr().not());
        out[1] = pin(in, EN, Value.ONE).zToX().and(wraps);
    }

    @Override
    public String typeName() { return "COUNTER"; }
}
