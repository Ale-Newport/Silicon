package io.github.alenewport.silicon.schematic;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.logic.parts.Probe;
import io.github.alenewport.silicon.schematic.Elaboration.Diagnostic;
import io.github.alenewport.silicon.schematic.PartType.Pin;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Turns a schematic hierarchy into a flat {@link Netlist}.
 *
 * <p>Connectivity is geometric: wire endpoints and pins that coincide are joined, and a point that
 * lies anywhere on a wire joins that wire (so T-junctions work). Wires that merely cross do not
 * connect. Tunnels join by label. Pins whose width disagrees with their net are left unconnected
 * and reported. Subcircuits are flattened with hierarchical names ({@code u1/g2}).
 */
public final class Elaborator {
    /** Bound on hierarchy depth and total parts, so malicious project files cannot exhaust memory. */
    public static final int MAX_DEPTH = 32, MAX_PARTS = 500_000;
    /** Bound on the total words of RAM and ROM, for the same reason. */
    public static final long MAX_MEMORY_WORDS = 1 << 24;

    private final Project project;
    private final PartLibrary lib;
    private final Netlist netlist = new Netlist();
    private final Map<String, Net[]> wireNets = new LinkedHashMap<>();
    private final Map<String, Component> components = new LinkedHashMap<>();
    private final Map<String, Input> inputs = new LinkedHashMap<>();
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final Deque<String> stack = new ArrayDeque<>();
    private int partCount;
    private long memoryWords;

    private Elaborator(Project project, PartLibrary lib) {
        this.project = project;
        this.lib = lib;
    }

    public static Elaboration elaborate(Project project, String top, PartLibrary lib) {
        Schematic s = project.circuit(top);
        if (s == null) throw new IllegalArgumentException("no circuit named " + top);
        Elaborator e = new Elaborator(project, lib);
        e.sheet(s, "", null);
        return new Elaboration(e.netlist, e.wireNets, e.components, e.inputs, List.copyOf(e.diagnostics));
    }

    public static Elaboration elaborate(Project project) {
        return elaborate(project, project.mainCircuit(), PartLibrary.standard());
    }

    private record PinRef(Part part, int index, Pin pin, Point at) { }

    /** Elaborates one sheet. {@code ports} maps port names to outer nets (null at top level). */
    private void sheet(Schematic s, String path, Map<String, Net> ports) {
        if (stack.size() >= MAX_DEPTH) throw new IllegalArgumentException("subcircuit nesting deeper than " + MAX_DEPTH + " at " + path);
        if (stack.contains(s.name())) throw new IllegalArgumentException("recursive subcircuit: " + String.join(" > ", stack.reversed()) + " > " + s.name());
        stack.push(s.name());
        partCount += s.parts().size();
        if (partCount > MAX_PARTS) throw new IllegalArgumentException("design exceeds " + MAX_PARTS + " parts");

        // 1. Collect pins.
        Map<Point, Integer> ids = new HashMap<>();
        List<Point> points = new ArrayList<>();
        List<PinRef> pins = new ArrayList<>();
        Map<Part, PartType> types = new HashMap<>();
        Map<Part, int[]> pinRange = new HashMap<>();   // each part's pins are contiguous in pins
        for (Part p : s.parts()) {
            PartType t;
            try {
                t = project.typeOf(p, lib);
            } catch (IllegalArgumentException e) {
                diag(path, p, "bad subcircuit: " + e.getMessage());
                continue;
            }
            if (t == null) {
                diag(path, p, "unknown part type " + p.type() + (PartLibrary.SUB.equals(p.type()) ? " (missing circuit)" : ""));
                continue;
            }
            String bad = t.validate(p);
            if (bad != null) {
                diag(path, p, bad);
                continue;
            }
            if (p.type().equals("RAM") || p.type().equals("ROM")) {
                long words = 1L << StandardParts.ADDR.intValue(p);
                if (memoryWords + words > MAX_MEMORY_WORDS) {
                    diag(path, p, "RAM and ROM in the design exceed " + MAX_MEMORY_WORDS + " words in total");
                    continue;
                }
                memoryWords += words;
            }
            List<Pin> ps;
            try {
                ps = t.pins(p);
            } catch (IllegalArgumentException e) {
                diag(path, p, e.getMessage());
                continue;
            }
            if (PartLibrary.SUB.equals(p.type())) {
                Set<String> seen = new HashSet<>();
                String dup = ps.stream().map(Pin::name).filter(n -> !seen.add(n)).findFirst().orElse(null);
                if (dup != null) {
                    diag(path, p, "circuit '" + t.name() + "': two ports are named '" + dup + "'");
                    continue;
                }
            }
            types.put(p, t);
            pinRange.put(p, new int[]{pins.size(), pins.size() + ps.size()});
            for (int i = 0; i < ps.size(); i++) {
                Point at = p.pinPosition(ps.get(i).offset());
                pins.add(new PinRef(p, i, ps.get(i), at));
                id(at, ids, points);
            }
        }
        for (Wire w : s.wires()) {
            id(w.a(), ids, points);
            id(w.b(), ids, points);
        }

        // 2. Union-find over points.
        int[] parent = new int[points.size()];
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        // Index points by column and row so each wire finds the points on it in O(log n + hits).
        Map<Integer, TreeMap<Integer, Integer>> byX = new HashMap<>(), byY = new HashMap<>();
        for (int i = 0; i < points.size(); i++) {
            Point p = points.get(i);
            byX.computeIfAbsent(p.x(), k -> new TreeMap<>()).put(p.y(), i);
            byY.computeIfAbsent(p.y(), k -> new TreeMap<>()).put(p.x(), i);
        }
        for (Wire w : s.wires()) {
            int a = ids.get(w.a());
            boolean vertical = w.a().x() == w.b().x();
            TreeMap<Integer, Integer> line = vertical ? byX.get(w.a().x()) : byY.get(w.a().y());
            int from = vertical ? w.a().y() : w.a().x(), to = vertical ? w.b().y() : w.b().x();
            for (int i : line.subMap(Math.min(from, to), true, Math.max(from, to), true).values()) union(parent, a, i);
        }
        Map<String, Integer> tunnels = new HashMap<>();
        for (PinRef r : pins)
            if (r.part.type().equals(PartLibrary.TUNNEL)) {
                int me = ids.get(r.at);
                Integer other = tunnels.putIfAbsent(PartLibrary.TUNNEL_LABEL.value(r.part), me);
                if (other != null) union(parent, other, me);
            }

        // 3. One net per group of pins; ports bind to outer nets.
        Map<Integer, Net> nets = new HashMap<>();
        Map<Integer, Integer> widths = new HashMap<>();
        Map<Integer, String> names = new HashMap<>();
        for (PinRef r : pins) {
            int g = find(parent, ids.get(r.at));
            widths.putIfAbsent(g, r.pin.width());
            boolean tunnel = r.part.type().equals(PartLibrary.TUNNEL);
            String label = (tunnel ? PartLibrary.TUNNEL_LABEL : PartLibrary.LABEL).value(r.part);
            if (!label.isEmpty() && (isPort(r.part) || tunnel)) names.putIfAbsent(g, label);
        }
        if (ports != null)
            for (PinRef r : pins) {
                if (!isPort(r.part)) continue;
                int g = find(parent, ids.get(r.at));
                Net outer = ports.get(Project.portName(r.part));
                if (outer == null) continue;
                Net prev = nets.putIfAbsent(g, outer);
                if (prev != null && prev != outer) diag(path, r.part, "ports " + prev.name() + " and " + outer.name() + " are shorted together");
            }
        // A pin touching nothing else stays unconnected, so parts apply their documented defaults.
        Map<Integer, Integer> members = new HashMap<>();
        for (PinRef r : pins) members.merge(find(parent, ids.get(r.at)), 1, Integer::sum);
        for (Wire w : s.wires()) members.merge(find(parent, ids.get(w.a())), 2, Integer::sum);
        Map<PinRef, Net> pinNets = new HashMap<>();
        for (PinRef r : pins) {
            int g = find(parent, ids.get(r.at));
            if (members.get(g) == 1 && !nets.containsKey(g) && !isPort(r.part)) continue;
            if (widths.get(g) != r.pin.width()) {
                diag(path, r.part, "pin " + r.pin.name() + " is " + r.pin.width() + " bits but its wire carries " + widths.get(g) + " bits");
                continue;
            }
            Net n = nets.get(g);
            if (n == null) {
                n = netlist.net(uniqueName(path + names.getOrDefault(g, "n" + g)), r.pin.width());
                nets.put(g, n);
            }
            pinNets.put(r, n);
        }
        Net[] wn = new Net[s.wires().size()];
        for (int i = 0; i < wn.length; i++) wn[i] = nets.get(find(parent, ids.get(s.wires().get(i).a())));
        wireNets.put(path, wn);

        // 4. Components and subcircuits.
        for (Part p : s.parts()) {
            PartType t = types.get(p);
            if (t == null || p.type().equals(PartLibrary.TUNNEL)) continue;
            int[] range = pinRange.get(p);
            List<PinRef> mine = pins.subList(range[0], range[1]);
            String name = path + p.id();
            if (isPort(p)) {
                if (ports != null) continue;
                Net n = mine.isEmpty() ? null : pinNets.get(mine.get(0));
                if (n == null) continue;
                if (p.type().equals(PartLibrary.PIN_IN)) {
                    Input in = netlist.add(name, new Input(n.width()), n);
                    components.put(name, in);
                    inputs.put(name, in);
                } else components.put(name, netlist.add(name, new Probe(n.width()), n));
            } else if (p.type().equals(PartLibrary.SUB)) {
                Schematic child = project.circuit(PartLibrary.CIRCUIT.value(p));
                Map<String, Net> bind = new HashMap<>();
                for (PinRef r : mine) {
                    Net n = pinNets.get(r);
                    if (n == null) n = netlist.net(uniqueName(name + "/" + r.pin.name()), r.pin.width());
                    bind.put(r.pin.name(), n);
                }
                sheet(child, name + "/", bind);
            } else {
                Component c = t.create(p);
                if (c == null) continue;
                Net[] connect = new Net[mine.size()];
                for (int i = 0; i < connect.length; i++) connect[i] = pinNets.get(mine.get(i));
                components.put(name, netlist.add(name, c, connect));
                if (c instanceof Input in) inputs.put(name, in);
            }
        }
        stack.pop();
    }

    private static boolean isPort(Part p) {
        return p.type().equals(PartLibrary.PIN_IN) || p.type().equals(PartLibrary.PIN_OUT);
    }

    private String uniqueName(String base) {
        String n = base;
        for (int i = 2; netlist.find(n) != null; i++) n = base + "_" + i;
        return n;
    }

    private void diag(String path, Part p, String msg) {
        diagnostics.add(new Diagnostic(path, p.id(), p.position(), msg));
    }

    private static int id(Point p, Map<Point, Integer> ids, List<Point> points) {
        return ids.computeIfAbsent(p, k -> {
            points.add(k);
            return points.size() - 1;
        });
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) i = parent[i] = parent[parent[i]];
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        parent[find(parent, a)] = find(parent, b);
    }
}
