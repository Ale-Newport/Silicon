package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Level-sensitive SR latch. Inputs: {@code s, r}. Outputs: {@code q, qn}. While both are 1 (the
 * forbidden input) both outputs are 0, like a NOR latch, and the stored state becomes X because
 * releasing them together races.
 */
public final class SrLatch extends Part {
    private Value q = Value.ZERO;

    public SrLatch() { super(new int[]{1, 1}, new int[]{1, 1}); }

    @Override
    public boolean isSequential() { return true; }

    public Value state() { return q; }

    @Override
    public void observe(Value[] in) {
        Value s = in[0], r = in[1];
        q = Values.choose(s, Values.choose(r, Value.X, Value.ONE), Values.choose(r, Value.ZERO, q));
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value forbidden = in[0].and(in[1]);
        out[0] = Values.choose(forbidden, Value.ZERO, q);
        out[1] = Values.choose(forbidden, Value.ZERO, q.not());
    }

    @Override
    public void resetState() { q = Value.ZERO; }

    @Override
    protected Object saveState() { return q; }

    @Override
    protected void restoreState(Object s) { q = (Value) s; }

    @Override
    public String typeName() { return "SR_LATCH"; }
}
