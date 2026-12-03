package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.hdl.ExprCompiler.Ev;
import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/**
 * A continuous assignment (also used for port connections and gate terminals that are
 * expressions). Inputs are the nets the expression reads; each output drives one target net, with
 * Z on bits the assignment does not cover so that partial assignments resolve with other drivers.
 */
final class AssignComponent extends Component {
    private final Ev rhs;
    /** Per target slice: output index, bit position in that net, width, bit position in the rhs value. */
    private final int[][] slices;

    AssignComponent(int[] inWidths, int[] outWidths, Ev rhs, int[][] slices) {
        super(inWidths, outWidths);
        this.rhs = rhs;
        this.slices = slices;
    }

    @Override
    protected void evaluate(Simulator sim) {
        Value v = rhs.eval(sim);
        Value[] acc = new Value[outputCount()];
        for (int i = 0; i < acc.length; i++) acc[i] = Value.allZ(outputWidth(i));
        for (int[] s : slices) acc[s[0]] = Ops.insert(acc[s[0]], s[1], v.slice(s[3], s[2]));
        for (int i = 0; i < acc.length; i++) out(sim, i, acc[i]);
    }

    @Override
    public String typeName() { return "assign"; }
}
