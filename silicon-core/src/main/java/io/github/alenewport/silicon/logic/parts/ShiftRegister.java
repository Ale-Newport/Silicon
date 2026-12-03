package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * n-stage serial-in/parallel-out shift register with parallel load. Inputs: {@code clk, en, sin,
 * load, d}. Output: {@code q}. Unconnected controls default to en=1, load=0.
 *
 * <p>On a rising edge: {@code load} copies {@code d}; otherwise, when enabled, {@code q} shifts one
 * place towards the most significant bit and {@code sin} enters at bit 0. Read the serial output
 * from bit n-1 of {@code q}.
 */
public final class ShiftRegister extends ClockedPart {
    public static final int CLK = 0, EN = 1, SIN = 2, LOAD = 3, D = 4;

    private final int width;

    public ShiftRegister(int width) {
        super(new int[]{1, 1, 1, 1, width}, new int[]{width}, CLK, width);
        this.width = width;
    }

    @Override
    protected Value onEdge(Value[] in) {
        Value sin = in[SIN].zToX();
        Value shifted = width == 1 ? sin : sin.concat(q.slice(0, width - 1));
        Value en = connected(EN) ? in[EN] : Value.ONE, load = connected(LOAD) ? in[LOAD] : Value.ZERO;
        return Values.choose(load, in[D].zToX(), Values.choose(en, shifted, q));
    }

    @Override
    public void compute(Value[] in, Value[] out) { out[0] = q; }

    @Override
    public String typeName() { return "SHIFT_REGISTER"; }
}
