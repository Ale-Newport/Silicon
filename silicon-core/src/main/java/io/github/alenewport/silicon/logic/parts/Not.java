package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;

/** Inverter. */
public final class Not extends Component {
    public Not(int width) { super(new int[]{width}, new int[]{width}); }
    public Not() { this(1); }

    @Override
    protected void evaluate(Simulator sim) { out(sim, 0, in(0).not()); }

    @Override
    public String typeName() { return "NOT"; }
}
