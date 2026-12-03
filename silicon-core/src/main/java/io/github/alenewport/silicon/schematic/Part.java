package io.github.alenewport.silicon.schematic;

import java.util.LinkedHashMap;
import java.util.Map;

/** A placed component instance on a schematic. Mutable: the editor changes it in place. */
public final class Part {
    private final String id;
    private final String type;
    private Point position;
    private Rotation rotation = Rotation.R0;
    private boolean mirrored;
    private final Map<String, String> props = new LinkedHashMap<>();

    public Part(String id, String type, Point position) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("part id required");
        this.id = id;
        this.type = type;
        this.position = position;
    }

    public String id() { return id; }
    public String type() { return type; }
    public Point position() { return position; }
    public Rotation rotation() { return rotation; }
    public boolean mirrored() { return mirrored; }
    public Map<String, String> props() { return props; }

    public Part moveTo(Point p) { position = p; return this; }
    public Part rotate(Rotation r) { rotation = r; return this; }
    public Part mirror(boolean m) { mirrored = m; return this; }
    public Part set(String key, Object value) { props.put(key, String.valueOf(value)); return this; }
    public String get(String key) { return props.get(key); }

    /** Absolute grid position of a pin given its offset in the unrotated part. */
    public Point pinPosition(Point offset) { return position.plus(rotation.apply(offset, mirrored)); }

    public Part copy(String newId) {
        Part p = new Part(newId, type, position).rotate(rotation).mirror(mirrored);
        p.props.putAll(props);
        return p;
    }
}
