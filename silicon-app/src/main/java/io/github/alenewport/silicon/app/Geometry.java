package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Schematic;
import io.github.alenewport.silicon.schematic.Wire;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Sheet geometry in grid units: part outlines, pins, hit testing and junctions. No JavaFX. */
final class Geometry {
    private Geometry() { }

    /** Axis-aligned rectangle in grid units. */
    record Box(double x0, double y0, double x1, double y1) {
        static Box of(double ax, double ay, double bx, double by) {
            return new Box(Math.min(ax, bx), Math.min(ay, by), Math.max(ax, bx), Math.max(ay, by));
        }

        boolean contains(double x, double y) { return x >= x0 && x <= x1 && y >= y0 && y <= y1; }
        boolean intersects(Box o) { return o.x0 <= x1 && o.x1 >= x0 && o.y0 <= y1 && o.y1 >= y0; }
        boolean inside(Box o) { return x0 >= o.x0 && x1 <= o.x1 && y0 >= o.y0 && y1 <= o.y1; }
        Box union(Box o) { return new Box(Math.min(x0, o.x0), Math.min(y0, o.y0), Math.max(x1, o.x1), Math.max(y1, o.y1)); }
        Box grow(double d) { return new Box(x0 - d, y0 - d, x1 + d, y1 + d); }
        double width() { return x1 - x0; }
        double height() { return y1 - y0; }
    }

    static boolean isGate(String type) {
        return switch (type) {
            case "AND", "OR", "XOR", "NAND", "NOR", "XNOR" -> true;
            default -> false;
        };
    }

    /** Outline of a part in its own unrotated frame (origin at the part position). */
    static Box localBox(Part p, PartType t) {
        if (t == null) return new Box(0, 0, 2, 2);
        Point size = t.size(p);
        if (isGate(p.type())) return new Box(0, -0.5, size.x(), size.y() + 0.5);
        if (p.type().equals(PartLibrary.PIN_IN) || p.type().equals(PartLibrary.PIN_OUT) || p.type().equals(PartLibrary.TUNNEL))
            return new Box(0, -0.5, size.x(), 0.5);
        Box b = new Box(0, 0, size.x(), size.y());
        for (PartType.Pin pin : t.pins(p)) b = b.union(new Box(pin.offset().x(), pin.offset().y(), pin.offset().x(), pin.offset().y()));
        return b;
    }

    /** World-space bounding box of a part. */
    static Box bounds(Part p, PartType t) {
        Box l = localBox(p, t);
        double[] a = transform(p, l.x0, l.y0), b = transform(p, l.x1, l.y1);
        return Box.of(a[0], a[1], b[0], b[1]);
    }

    /** Maps a local (unrotated) coordinate of a part to world grid coordinates. */
    static double[] transform(Part p, double x, double y) {
        double mx = p.mirrored() ? -x : x;
        double rx, ry;
        switch (p.rotation()) {
            case R90 -> { rx = -y; ry = mx; }
            case R180 -> { rx = -mx; ry = -y; }
            case R270 -> { rx = y; ry = -mx; }
            default -> { rx = mx; ry = y; }
        }
        return new double[]{p.position().x() + rx, p.position().y() + ry};
    }

    static List<Point> pinPoints(Part p, PartType t) {
        List<Point> out = new ArrayList<>();
        if (t != null) for (PartType.Pin pin : t.pins(p)) out.add(p.pinPosition(pin.offset()));
        return out;
    }

    static Point snap(double x, double y) { return new Point((int) Math.round(x), (int) Math.round(y)); }

    static double distance(Wire w, double x, double y) {
        double ax = w.a().x(), ay = w.a().y(), bx = w.b().x(), by = w.b().y();
        double cx = Math.max(Math.min(ax, bx), Math.min(Math.max(ax, bx), x));
        double cy = Math.max(Math.min(ay, by), Math.min(Math.max(ay, by), y));
        return Math.hypot(x - cx, y - cy);
    }

    /** Topmost part whose outline contains the point, or null. */
    static Part partAt(Schematic s, Function<Part, PartType> types, double x, double y) {
        for (int i = s.parts().size() - 1; i >= 0; i--) {
            Part p = s.parts().get(i);
            if (bounds(p, types.apply(p)).grow(0.1).contains(x, y)) return p;
        }
        return null;
    }

    /** Index of the nearest wire within {@code tolerance}, or -1. */
    static int wireAt(Schematic s, double x, double y, double tolerance) {
        int best = -1;
        double bestD = tolerance;
        for (int i = 0; i < s.wires().size(); i++) {
            double d = distance(s.wires().get(i), x, y);
            if (d <= bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    /** A pin hit: the part, the pin index in {@link PartType#pins} order and its world position. */
    record PinHit(Part part, int index, Point at) { }

    static PinHit pinAt(Schematic s, Function<Part, PartType> types, double x, double y, double tolerance) {
        PinHit best = null;
        double bestD = tolerance;
        for (Part p : s.parts()) {
            List<Point> pts = pinPoints(p, types.apply(p));
            for (int i = 0; i < pts.size(); i++) {
                double d = Math.hypot(pts.get(i).x() - x, pts.get(i).y() - y);
                if (d <= bestD) {
                    bestD = d;
                    best = new PinHit(p, i, pts.get(i));
                }
            }
        }
        return best;
    }

    /**
     * Points that need a junction dot: where three or more wire ends or pins meet, counting a wire
     * that passes through a point as two ends.
     */
    static Set<Point> junctions(Schematic s, Function<Part, PartType> types) {
        Map<Point, Integer> count = new HashMap<>();
        Set<Point> wireEnds = new HashSet<>();
        for (Wire w : s.wires()) {
            count.merge(w.a(), 1, Integer::sum);
            count.merge(w.b(), 1, Integer::sum);
            wireEnds.add(w.a());
            wireEnds.add(w.b());
        }
        Set<Point> candidates = new HashSet<>(wireEnds);
        for (Part p : s.parts())
            for (Point pt : pinPoints(p, types.apply(p))) {
                count.merge(pt, 1, Integer::sum);
                candidates.add(pt);
            }
        for (Point pt : candidates)
            for (Wire w : s.wires())
                if (w.contains(pt) && !pt.equals(w.a()) && !pt.equals(w.b())) count.merge(pt, 2, Integer::sum);
        Set<Point> out = new HashSet<>();
        for (Map.Entry<Point, Integer> e : count.entrySet())
            if (e.getValue() >= 3 && touchesWire(s, e.getKey())) out.add(e.getKey());
        return out;
    }

    private static boolean touchesWire(Schematic s, Point p) {
        for (Wire w : s.wires()) if (w.contains(p)) return true;
        return false;
    }

    /** Bounds of everything on the sheet, or null when empty. */
    static Box contentBounds(Schematic s, Function<Part, PartType> types) {
        Box b = null;
        for (Part p : s.parts()) b = union(b, bounds(p, types.apply(p)));
        for (Wire w : s.wires()) b = union(b, Box.of(w.a().x(), w.a().y(), w.b().x(), w.b().y()));
        for (Schematic.Note n : s.notes()) b = union(b, noteBox(n));
        return b;
    }

    /** Approximate outline of a text note (one grid unit per line, 0.6 units per character). */
    static Box noteBox(Schematic.Note n) {
        String[] lines = n.text().split("\n", -1);
        int w = 1;
        for (String l : lines) w = Math.max(w, l.length());
        return new Box(n.at().x(), n.at().y() - 1, n.at().x() + w * 0.6, n.at().y() - 1 + lines.length * 1.2);
    }

    private static Box union(Box a, Box b) { return a == null ? b : a.union(b); }
}
