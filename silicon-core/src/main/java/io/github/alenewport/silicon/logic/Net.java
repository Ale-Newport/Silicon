package io.github.alenewport.silicon.logic;

import java.util.ArrayList;
import java.util.List;

/** A wire or bus of fixed width. Its value is the wired resolution of all its drivers. */
public final class Net {
    final int id;
    final int width;
    final String name;
    final List<Driver> drivers = new ArrayList<>(1);
    final List<Component> fanout = new ArrayList<>(2);
    Value value;

    Net(int id, String name, int width) {
        if (width < 1 || width > Value.MAX_WIDTH) throw new IllegalArgumentException("net width must be 1..64: " + width);
        this.id = id;
        this.name = name;
        this.width = width;
        this.value = Value.allZ(width);
    }

    public int id() { return id; }
    public String name() { return name; }
    public int width() { return width; }
    public Value value() { return value; }
    public List<Driver> drivers() { return List.copyOf(drivers); }
    public List<Component> fanout() { return List.copyOf(fanout); }

    /** Recomputes the resolved value; returns true when it changed. */
    boolean resolve() {
        Value v;
        if (drivers.isEmpty()) v = Value.allZ(width);
        else {
            v = drivers.get(0).value;
            for (int i = 1; i < drivers.size(); i++) v = v.resolve(drivers.get(i).value);
        }
        if (v.equals(value)) return false;
        value = v;
        return true;
    }

    /** True when two or more drivers actively drive conflicting values. */
    public boolean hasConflict() {
        if (drivers.size() < 2) return false;
        Value acc = null;
        for (Driver d : drivers) {
            if (d.value.isAllZ()) continue;
            if (acc == null) acc = d.value;
            else {
                long bothDriven = ~(acc.unk() & ~acc.val()) & ~(d.value.unk() & ~d.value.val()) & Value.mask(width);
                if (((acc.val() ^ d.value.val()) & bothDriven & ~acc.unk() & ~d.value.unk()) != 0) return true;
                acc = acc.resolve(d.value);
            }
        }
        return false;
    }

    @Override
    public String toString() { return name + "[" + width + "]=" + value; }
}
