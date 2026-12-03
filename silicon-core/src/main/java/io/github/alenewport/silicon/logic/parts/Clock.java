package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/** Free-running square-wave clock. Starts low; first rising edge at {@code halfPeriod}. */
public final class Clock extends Component {
    private final int halfPeriod;
    private boolean high;

    public Clock(int halfPeriod) {
        super(new int[0], new int[]{1});
        if (halfPeriod < 1) throw new IllegalArgumentException("halfPeriod must be >= 1");
        this.halfPeriod = halfPeriod;
        withDelay(0);
    }

    public int halfPeriod() { return halfPeriod; }

    @Override
    protected void init(Simulator sim) {
        high = false;
        out(sim, 0, Value.ZERO);
        sim.scheduleTimer(this, halfPeriod);
    }

    @Override
    protected void evaluate(Simulator sim) { }

    @Override
    protected void onTimer(Simulator sim) {
        high = !high;
        out(sim, 0, Value.of(high));
        sim.scheduleTimer(this, halfPeriod);
    }

    @Override
    protected Object saveState() { return high; }

    @Override
    protected void restoreState(Object s) { high = (Boolean) s; }
}
