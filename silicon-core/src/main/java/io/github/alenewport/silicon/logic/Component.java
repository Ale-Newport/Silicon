package io.github.alenewport.silicon.logic;

/**
 * A simulated hardware element. Subclasses read inputs with {@link #in(int)} and schedule outputs
 * with {@link #out(Simulator, int, Value)}; the simulator calls {@link #evaluate(Simulator)} whenever
 * an input net changes.
 */
public abstract class Component {
    int id = -1;
    String name;
    int delay = 1;
    Net[] inputs;
    Driver[] outputs;
    private final int[] inWidths;
    private final int[] outWidths;

    protected Component(int[] inWidths, int[] outWidths) {
        this.inWidths = inWidths.clone();
        this.outWidths = outWidths.clone();
        this.inputs = new Net[inWidths.length];
        this.outputs = new Driver[outWidths.length];
    }

    public final String name() { return name; }
    public final int id() { return id; }
    public final int delay() { return delay; }
    public final int inputCount() { return inWidths.length; }
    public final int outputCount() { return outWidths.length; }
    public final int inputWidth(int i) { return inWidths[i]; }
    public final int outputWidth(int i) { return outWidths[i]; }
    public final Net input(int i) { return inputs[i]; }
    public final Net output(int i) { return outputs[i] == null ? null : outputs[i].net; }

    /** Sets the propagation delay in simulation time units (0 = delta delay). */
    public Component withDelay(int delay) {
        if (delay < 0) throw new IllegalArgumentException("delay must be >= 0");
        this.delay = delay;
        return this;
    }

    /** True for state-holding elements; they break combinational cycles. */
    public boolean isSequential() { return false; }

    /** Current value seen on input {@code i}; an unconnected input reads as Z. */
    protected final Value in(int i) {
        Net n = inputs[i];
        return n == null ? Value.allZ(inWidths[i]) : n.value;
    }

    /** Schedules output {@code i} to take {@code v} after this component's delay. */
    protected final void out(Simulator sim, int i, Value v) {
        Driver d = outputs[i];
        if (d != null) sim.schedule(d, v, delay);
    }

    /** Called once on reset, before any event. Default: evaluate with initial inputs. */
    protected void init(Simulator sim) { evaluate(sim); }

    /** Recomputes outputs from inputs. */
    protected abstract void evaluate(Simulator sim);

    /** Called for timers this component scheduled with {@link Simulator#scheduleTimer}. */
    protected void onTimer(Simulator sim) { }

    /** Internal state for snapshots (sequential parts override both methods). */
    protected Object saveState() { return null; }

    protected void restoreState(Object state) { }

    /** Short type label used in diagnostics and the UI. */
    public String typeName() { return getClass().getSimpleName(); }

    @Override
    public String toString() { return typeName() + " " + name; }
}
