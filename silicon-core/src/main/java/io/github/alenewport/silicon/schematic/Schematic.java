package io.github.alenewport.silicon.schematic;

import java.util.ArrayList;
import java.util.List;

/** One circuit sheet: parts, wires and text annotations. Also used as a reusable subcircuit. */
public final class Schematic {
    /** Free text placed on the sheet. */
    public record Note(Point at, String text) { }

    private String name;
    private String description = "";
    private final List<Part> parts = new ArrayList<>();
    private final List<Wire> wires = new ArrayList<>();
    private final List<Note> notes = new ArrayList<>();

    public Schematic(String name) { this.name = name; }

    public String name() { return name; }
    public void rename(String n) { name = n; }
    public String description() { return description; }
    public void setDescription(String d) { description = d == null ? "" : d; }
    public List<Part> parts() { return parts; }
    public List<Wire> wires() { return wires; }
    public List<Note> notes() { return notes; }

    public Part add(Part p) {
        if (part(p.id()) != null) throw new IllegalArgumentException("duplicate part id " + p.id());
        parts.add(p);
        return p;
    }

    public Part part(String id) {
        for (Part p : parts) if (p.id().equals(id)) return p;
        return null;
    }

    public Schematic wire(int x1, int y1, int x2, int y2) {
        wires.add(new Wire(new Point(x1, y1), new Point(x2, y2)));
        return this;
    }

    /** A fresh part id with the given prefix, unique in this sheet. */
    public String newId(String prefix) {
        for (int i = 1; ; i++) if (part(prefix + i) == null) return prefix + i;
    }
}
