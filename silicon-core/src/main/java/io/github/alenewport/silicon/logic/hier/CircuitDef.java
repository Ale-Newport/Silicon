package io.github.alenewport.silicon.logic.hier;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Value;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * A named, reusable subcircuit: ports, internal wires and instances. An instance is either a leaf
 * component, created by a factory so every elaboration gets fresh objects, or another definition.
 * Pins are given positionally, like {@link io.github.alenewport.silicon.logic.Netlist#add}: a leaf's
 * inputs then outputs, a subcircuit's ports in declaration order. {@code null} leaves a pin open.
 *
 * <p>Nets must be declared before they are used. Names may not contain {@code '/'}, which separates
 * levels in elaborated names such as {@code top/alu0/add3/x}.
 */
public final class CircuitDef {
    public enum Direction { IN, OUT }

    public record Port(String name, Direction direction, int width) { }

    /** A leaf component or a nested definition placed in this circuit. */
    public sealed interface Instance permits Leaf, Sub {
        String name();
        List<String> pins();
    }

    public record Leaf(String name, Supplier<? extends Component> factory, List<String> pins) implements Instance { }

    public record Sub(String name, CircuitDef def, List<String> pins) implements Instance { }

    private final String name;
    private final List<Port> ports = new ArrayList<>();
    private final Map<String, Integer> nets = new LinkedHashMap<>();
    private final Map<String, Instance> instances = new LinkedHashMap<>();

    public CircuitDef(String name) {
        this.name = checkName(name);
    }

    private static String checkName(String name) {
        if (name == null || name.isEmpty() || name.contains("/")) throw new IllegalArgumentException("bad name: '" + name + "' (non-empty, no '/')");
        return name;
    }

    public String name() { return name; }
    public List<Port> ports() { return Collections.unmodifiableList(ports); }
    public List<Instance> instances() { return List.copyOf(instances.values()); }

    /** Width of a port or wire, or -1 if undeclared. */
    public int netWidth(String net) { return nets.getOrDefault(net, -1); }

    /** Internal wires (nets that are not ports) with their widths. */
    public Map<String, Integer> wires() {
        Map<String, Integer> w = new LinkedHashMap<>(nets);
        for (Port p : ports) w.remove(p.name);
        return Collections.unmodifiableMap(w);
    }

    public CircuitDef input(String name, int width) { return port(name, Direction.IN, width); }

    public CircuitDef output(String name, int width) { return port(name, Direction.OUT, width); }

    private CircuitDef port(String name, Direction dir, int width) {
        declare(name, width);
        ports.add(new Port(name, dir, width));
        return this;
    }

    public CircuitDef wire(String name, int width) {
        declare(name, width);
        return this;
    }

    private void declare(String net, int width) {
        checkName(net);
        if (width < 1 || width > Value.MAX_WIDTH) throw new IllegalArgumentException("net width must be 1..64: " + net + "[" + width + "]");
        if (nets.putIfAbsent(net, width) != null) throw new IllegalArgumentException(name + ": duplicate net " + net);
    }

    /** Places a leaf component; {@code factory} must return a new, unwired component on each call. */
    public CircuitDef part(String inst, Supplier<? extends Component> factory, String... pins) {
        Objects.requireNonNull(factory, "factory");
        return add(new Leaf(checkName(inst), factory, pinList(pins)));
    }

    /** Places an instance of {@code def}; pins follow {@code def}'s port order. */
    public CircuitDef sub(String inst, CircuitDef def, String... pins) {
        Objects.requireNonNull(def, "def");
        if (pins.length != def.ports.size())
            throw new IllegalArgumentException(name + "/" + inst + ": " + def.name + " has " + def.ports.size() + " ports, got " + pins.length + " pins");
        for (int i = 0; i < pins.length; i++) {
            if (pins[i] == null) continue;
            int w = netWidth(pins[i]);
            if (w >= 0 && w != def.ports.get(i).width)
                throw new IllegalArgumentException(name + "/" + inst + ": port " + def.ports.get(i).name + " is " + def.ports.get(i).width + " bits but net " + pins[i] + " is " + w);
        }
        return add(new Sub(checkName(inst), def, pinList(pins)));
    }

    private List<String> pinList(String[] pins) {
        for (String p : pins)
            if (p != null && !nets.containsKey(p)) throw new IllegalArgumentException(name + ": undeclared net " + p);
        return Collections.unmodifiableList(Arrays.asList(pins.clone()));
    }

    private CircuitDef add(Instance i) {
        if (instances.putIfAbsent(i.name(), i) != null) throw new IllegalArgumentException(name + ": duplicate instance " + i.name());
        return this;
    }

    /** Flattens this definition into a fresh netlist. */
    public Elaboration elaborate() { return Elaboration.of(this); }

    @Override
    public String toString() { return "CircuitDef " + name + ports; }
}
