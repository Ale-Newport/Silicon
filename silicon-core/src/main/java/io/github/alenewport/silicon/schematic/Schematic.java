package io.github.alenewport.silicon.schematic;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.function.Predicate;

/** One circuit sheet: parts, wires and text annotations. Also used as a reusable subcircuit. */
public final class Schematic {
    /** Free text placed on the sheet. */
    public record Note(Point at, String text) { }

    private String name;
    private String description = "";
    private final Parts parts = new Parts();
    private final List<Wire> wires = new ArrayList<>();
    private final List<Note> notes = new ArrayList<>();

    public Schematic(String name) { this.name = name; }

    public String name() { return name; }
    public void rename(String n) { name = n; }
    public String description() { return description; }
    public void setDescription(String d) { description = d == null ? "" : d; }
    /** The parts, as a mutable list. */
    public List<Part> parts() { return parts; }
    public List<Wire> wires() { return wires; }
    public List<Note> notes() { return notes; }

    public Part add(Part p) {
        if (parts.ids.containsKey(p.id())) throw new IllegalArgumentException("duplicate part id " + p.id());
        parts.add(p);
        return p;
    }

    public Part part(String id) {
        if (!parts.ids.containsKey(id)) return null;
        for (Part p : parts) if (p.id().equals(id)) return p;
        return null;
    }

    public Schematic wire(int x1, int y1, int x2, int y2) {
        wires.add(new Wire(new Point(x1, y1), new Point(x2, y2)));
        return this;
    }

    /** A fresh part id with the given prefix, unique in this sheet: the prefix and the smallest free number from 1. */
    public String newId(String prefix) {
        int i = parts.taken.getOrDefault(prefix, 1);
        while (parts.ids.containsKey(prefix + i)) i++;
        parts.taken.put(prefix, i);
        return prefix + i;
    }

    /**
     * The part list, which counts each id as parts come and go however the list is changed, so
     * {@link #add} and {@link #newId} need not scan it.
     */
    private static final class Parts extends AbstractList<Part> implements RandomAccess {
        private final ArrayList<Part> list = new ArrayList<>();
        final Map<String, Integer> ids = new HashMap<>();
        /** Per newId prefix, a number below which every id is in use; forgotten when a part goes. */
        final Map<String, Integer> taken = new HashMap<>();

        @Override public Part get(int i) { return list.get(i); }
        @Override public int size() { return list.size(); }

        @Override
        public Part set(int i, Part p) {
            String id = p.id();
            Part old = list.set(i, p);
            ids.merge(id, 1, Integer::sum);
            forget(old);
            return old;
        }

        @Override
        public void add(int i, Part p) {
            String id = p.id();
            list.add(i, p);
            modCount++;
            ids.merge(id, 1, Integer::sum);
        }

        @Override
        public Part remove(int i) {
            Part old = list.remove(i);
            modCount++;
            forget(old);
            return old;
        }

        @Override
        protected void removeRange(int from, int to) {
            List<Part> range = list.subList(from, to);
            for (Part p : range) forget(p);
            range.clear();
            modCount++;
        }

        @Override
        public boolean removeIf(Predicate<? super Part> filter) {
            if (!list.removeIf(filter)) return false;
            modCount++;
            ids.clear();
            taken.clear();
            for (Part p : list) ids.merge(p.id(), 1, Integer::sum);
            return true;
        }

        private void forget(Part p) {
            ids.computeIfPresent(p.id(), (k, n) -> n == 1 ? null : n - 1);
            taken.clear();
        }
    }
}
