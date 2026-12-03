package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;

/** Non-inverting buffer; turns Z into X like a real input stage. */
public final class Buffer extends Component {
    public Buffer(int width) { super(new int[]{width}, new int[]{width}); }

    @Override
    protected void evaluate(Simulator sim) { out(sim, 0, in(0).zToX()); }
}
