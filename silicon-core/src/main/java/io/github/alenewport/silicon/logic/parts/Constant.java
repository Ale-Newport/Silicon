package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/** Drives a fixed value (also used for power and ground rails). */
public final class Constant extends Component {
    private final Value value;

    public Constant(Value value) {
        super(new int[0], new int[]{value.width()});
        this.value = value;
        withDelay(0);
    }

    public Value value() { return value; }

    @Override
    protected void evaluate(Simulator sim) { out(sim, 0, value); }
}
