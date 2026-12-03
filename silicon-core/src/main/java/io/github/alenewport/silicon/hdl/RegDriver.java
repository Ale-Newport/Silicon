package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Driver;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/**
 * Holds a Verilog variable and drives its net.
 *
 * <p>Every write is scheduled on the net with delta delay. A blocking write also updates the
 * procedural value at once, so later statements see it; a non-blocking write only schedules, and
 * the procedural value follows when the update lands (this component listens to its own net and,
 * having a lower id than every process, resynchronises before any process runs in that delta).
 * Hence all processes woken by one clock edge sample pre-edge values: the NBA region becomes the
 * next delta cycle.
 */
final class RegDriver extends Component {
    private final Value initial;
    private Driver self;
    private Value cur;
    /** Value the net will have once every scheduled write has landed. */
    private Value sched;

    RegDriver(int width, Value initial) {
        super(new int[]{width}, new int[]{width});
        this.initial = initial;
        this.cur = this.sched = initial;
        withDelay(0);
    }

    Value current() { return cur; }

    @Override
    public boolean isSequential() { return true; }

    @Override
    protected void init(Simulator sim) {
        if (self == null) for (Driver d : output(0).drivers()) if (d.owner() == this) self = d;
        cur = sched = initial;
        out(sim, 0, initial);
    }

    @Override
    protected void evaluate(Simulator sim) { cur = self.value(); }

    /** Writes bits [lo, lo + v.width) of the variable. */
    void write(Simulator sim, int lo, Value v, boolean blocking) {
        Value base = blocking ? cur : sched;
        Value next = v.width() == base.width() ? v : Ops.insert(base, lo, v);
        if (blocking) cur = next;
        sched = next;
        out(sim, 0, next);
    }

    @Override
    protected Object saveState() { return new Value[]{cur, sched}; }

    @Override
    protected void restoreState(Object s) {
        Value[] a = (Value[]) s;
        cur = a[0];
        sched = a[1];
    }

    @Override
    public String typeName() { return "reg"; }
}
