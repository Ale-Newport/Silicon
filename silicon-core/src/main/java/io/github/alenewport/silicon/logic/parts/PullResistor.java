package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Driver;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/**
 * Weak pull-up or pull-down resistor. Wire the same net to its input and its output.
 *
 * <p>The engine resolves drivers without strengths, so a resistor cannot simply drive 1: it would
 * conflict with any real driver. Instead it watches the net and drives the pulled value only on
 * bits that every other driver leaves at Z, and Z elsewhere. When another driver takes over a bit,
 * the net may read X for one delta cycle before the resistor releases it. The compiled engine
 * applies the same rule directly when it resolves the net.
 */
public final class PullResistor extends Component {
    private final boolean up;

    public PullResistor(int width, boolean up) {
        super(new int[]{width}, new int[]{width});
        this.up = up;
        withDelay(0);
    }

    public boolean pullsUp() { return up; }

    /** Its input-to-output path only fills undriven bits of the same net, so it is not feedback. */
    @Override
    public boolean isSequential() { return true; }

    @Override
    protected void init(Simulator sim) {
        if (input(0) != output(0))
            throw new SimulationException(this + " must have the same net on its input and output");
        evaluate(sim);
    }

    @Override
    protected void evaluate(Simulator sim) {
        Net n = output(0);
        if (n == null) return;
        Value others = Value.allZ(n.width());
        for (Driver d : n.drivers()) if (d.owner() != this) others = others.resolve(d.value());
        out(sim, 0, pull(others, up));
    }

    /** What a resistor contributes next to {@code others}: the pulled value where they are Z. */
    public static Value pull(Value others, boolean up) {
        long z = others.unk() & ~others.val();
        return Value.raw(others.width(), up ? z : 0, ~z);
    }

    @Override
    public String typeName() { return up ? "PULL_UP" : "PULL_DOWN"; }
}
