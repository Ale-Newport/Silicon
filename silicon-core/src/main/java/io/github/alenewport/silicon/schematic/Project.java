package io.github.alenewport.silicon.schematic;

import io.github.alenewport.silicon.schematic.PartType.Pin;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A Silicon project: circuits (one is the main sheet), program sources and metadata. */
public final class Project {
    /** A source file stored in the project (assembly, SiliconC, HDL, ISA schema...). */
    public record Source(String name, String language, String text) { }

    private String name;
    private String mainCircuit;
    private final Map<String, Schematic> circuits = new LinkedHashMap<>();
    private final List<Source> sources = new ArrayList<>();

    public Project(String name) {
        this.name = name;
    }

    public String name() { return name; }
    public void rename(String n) { name = n; }
    public Map<String, Schematic> circuits() { return circuits; }
    public List<Source> sources() { return sources; }

    public Schematic circuit(String n) { return circuits.get(n); }

    public Schematic addCircuit(Schematic s) {
        if (circuits.putIfAbsent(s.name(), s) != null) throw new IllegalArgumentException("duplicate circuit " + s.name());
        if (mainCircuit == null) mainCircuit = s.name();
        return s;
    }

    public String mainCircuit() { return mainCircuit; }

    public void setMainCircuit(String n) {
        if (!circuits.containsKey(n)) throw new IllegalArgumentException("no circuit " + n);
        mainCircuit = n;
    }

    /** The type of a part, resolving subcircuit instances against this project. */
    public PartType typeOf(Part p, PartLibrary lib) {
        if (!PartLibrary.SUB.equals(p.type())) return lib.get(p.type());
        Schematic sub = circuits.get(PartLibrary.CIRCUIT.value(p));
        if (sub == null) return null;
        List<Part> ins = ports(sub, PartLibrary.PIN_IN), outs = ports(sub, PartLibrary.PIN_OUT);
        int h = 2 * Math.max(1, Math.max(ins.size(), outs.size()));
        List<Pin> pins = new ArrayList<>();
        for (int i = 0; i < ins.size(); i++)
            pins.add(new Pin(portName(ins.get(i)), false, PartLibrary.WIDTH.intValue(ins.get(i)), new Point(0, 2 * i + 1)));
        for (int i = 0; i < outs.size(); i++)
            pins.add(new Pin(portName(outs.get(i)), true, PartLibrary.WIDTH.intValue(outs.get(i)), new Point(6, 2 * i + 1)));
        List<Pin> fixed = List.copyOf(pins);
        return new PartType(PartLibrary.SUB, sub.name(), "Subcircuits", sub.description(),
                List.of(PartLibrary.CIRCUIT, PartLibrary.LABEL), x -> fixed, null, x -> new Point(6, h));
    }

    /** Port parts of a subcircuit in pin order (top to bottom, then left to right). */
    public static List<Part> ports(Schematic s, String type) {
        return s.parts().stream().filter(p -> p.type().equals(type))
                .sorted(Comparator.comparingInt((Part p) -> p.position().y()).thenComparingInt(p -> p.position().x())).toList();
    }

    /** Port name: the pin's label, or its part id when unlabelled. */
    public static String portName(Part p) {
        String l = PartLibrary.LABEL.value(p);
        return l.isEmpty() ? p.id() : l;
    }
}
