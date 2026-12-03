package io.github.alenewport.silicon.logic;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Deterministic discrete-event simulator with transport delays and delta cycles.
 *
 * <p>Events are ordered by (time, insertion sequence), so a run is fully reproducible. At each time
 * step every pending update is applied first, then every component whose inputs changed is
 * evaluated once, in component-id order. Zero-delay outputs form the next delta cycle at the same
 * time. A step that needs more than {@link #maxDeltaCycles()} delta cycles is reported as a
 * non-converging combinational loop.
 *
 * <p>Not thread-safe: drive it from one thread (the UI runs it off the FX thread).
 */
public final class Simulator {
    /** Observer of resolved net changes. */
    @FunctionalInterface
    public interface Listener {
        void changed(long time, Net net, Value value);
    }

    private record Event(long time, long seq, Driver driver, Value value, Component timer) { }

    private final Netlist netlist;
    private final PriorityQueue<Event> queue = new PriorityQueue<>((a, b) ->
            a.time != b.time ? Long.compare(a.time, b.time) : Long.compare(a.seq, b.seq));
    private final BitSet dirty = new BitSet();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private long now;
    private long seq;
    private long eventsProcessed;
    private long evaluations;
    private int maxDeltaCycles = 10_000;

    public Simulator(Netlist netlist) {
        this.netlist = netlist;
        reset();
    }

    public Netlist netlist() { return netlist; }
    public long now() { return now; }
    public long eventsProcessed() { return eventsProcessed; }
    public long evaluations() { return evaluations; }
    public int maxDeltaCycles() { return maxDeltaCycles; }
    public boolean isIdle() { return queue.isEmpty(); }

    public void setMaxDeltaCycles(int n) {
        if (n < 1) throw new IllegalArgumentException("maxDeltaCycles must be >= 1");
        maxDeltaCycles = n;
    }

    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    /** Time of the next pending event, or -1 if none. */
    public long nextEventTime() {
        Event e = queue.peek();
        return e == null ? -1 : e.time;
    }

    /** Clears all state to Z, re-initialises every component and settles time 0. */
    public void reset() {
        queue.clear();
        dirty.clear();
        now = 0;
        seq = 0;
        for (Net n : netlist.nets()) {
            for (Driver d : n.drivers) d.value = d.scheduled = Value.allZ(n.width);
            n.value = Value.allZ(n.width);
        }
        for (Component c : netlist.components()) c.init(this);
    }

    /** Schedules {@code driver} to take {@code v} after {@code delay} time units. */
    void schedule(Driver driver, Value v, long delay) {
        if (v.width() != driver.net.width)
            throw new SimulationException(driver.owner + " drove " + v.width() + " bits onto " + driver.net.width + "-bit net " + driver.net.name);
        if (v.equals(driver.scheduled)) return;
        driver.scheduled = v;
        queue.add(new Event(now + delay, seq++, driver, v, null));
    }

    /** Requests {@link Component#onTimer} for {@code c} after {@code delay} time units. */
    public void scheduleTimer(Component c, long delay) {
        if (delay < 1) throw new IllegalArgumentException("timer delay must be >= 1");
        queue.add(new Event(now + delay, seq++, null, null, c));
    }

    /** Processes all events up to and including {@code time}, then advances the clock to it. */
    public void runUntil(long time) {
        while (!queue.isEmpty() && queue.peek().time <= time) runTimeStep();
        if (time > now) now = time;
    }

    /** Advances by {@code dt} time units. */
    public void run(long dt) { runUntil(now + dt); }

    /**
     * Processes events until the queue is empty. Use for circuits without free-running clocks.
     *
     * @throws SimulationException if more than {@code maxSteps} time steps are needed
     */
    public void settle(int maxSteps) {
        for (int i = 0; !queue.isEmpty(); i++) {
            if (i >= maxSteps) throw new SimulationException("circuit did not settle within " + maxSteps + " time steps (oscillation?)");
            runTimeStep();
        }
    }

    public void settle() { settle(1_000_000); }

    /** Processes the next time step (all delta cycles at the earliest pending time). */
    public boolean step() {
        if (queue.isEmpty()) return false;
        runTimeStep();
        return true;
    }

    private void runTimeStep() {
        long t = queue.peek().time;
        now = t;
        int deltas = 0;
        while (true) {
            while (!queue.isEmpty() && queue.peek().time == t) apply(queue.poll());
            if (dirty.isEmpty()) break;
            if (++deltas > maxDeltaCycles) throw new SimulationException(loopMessage(t));
            evaluateDirty();
            if (queue.isEmpty() || queue.peek().time != t) break;
        }
    }

    private void evaluateDirty() {
        List<Component> comps = netlist.components();
        BitSet batch = (BitSet) dirty.clone();
        dirty.clear();
        for (int i = batch.nextSetBit(0); i >= 0; i = batch.nextSetBit(i + 1)) {
            evaluations++;
            comps.get(i).evaluate(this);
        }
    }

    private void apply(Event e) {
        eventsProcessed++;
        if (e.timer != null) {
            e.timer.onTimer(this);
            return;
        }
        Driver d = e.driver;
        d.value = e.value;
        Net n = d.net;
        if (n.resolve()) {
            for (Component c : n.fanout) dirty.set(c.id);
            for (Listener l : listeners) l.changed(now, n, n.value);
        }
    }

    private String loopMessage(long t) {
        List<String> names = new ArrayList<>();
        for (int i = dirty.nextSetBit(0); i >= 0 && names.size() < 8; i = dirty.nextSetBit(i + 1))
            names.add(netlist.components().get(i).toString());
        return "combinational loop did not converge at t=" + t + " after " + maxDeltaCycles + " delta cycles; still switching: " + names;
    }

    /** Immutable copy of the complete simulation state, for time travel. */
    public record Snapshot(long now, long seq, Value[] driverValues, Value[] driverScheduled, Value[] netValues,
                           Object[] componentState, List<Object[]> pending) { }

    public Snapshot snapshot() {
        List<Driver> drivers = allDrivers();
        Value[] dv = new Value[drivers.size()], ds = new Value[drivers.size()];
        for (int i = 0; i < dv.length; i++) {
            dv[i] = drivers.get(i).value;
            ds[i] = drivers.get(i).scheduled;
        }
        List<Net> nets = netlist.nets();
        Value[] nv = new Value[nets.size()];
        for (int i = 0; i < nv.length; i++) nv[i] = nets.get(i).value;
        List<Component> comps = netlist.components();
        Object[] cs = new Object[comps.size()];
        for (int i = 0; i < cs.length; i++) cs[i] = comps.get(i).saveState();
        List<Object[]> pending = new ArrayList<>();
        for (Event e : queue) pending.add(new Object[]{e.time, e.seq, e.driver, e.value, e.timer});
        return new Snapshot(now, seq, dv, ds, nv, cs, pending);
    }

    public void restore(Snapshot s) {
        List<Driver> drivers = allDrivers();
        if (drivers.size() != s.driverValues.length) throw new IllegalArgumentException("snapshot belongs to another netlist");
        for (int i = 0; i < s.driverValues.length; i++) {
            drivers.get(i).value = s.driverValues[i];
            drivers.get(i).scheduled = s.driverScheduled[i];
        }
        List<Net> nets = netlist.nets();
        for (int i = 0; i < s.netValues.length; i++) nets.get(i).value = s.netValues[i];
        List<Component> comps = netlist.components();
        for (int i = 0; i < s.componentState.length; i++) comps.get(i).restoreState(s.componentState[i]);
        queue.clear();
        dirty.clear();
        for (Object[] p : s.pending) queue.add(new Event((long) p[0], (long) p[1], (Driver) p[2], (Value) p[3], (Component) p[4]));
        now = s.now;
        seq = s.seq;
    }

    private List<Driver> allDrivers() {
        List<Driver> out = new ArrayList<>();
        for (Component c : netlist.components()) for (Driver d : c.outputs) if (d != null) out.add(d);
        return out;
    }
}
