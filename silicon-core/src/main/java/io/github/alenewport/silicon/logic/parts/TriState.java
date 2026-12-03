package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/** Tri-state buffer: inputs (data, enable). Drives data when enable=1, Z when 0, X when unknown. */
public final class TriState extends Component {
    public TriState(int width) { super(new int[]{width, 1}, new int[]{width}); }

    @Override
    protected void evaluate(Simulator sim) {
        Value en = in(1);
        int w = inputWidth(0);
        out(sim, 0, en.isOne() ? in(0).zToX() : en.isZero() ? Value.allZ(w) : Value.allX(w));
    }
}
