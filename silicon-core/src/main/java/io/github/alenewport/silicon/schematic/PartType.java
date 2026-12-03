package io.github.alenewport.silicon.schematic;

import io.github.alenewport.silicon.logic.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Describes a kind of part the editor can place: its properties, pin geometry and how to build its
 * simulation component. Pins are listed inputs first, then outputs, in the same order the
 * component expects them.
 */
public record PartType(String id, String name, String category, String description, List<Prop> props,
                       Function<Part, List<Pin>> pinLayout, Function<Part, Component> factory,
                       Function<Part, Point> size) {

    public record Pin(String name, boolean output, int width, Point offset) { }

    /** An editable property; {@code choices} is non-empty for enumerations, else min/max bound ints. */
    public record Prop(String key, String label, String defaultValue, List<String> choices, int min, int max) {
        public static Prop integer(String key, String label, int def, int min, int max) {
            return new Prop(key, label, String.valueOf(def), List.of(), min, max);
        }

        public static Prop choice(String key, String label, String def, String... choices) {
            return new Prop(key, label, def, List.of(choices), 0, 0);
        }

        public static Prop text(String key, String label, String def) {
            return new Prop(key, label, def, List.of(), Integer.MIN_VALUE, Integer.MIN_VALUE);
        }

        /** Validated value of this property on {@code p} (default if unset). */
        public String value(Part p) { return validate(p.get(key)); }

        public int intValue(Part p) { return Long.decode(value(p)).intValue(); }

        public boolean isText() { return choices.isEmpty() && min == Integer.MIN_VALUE; }

        /** Returns a validated value, or throws with a message suitable for the inspector. */
        public String validate(String raw) {
            String v = raw == null ? defaultValue : raw.trim();
            if (!choices.isEmpty()) {
                if (!choices.contains(v)) throw new IllegalArgumentException(label + " must be one of " + choices);
            } else if (!isText()) {
                long n;
                try {
                    n = Long.decode(v);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(label + " must be a number");
                }
                if (n < min || n > max) throw new IllegalArgumentException(label + " must be in " + min + ".." + max);
            } else if (v.length() > 100_000) throw new IllegalArgumentException(label + " is too long");
            return v;
        }
    }

    public List<Pin> pins(Part p) { return pinLayout.apply(p); }

    public Component create(Part p) { return factory == null ? null : factory.apply(p); }

    public Point size(Part p) { return size.apply(p); }

    /** Checks every property of {@code p}; returns the first problem or null. */
    public String validate(Part p) {
        for (Prop pr : props) {
            try {
                pr.value(p);
            } catch (IllegalArgumentException e) {
                return e.getMessage();
            }
        }
        return null;
    }

    /** Standard layout: inputs down the left edge, outputs down the right edge of a w×h box. */
    public static List<Pin> leftRight(int w, List<String> ins, List<Integer> inWidths, List<String> outs, List<Integer> outWidths) {
        List<Pin> pins = new ArrayList<>();
        for (int i = 0; i < ins.size(); i++) pins.add(new Pin(ins.get(i), false, inWidths.get(i), new Point(0, i + 1)));
        for (int i = 0; i < outs.size(); i++) pins.add(new Pin(outs.get(i), true, outWidths.get(i), new Point(w, i + 1)));
        return pins;
    }
}
