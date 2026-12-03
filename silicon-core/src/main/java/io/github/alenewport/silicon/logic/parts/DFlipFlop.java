package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/**
 * Edge-triggered D register. Inputs: D, CLK, EN, RST (asynchronous, active high). Output: Q.
 * An unconnected EN means always enabled; an unconnected RST means never reset. Only a clean
 * 0-to-1 (or 1-to-0 when {@code fallingEdge}) transition is an edge; an X clock makes Q unknown.
 */
public final class DFlipFlop extends Component {
    private final boolean fallingEdge;
    private final Value resetValue;
    private Value lastClk = Value.Z;
    private Value q;

    public DFlipFlop(int width, boolean fallingEdge, long resetValue) {
        super(new int[]{width, 1, 1, 1}, new int[]{width});
        this.fallingEdge = fallingEdge;
        this.resetValue = Value.of(width, resetValue);
        this.q = Value.of(width, 0);
    }

    public DFlipFlop(int width) { this(width, false, 0); }

    @Override
    public boolean isSequential() { return true; }

    public Value q() { return q; }

    public boolean fallingEdge() { return fallingEdge; }

    public Value resetValue() { return resetValue; }

    @Override
    protected void init(Simulator sim) {
        q = Value.of(inputWidth(0), 0);
        lastClk = in(1);
        out(sim, 0, q);
    }

    @Override
    protected void evaluate(Simulator sim) {
        Value clk = in(1);
        Value prev = lastClk;
        lastClk = clk;
        if (input(3) != null) {
            Value rst = in(3);
            if (rst.isOne()) { set(sim, resetValue); return; }
            if (!rst.isZero()) { set(sim, Value.allX(q.width())); return; }
        }
        Value from = fallingEdge ? Value.ONE : Value.ZERO, to = fallingEdge ? Value.ZERO : Value.ONE;
        boolean edge = prev.equals(from) && clk.equals(to);
        boolean maybeEdge = !edge && !clk.isFullyKnown() && !prev.equals(clk);
        boolean enabled = input(2) == null || in(2).isOne();
        boolean enUnknown = input(2) != null && !in(2).isFullyKnown();
        if (edge && enabled) set(sim, in(0).zToX());
        else if ((edge && enUnknown) || maybeEdge) set(sim, Value.allX(q.width()));
    }

    private void set(Simulator sim, Value v) {
        q = v;
        out(sim, 0, v);
    }

    @Override
    protected Object saveState() { return new Value[]{q, lastClk}; }

    @Override
    protected void restoreState(Object s) {
        Value[] a = (Value[]) s;
        q = a[0];
        lastClk = a[1];
    }

    @Override
    public String typeName() { return "DFF"; }
}
