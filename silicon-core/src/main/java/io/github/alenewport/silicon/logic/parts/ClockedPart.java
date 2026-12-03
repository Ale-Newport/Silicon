package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Base for rising-edge parts whose state is one value {@code q} (power-on 0). On a clean edge
 * {@code q} becomes {@link #onEdge}; when the clock goes X or Z, {@code q} keeps only the bits on
 * which the old and the new state agree. Asynchronous controls are applied by {@link #async}.
 */
public abstract class ClockedPart extends Part {
    private final int clockPin;
    private final int stateWidth;
    private Value lastClk = Value.Z;
    protected Value q;

    protected ClockedPart(int[] inWidths, int[] outWidths, int clockPin, int stateWidth) {
        super(inWidths, outWidths);
        this.clockPin = clockPin;
        this.stateWidth = stateWidth;
        this.q = Value.of(stateWidth, 0);
    }

    /** Current state. */
    public final Value state() { return q; }

    @Override
    public final boolean isSequential() { return true; }

    /** Next state for an active clock edge, from the inputs and {@link #q}. */
    protected abstract Value onEdge(Value[] in);

    /** Applies asynchronous inputs to {@code state}. Default: none. */
    protected Value async(Value[] in, Value state) { return state; }

    @Override
    public void observe(Value[] in) {
        Value clk = in[clockPin], prev = lastClk;
        lastClk = clk;
        int edge = Values.risingEdge(prev, clk);
        if (edge != 0) {
            Value next = onEdge(in);
            q = edge > 0 ? next : Values.merge(q, next);
        }
        q = async(in, q);
    }

    @Override
    public void resetState() {
        q = Value.of(stateWidth, 0);
        lastClk = Value.Z;
    }

    @Override
    protected Object saveState() { return new Value[]{q, lastClk}; }

    @Override
    protected void restoreState(Object s) {
        Value[] a = (Value[]) s;
        q = a[0];
        lastClk = a[1];
    }
}
