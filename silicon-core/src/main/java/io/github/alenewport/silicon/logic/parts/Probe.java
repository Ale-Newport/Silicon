package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/** Observes a net: LEDs, output pins and probes. Has no outputs. */
public final class Probe extends Component {
    public Probe(int width) { super(new int[]{width}, new int[0]); }

    public Value value() { return in(0); }

    @Override
    protected void evaluate(Simulator sim) { }
}
