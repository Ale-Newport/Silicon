package io.github.alenewport.silicon.logic.hier;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.parts.Input;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A {@link CircuitDef} flattened into a {@link Netlist}. Nets and components get hierarchical names
 * ({@code top/alu0/add3/x}); a port inside an instance is the parent's net, reachable under its own
 * path through {@link #net(String)}. Every top-level input port is driven by an {@link Input}.
 */
public final class Elaboration {
    public static final int DEFAULT_MAX_COMPONENTS = 1_000_000;

    private final CircuitDef top;
    private final int maxComponents;
    private final Netlist netlist = new Netlist();
    private final Map<String, CircuitDef> instances = new LinkedHashMap<>();
    private final Map<String, Net> netsByPath = new HashMap<>();
    private final Map<String, Input> inputs = new LinkedHashMap<>();
    private final Deque<CircuitDef> stack = new ArrayDeque<>();

    private Elaboration(CircuitDef top, int maxComponents) {
        this.top = top;
        this.maxComponents = maxComponents;
    }

    public static Elaboration of(CircuitDef top) { return of(top, DEFAULT_MAX_COMPONENTS); }

    /**
     * @throws IllegalArgumentException on recursive instantiation, bad wiring, or when the design
     *     would exceed {@code maxComponents}
     */
    public static Elaboration of(CircuitDef top, int maxComponents) {
        Elaboration e = new Elaboration(top, maxComponents);
        e.expand(top, top.name(), Map.of());
        for (CircuitDef.Port p : top.ports())
            if (p.direction() == CircuitDef.Direction.IN) {
                String path = top.name() + "/" + p.name();
                e.inputs.put(p.name(), e.netlist.add(path, new Input(p.width()), e.netsByPath.get(path)));
            }
        return e;
    }

    private void expand(CircuitDef def, String path, Map<String, Net> bindings) {
        if (stack.contains(def)) {
            List<String> chain = new ArrayList<>();
            stack.descendingIterator().forEachRemaining(d -> chain.add(d.name()));
            chain.add(def.name());
            throw new IllegalArgumentException("recursive instantiation at " + path + ": " + String.join(" -> ", chain));
        }
        stack.push(def);
        instances.put(path, def);
        Map<String, Net> local = new HashMap<>();
        for (CircuitDef.Port p : def.ports()) {
            Net n = bindings.get(p.name());
            if (n == null) n = netlist.net(path + "/" + p.name(), p.width());
            else if (n.width() != p.width())
                throw new IllegalArgumentException(path + ": port " + p.name() + " is " + p.width() + " bits but is bound to " + n.width() + "-bit net " + n.name());
            local.put(p.name(), n);
        }
        def.wires().forEach((name, w) -> local.put(name, netlist.net(path + "/" + name, w)));
        local.forEach((name, n) -> netsByPath.put(path + "/" + name, n));
        for (CircuitDef.Instance inst : def.instances()) {
            String ipath = path + "/" + inst.name();
            List<String> pins = inst.pins();
            switch (inst) {
                case CircuitDef.Leaf leaf -> {
                    if (netlist.components().size() >= maxComponents)
                        throw new IllegalArgumentException("design exceeds " + maxComponents + " components at " + ipath);
                    Component c = leaf.factory().get();
                    if (c == null || c.id() >= 0) throw new IllegalArgumentException(ipath + ": factory must return a new, unwired component");
                    Net[] nets = new Net[pins.size()];
                    for (int i = 0; i < nets.length; i++) nets[i] = pins.get(i) == null ? null : local.get(pins.get(i));
                    try {
                        netlist.add(ipath, c, nets);
                    } catch (IllegalArgumentException ex) {
                        throw new IllegalArgumentException(ipath + ": " + ex.getMessage(), ex);
                    }
                }
                case CircuitDef.Sub sub -> {
                    if (instances.size() >= maxComponents)
                        throw new IllegalArgumentException("design exceeds " + maxComponents + " instances at " + ipath);
                    List<CircuitDef.Port> ports = sub.def().ports();
                    if (ports.size() != pins.size())
                        throw new IllegalArgumentException(ipath + ": " + sub.def().name() + " now has " + ports.size() + " ports, instance has " + pins.size() + " pins");
                    Map<String, Net> b = new HashMap<>();
                    for (int i = 0; i < pins.size(); i++)
                        if (pins.get(i) != null) b.put(ports.get(i).name(), local.get(pins.get(i)));
                    expand(sub.def(), ipath, b);
                }
            }
        }
        stack.pop();
    }

    public CircuitDef top() { return top; }
    public Netlist netlist() { return netlist; }

    /** Instance paths (the root is the top definition's name) to their definitions, in elaboration order. */
    public Map<String, CircuitDef> instances() { return Collections.unmodifiableMap(instances); }

    /** The definition instantiated at {@code path}, or null. */
    public CircuitDef definitionAt(String path) { return instances.get(path); }

    /** The net at a hierarchical path such as {@code top/fa0/cout}, port aliases included; null if none. */
    public Net net(String path) {
        Net n = netsByPath.get(path);
        return n != null ? n : netlist.find(path);
    }

    /** Net of a top-level port. */
    public Net port(String name) {
        Net n = netsByPath.get(top.name() + "/" + name);
        if (n == null || top.ports().stream().noneMatch(p -> p.name().equals(name))) throw new IllegalArgumentException(top.name() + " has no port " + name);
        return n;
    }

    /** The source driving a top-level input port. */
    public Input input(String name) {
        Input i = inputs.get(name);
        if (i == null) throw new IllegalArgumentException(top.name() + " has no input port " + name);
        return i;
    }

    /** Components at or below instance {@code path}. */
    public List<Component> componentsUnder(String path) {
        String prefix = path + "/";
        List<Component> out = new ArrayList<>();
        for (Component c : netlist.components()) if (c.name().startsWith(prefix)) out.add(c);
        return out;
    }
}
