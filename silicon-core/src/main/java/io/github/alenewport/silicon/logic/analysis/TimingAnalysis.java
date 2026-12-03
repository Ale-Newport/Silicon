package io.github.alenewport.silicon.logic.analysis;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Driver;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.parts.PullResistor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Static timing analysis using each component's {@link Component#delay()} as its pin-to-pin delay
 * (the same transport delay the event simulator applies, for every input to every output).
 *
 * <p>Start points: nets driven by components without inputs (inputs, constants, clocks; arrival =
 * their delay), by sequential parts (arrival = their delay, i.e. clock-to-output) and undriven nets
 * (arrival 0). A combinational output arrives at the latest input arrival plus the component's
 * delay; a net with several drivers takes the latest. End points: nets read by sequential parts or
 * by output-less parts (probes, LEDs) and nets nobody reads. There is no setup/hold time, no
 * wire delay and no false-path or data-dependent analysis, so the critical delay is an upper bound
 * on what the event simulator shows and the minimum clock period under this model.
 */
public final class TimingAnalysis {
    /** A net on a path, the component driving it there (null for an undriven net) and its arrival time. */
    public record Step(Component driver, Net net, long arrival) {
        @Override
        public String toString() { return (driver == null ? "(undriven)" : driver.toString()) + " -> " + net.name() + " @" + arrival; }
    }

    /** The longest path into one end point, from its start point. */
    public record Path(List<Step> steps, long delay) {
        public Net endpoint() { return steps.getLast().net(); }

        @Override
        public String toString() { return "delay " + delay + ": " + steps; }
    }

    /** One path per end point, longest first. */
    public record Report(List<Path> paths) {
        public Path critical() { return paths.isEmpty() ? null : paths.getFirst(); }

        public long criticalDelay() { return paths.isEmpty() ? 0 : paths.getFirst().delay(); }
    }

    private TimingAnalysis() { }

    /** @throws IllegalArgumentException if the netlist has a combinational loop */
    public static Report analyze(Netlist netlist) {
        List<Component> order = topologicalOrder(netlist);
        int n = netlist.nets().size();
        long[] arrival = new long[n];
        Component[] pred = new Component[n];
        Arrays.fill(arrival, -1);
        for (Net net : netlist.nets()) {
            if (net.drivers().isEmpty()) arrival[net.id()] = 0;
            for (Driver d : net.drivers())
                if (!combinational(d.owner()) && d.owner().delay() > arrival[net.id()]) {
                    arrival[net.id()] = d.owner().delay();
                    pred[net.id()] = d.owner();
                }
        }
        for (Component c : order) {
            long t = c.delay() + latestInput(c, arrival);
            for (int o = 0; o < c.outputCount(); o++) {
                Net out = c.output(o);
                if (out != null && t > arrival[out.id()]) {
                    arrival[out.id()] = t;
                    pred[out.id()] = c;
                }
            }
        }
        Set<Net> ends = new LinkedHashSet<>();
        for (Component c : netlist.components()) {
            if (c instanceof PullResistor || !(c.isSequential() || c.outputCount() == 0)) continue;
            for (int i = 0; i < c.inputCount(); i++) if (c.input(i) != null) ends.add(c.input(i));
        }
        for (Net net : netlist.nets()) if (net.fanout().isEmpty() && !net.drivers().isEmpty()) ends.add(net);
        List<Path> paths = new ArrayList<>();
        for (Net end : ends) paths.add(trace(end, arrival, pred));
        paths.sort(Comparator.comparingLong(Path::delay).reversed());
        return new Report(Collections.unmodifiableList(paths));
    }

    private static boolean combinational(Component c) {
        return !c.isSequential() && c.inputCount() > 0;
    }

    private static long latestInput(Component c, long[] arrival) {
        long t = 0;
        for (int i = 0; i < c.inputCount(); i++) if (c.input(i) != null) t = Math.max(t, arrival[c.input(i).id()]);
        return t;
    }

    private static Path trace(Net end, long[] arrival, Component[] pred) {
        List<Step> steps = new ArrayList<>();
        Net cur = end;
        while (cur != null) {
            Component p = pred[cur.id()];
            steps.add(new Step(p, cur, arrival[cur.id()]));
            if (p == null || !combinational(p)) break;
            Net worst = null;
            for (int i = 0; i < p.inputCount(); i++) {
                Net in = p.input(i);
                if (in != null && (worst == null || arrival[in.id()] > arrival[worst.id()])) worst = in;
            }
            cur = worst;
        }
        return new Path(Collections.unmodifiableList(steps.reversed()), arrival[end.id()]);
    }

    private static List<Component> topologicalOrder(Netlist netlist) {
        Map<Component, Integer> indegree = new HashMap<>();
        for (Component c : netlist.components()) {
            if (!combinational(c)) continue;
            int k = 0;
            for (int i = 0; i < c.inputCount(); i++)
                if (c.input(i) != null) for (Driver d : c.input(i).drivers()) if (combinational(d.owner())) k++;
            indegree.put(c, k);
        }
        ArrayDeque<Component> ready = new ArrayDeque<>();
        for (Component c : netlist.components()) if (indegree.getOrDefault(c, -1) == 0) ready.add(c);
        List<Component> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            Component c = ready.poll();
            order.add(c);
            for (int o = 0; o < c.outputCount(); o++) {
                if (c.output(o) == null) continue;
                for (Component r : c.output(o).fanout())
                    if (indegree.containsKey(r) && indegree.merge(r, -1, Integer::sum) == 0) ready.add(r);
            }
        }
        if (order.size() < indegree.size())
            throw new IllegalArgumentException("timing analysis needs an acyclic combinational graph; loops: " + netlist.combinationalCycles());
        return order;
    }
}
