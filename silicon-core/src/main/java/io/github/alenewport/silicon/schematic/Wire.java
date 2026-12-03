package io.github.alenewport.silicon.schematic;

/** An axis-aligned wire segment. Diagonal wires are rejected. */
public record Wire(Point a, Point b) {
    public Wire {
        if (a.x() != b.x() && a.y() != b.y()) throw new IllegalArgumentException("wires must be horizontal or vertical: " + a + "-" + b);
        if (a.equals(b)) throw new IllegalArgumentException("zero-length wire at " + a);
    }

    /** True when {@code p} lies on this segment, including its endpoints. */
    public boolean contains(Point p) {
        if (a.x() == b.x()) return p.x() == a.x() && between(p.y(), a.y(), b.y());
        return p.y() == a.y() && between(p.x(), a.x(), b.x());
    }

    private static boolean between(int v, int lo, int hi) {
        return v >= Math.min(lo, hi) && v <= Math.max(lo, hi);
    }
}
