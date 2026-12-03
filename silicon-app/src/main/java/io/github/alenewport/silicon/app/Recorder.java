package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.schematic.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Logic analyzer storage: the value history of watched signals, fed by simulator listener events on
 * the simulation thread and read by the timing diagram on the FX thread. Each signal keeps a bounded
 * ring of transitions, so long runs drop the oldest history instead of growing without limit.
 */
final class Recorder {
    static final int CAPACITY = 20_000;

    /** A watched point on a sheet instance: a wire or a part pin at {@code at}. */
    record Watch(String label, String path, Point at) { }

    /** An immutable slice of one signal's history for drawing. */
    record Series(String label, int width, boolean connected, long[] times, Value[] values, int count) {
        /** Value at time {@code t}, or null before the first sample. */
        Value at(long t) {
            int lo = 0, hi = count - 1, found = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (times[mid] <= t) {
                    found = mid;
                    lo = mid + 1;
                } else hi = mid - 1;
            }
            return found < 0 ? null : values[found];
        }

        /**
         * The last sample index {@code j >= k} such that samples {@code k..j} (the first drawn from time
         * {@code a}) all end less than a pixel after {@code a}; returns {@code k} unless the trace is
         * denser than the zoom, in which case {@code k..j} are drawn as one busy bar.
         */
        int lastInPixel(int k, double a, double tEnd, double pxPerUnit) {
            int j = k;
            while (j + 1 < count && times[j + 1] < tEnd && (Math.min(j + 2 < count ? times[j + 2] : tEnd, tEnd) - a) * pxPerUnit < 1) j++;
            return j;
        }
    }

    private static final class Trace {
        final Watch watch;
        Net net;
        final long[] times = new long[CAPACITY];
        final Value[] values = new Value[CAPACITY];
        int start, size;

        Trace(Watch watch) { this.watch = watch; }

        long time(int k) { return times[(start + k) % CAPACITY]; }
        Value value(int k) { return values[(start + k) % CAPACITY]; }

        void add(long t, Value v) {
            if (size > 0) {
                int last = (start + size - 1) % CAPACITY;
                if (values[last].equals(v)) return;
                if (times[last] == t) {
                    values[last] = v;
                    return;
                }
            }
            if (size == CAPACITY) {
                start = (start + 1) % CAPACITY;
                size--;
            }
            int i = (start + size) % CAPACITY;
            times[i] = t;
            values[i] = v;
            size++;
        }

        void clear() {
            start = 0;
            size = 0;
        }

        /** Index of the last sample at or before {@code t}, or 0. */
        int floor(long t) {
            int lo = 0, hi = size - 1, found = 0;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (time(mid) <= t) {
                    found = mid;
                    lo = mid + 1;
                } else hi = mid - 1;
            }
            return found;
        }
    }

    private final List<Trace> traces = new ArrayList<>();
    private final Map<Net, List<Trace>> byNet = new HashMap<>();
    private volatile long modCount;

    long modCount() { return modCount; }

    synchronized int size() { return traces.size(); }

    synchronized List<Watch> watches() { return traces.stream().map(t -> t.watch).toList(); }

    /** Starts watching; {@code net} may be null when the point is not connected to anything. */
    synchronized void add(Watch w, Net net, long now) {
        for (Trace t : traces) if (t.watch.path().equals(w.path()) && t.watch.at().equals(w.at())) return;
        Trace t = new Trace(w);
        traces.add(t);
        attach(t, net, now);
        modCount++;
    }

    synchronized void remove(int index) {
        if (index < 0 || index >= traces.size()) return;
        Trace t = traces.remove(index);
        if (t.net != null) byNet.get(t.net).remove(t);
        modCount++;
    }

    synchronized void removeAll() {
        traces.clear();
        byNet.clear();
        modCount++;
    }

    /** After re-elaboration: drops all history and re-resolves every watch against the new netlist. */
    synchronized void rebind(Function<Watch, Net> resolver, long now) {
        byNet.clear();
        for (Trace t : traces) {
            t.clear();
            attach(t, resolver.apply(t.watch), now);
        }
        modCount++;
    }

    /** After a simulator reset: drops history but keeps the bindings. */
    synchronized void restart(long now) {
        for (Trace t : traces) {
            t.clear();
            if (t.net != null) t.add(now, t.net.value());
        }
        modCount++;
    }

    private void attach(Trace t, Net net, long now) {
        t.net = net;
        if (net == null) return;
        byNet.computeIfAbsent(net, k -> new ArrayList<>()).add(t);
        t.add(now, net.value());
    }

    /** Simulator listener: called on the simulation thread for every resolved net change. */
    synchronized void record(long time, Net net, Value value) {
        List<Trace> ts = byNet.get(net);
        if (ts == null) return;
        for (Trace t : ts) t.add(time, value);
        modCount++;
    }

    /** Copies of every signal's samples in {@code [t0, t1]}, plus the sample in effect at {@code t0}. */
    List<Series> snapshot(long t0, long t1) { return snapshot(t0, t1, 0, Integer.MAX_VALUE); }

    /** As {@link #snapshot(long, long)}, but signals outside rows {@code [fromRow, toRow)} come back without samples. */
    synchronized List<Series> snapshot(long t0, long t1, int fromRow, int toRow) {
        List<Series> out = new ArrayList<>(traces.size());
        for (int r = 0; r < traces.size(); r++) {
            Trace t = traces.get(r);
            String label = t.watch.label() != null ? t.watch.label() : t.net != null ? t.net.name() : "?";
            int width = t.net != null ? t.net.width() : 1;
            if (t.size == 0 || r < fromRow || r >= toRow) {
                out.add(new Series(label, width, t.net != null, new long[0], new Value[0], 0));
                continue;
            }
            int from = t.floor(t0), to = from;
            while (to < t.size && t.time(to) <= t1) to++;
            int n = Math.max(1, to - from);
            long[] times = new long[n];
            Value[] values = new Value[n];
            for (int k = 0; k < n; k++) {
                times[k] = t.time(from + k);
                values[k] = t.value(from + k);
            }
            out.add(new Series(label, width, t.net != null, times, values, n));
        }
        return out;
    }
}
