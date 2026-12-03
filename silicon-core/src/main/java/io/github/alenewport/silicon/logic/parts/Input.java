package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/** A user-controlled source such as a switch or button. */
public final class Input extends Component {
    private Value value;

    public Input(int width) {
        super(new int[0], new int[]{width});
        this.value = Value.of(width, 0);
        withDelay(0);
    }

    public Value value() { return value; }

    /** Changes the driven value at the current simulation time. */
    public void set(Simulator sim, Value v) {
        if (v.width() != outputWidth(0)) throw new IllegalArgumentException("input is " + outputWidth(0) + " bits");
        value = v;
        out(sim, 0, v);
    }

    public void set(Simulator sim, long bits) { set(sim, Value.of(outputWidth(0), bits)); }

    @Override
    protected void evaluate(Simulator sim) { out(sim, 0, value); }

    @Override
    protected Object saveState() { return value; }

    @Override
    protected void restoreState(Object s) { value = (Value) s; }
}
