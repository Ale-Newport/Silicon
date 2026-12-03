package io.github.alenewport.silicon.logic.analysis;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Logic-analyzer style history of watched nets: every resolved change, including zero-width glitches
 * between delta cycles, kept in a bounded ring buffer per net (oldest samples are dropped first).
 * Reads are synchronized so a UI thread may poll while the simulation thread records.
 */
public final class SignalRecorder implements Simulator.Listener, AutoCloseable {
    public record Sample(long time, Value value) { }

    private static final class Ring {
        final long[] times;
        final Value[] values;
        int start, size;
        long dropped;

        Ring(int capacity) {
            times = new long[capacity];
            values = new Value[capacity];
        }

        void add(long t, Value v) {
            int i = (start + size) % times.length;
            if (size == times.length) {
                start = (start + 1) % times.length;
                dropped++;
            } else size++;
            times[i] = t;
            values[i] = v;
        }
    }

    private final Simulator sim;
    private final Map<Net, Ring> rings = new IdentityHashMap<>();

    /** Starts listening to {@code sim}; call {@link #close()} to stop. */
    public SignalRecorder(Simulator sim) {
        this.sim = sim;
        sim.addListener(this);
    }

    /** Records {@code net}, starting with its current value, keeping at most {@code capacity} samples. */
    public synchronized void watch(Net net, int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity must be >= 1");
        if (sim.netlist().nets().stream().noneMatch(n -> n == net)) throw new IllegalArgumentException("net " + net.name() + " is not in the simulated netlist");
        Ring r = new Ring(capacity);
        r.add(sim.now(), net.value());
        rings.put(net, r);
    }

    public synchronized void unwatch(Net net) { rings.remove(net); }

    @Override
    public synchronized void changed(long time, Net net, Value value) {
        Ring r = rings.get(net);
        if (r != null) r.add(time, value);
    }

    /** Samples of {@code net}, oldest first. */
    public synchronized List<Sample> history(Net net) {
        Ring r = rings.get(net);
        if (r == null) throw new IllegalArgumentException("net " + net.name() + " is not watched");
        List<Sample> out = new ArrayList<>(r.size);
        for (int i = 0; i < r.size; i++) {
            int k = (r.start + i) % r.times.length;
            out.add(new Sample(r.times[k], r.values[k]));
        }
        return out;
    }

    /** Samples of {@code net} discarded because its buffer was full. */
    public synchronized long dropped(Net net) {
        Ring r = rings.get(net);
        return r == null ? 0 : r.dropped;
    }

    @Override
    public void close() { sim.removeListener(this); }
}
