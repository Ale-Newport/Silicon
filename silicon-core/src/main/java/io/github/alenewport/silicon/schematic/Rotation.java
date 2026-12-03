package io.github.alenewport.silicon.schematic;

/** Clockwise rotation of a part around its origin. */
public enum Rotation {
    R0, R90, R180, R270;

    public Point apply(Point p, boolean mirror) {
        int x = mirror ? -p.x() : p.x(), y = p.y();
        return switch (this) {
            case R0 -> new Point(x, y);
            case R90 -> new Point(-y, x);
            case R180 -> new Point(-x, -y);
            case R270 -> new Point(y, -x);
        };
    }

    public Rotation next() { return values()[(ordinal() + 1) % 4]; }
}
