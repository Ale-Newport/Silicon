package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Transparent D latch: {@code q} follows {@code d} while {@code en} is 1 and holds while 0.
 * Inputs: {@code d, en}. Outputs: {@code q, qn}.
 */
public final class DLatch extends Part {
    private final int width;
    private Value q;

    public DLatch(int width) {
        super(new int[]{width, 1}, new int[]{width, width});
        this.width = width;
        this.q = Value.of(width, 0);
    }

    @Override
    public boolean isSequential() { return true; }

    public Value state() { return q; }

    @Override
    public void observe(Value[] in) { q = Values.choose(in[1], in[0].zToX(), q); }

    @Override
    public void compute(Value[] in, Value[] out) {
        out[0] = q;
        out[1] = q.not();
    }

    @Override
    public void resetState() { q = Value.of(width, 0); }

    @Override
    protected Object saveState() { return q; }

    @Override
    protected void restoreState(Object s) { q = (Value) s; }

    @Override
    public String typeName() { return "D_LATCH"; }
}
