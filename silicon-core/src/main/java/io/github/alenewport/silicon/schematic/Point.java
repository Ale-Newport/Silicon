package io.github.alenewport.silicon.schematic;

/** A point on the schematic grid (grid units, not pixels). */
public record Point(int x, int y) {
    public Point plus(Point o) { return new Point(x + o.x, y + o.y); }
}
