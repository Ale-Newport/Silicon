package io.github.alenewport.silicon.schematic;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.*;
import io.github.alenewport.silicon.schematic.PartType.Pin;
import io.github.alenewport.silicon.schematic.PartType.Prop;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Registry of part types available to schematics. {@link #standard()} holds the built-in set. */
public final class PartLibrary {
    /** Part types interpreted by the elaborator itself rather than by a component factory. */
    public static final String PIN_IN = "PIN_IN", PIN_OUT = "PIN_OUT", TUNNEL = "TUNNEL", SUB = "SUB";

    public static final Prop WIDTH = Prop.integer("width", "Bit width", 1, 1, 64);
    public static final Prop DELAY = Prop.integer("delay", "Delay", 1, 0, 1000);
    public static final Prop LABEL = Prop.text("label", "Label", "");
    static final Prop INPUTS = Prop.integer("inputs", "Inputs", 2, 2, 8);
    static final Prop VALUE = Prop.text("value", "Value", "0x1");
    static final Prop HALF = Prop.integer("half", "Half period", 10, 1, 1_000_000);
    static final Prop EDGE = Prop.choice("edge", "Trigger", "rising", "rising", "falling");
    static final Prop COLOR = Prop.choice("color", "Colour", "red", "red", "green", "yellow", "blue");
    static final Prop RADIX = Prop.choice("radix", "Radix", "hex", "bin", "hex", "dec", "signed");
    public static final Prop TUNNEL_LABEL = Prop.text("label", "Label", "net");
    public static final Prop CIRCUIT = Prop.text("circuit", "Circuit", "");

    private final Map<String, PartType> types = new LinkedHashMap<>();
    private static final PartLibrary STANDARD = createStandard();

    public static PartLibrary standard() { return STANDARD; }

    public void register(PartType t) {
        if (types.putIfAbsent(t.id(), t) != null) throw new IllegalArgumentException("duplicate part type " + t.id());
    }

    public PartType get(String id) { return types.get(id); }

    public Collection<PartType> all() { return Collections.unmodifiableCollection(types.values()); }

    /** Registers a fixed-size part type. */
    public void add(String id, String name, String category, String desc, List<Prop> props,
                    Function<Part, List<Pin>> pins, Function<Part, Component> factory, int w, int h) {
        register(new PartType(id, name, category, desc, props, pins, factory, p -> new Point(w, h)));
    }

    private static int w(Part p) { return WIDTH.intValue(p); }

    private static Component delayed(Component c, Part p) { return c.withDelay(DELAY.intValue(p)); }

    private static PartLibrary createStandard() {
        PartLibrary lib = new PartLibrary();
        for (Gate.Op op : Gate.Op.values()) {
            lib.register(new PartType(op.name(), op.name() + " gate", "Gates", "Bitwise " + op.name() + " of 2–8 inputs.",
                    List.of(WIDTH, INPUTS, DELAY, LABEL),
                    p -> {
                        int n = INPUTS.intValue(p);
                        List<Pin> pins = new ArrayList<>();
                        for (int i = 0; i < n; i++) pins.add(new Pin("in" + i, false, w(p), new Point(0, 2 * i)));
                        pins.add(new Pin("out", true, w(p), new Point(4, n - 1)));
                        return pins;
                    },
                    p -> delayed(new Gate(op, INPUTS.intValue(p), w(p)), p),
                    p -> new Point(4, 2 * (INPUTS.intValue(p) - 1))));
        }
        Function<Part, List<Pin>> unaryPins = p -> List.of(new Pin("in", false, w(p), new Point(0, 1)), new Pin("out", true, w(p), new Point(3, 1)));
        lib.add("NOT", "NOT gate", "Gates", "Inverter.", List.of(WIDTH, DELAY, LABEL), unaryPins, p -> delayed(new Not(w(p)), p), 3, 2);
        lib.add("BUFFER", "Buffer", "Gates", "Non-inverting buffer.", List.of(WIDTH, DELAY, LABEL), unaryPins, p -> delayed(new Buffer(w(p)), p), 3, 2);
        lib.add("TRISTATE", "Tri-state buffer", "Gates", "Drives its input when enable is 1, otherwise Z.", List.of(WIDTH, DELAY, LABEL),
                p -> List.of(new Pin("in", false, w(p), new Point(0, 1)), new Pin("en", false, 1, new Point(2, 2)), new Pin("out", true, w(p), new Point(4, 1))),
                p -> delayed(new TriState(w(p)), p), 4, 2);
        lib.add("CONST", "Constant", "Wiring", "Fixed value (power is 1, ground is 0).", List.of(WIDTH, VALUE, LABEL),
                p -> List.of(new Pin("out", true, w(p), new Point(2, 1))),
                p -> new Constant(Value.of(w(p), parseLong(VALUE.value(p)))), 2, 2);
        lib.add("CLOCK", "Clock", "Inputs", "Square wave, low first, toggling every half period.", List.of(HALF, LABEL),
                p -> List.of(new Pin("out", true, 1, new Point(3, 1))), p -> new Clock(HALF.intValue(p)), 3, 2);
        lib.add("SWITCH", "Switch", "Inputs", "Toggle switch (or a multi-bit input) controlled by the user.", List.of(WIDTH, LABEL),
                p -> List.of(new Pin("out", true, w(p), new Point(3, 1))), p -> new Input(w(p)), 3, 2);
        lib.add("BUTTON", "Push button", "Inputs", "Outputs 1 while pressed.", List.of(LABEL),
                p -> List.of(new Pin("out", true, 1, new Point(3, 1))), p -> new Input(1), 3, 2);
        lib.add("LED", "LED", "Outputs", "Lights when its input is 1.", List.of(COLOR, LABEL),
                p -> List.of(new Pin("in", false, 1, new Point(0, 1))), p -> new Probe(1), 2, 2);
        lib.add("PROBE", "Probe", "Outputs", "Shows the value of a wire or bus.", List.of(WIDTH, RADIX, LABEL),
                p -> List.of(new Pin("in", false, w(p), new Point(0, 1))), p -> new Probe(w(p)), 4, 2);
        lib.add("DFF", "D flip-flop / register", "Memory", "Edge-triggered register with enable and asynchronous reset.",
                List.of(WIDTH, EDGE, LABEL),
                p -> List.of(new Pin("D", false, w(p), new Point(0, 1)), new Pin("CLK", false, 1, new Point(0, 3)),
                        new Pin("EN", false, 1, new Point(2, 4)), new Pin("RST", false, 1, new Point(3, 4)),
                        new Pin("Q", true, w(p), new Point(5, 1))),
                p -> new DFlipFlop(w(p), EDGE.value(p).equals("falling"), 0), 5, 4);
        lib.add(PIN_IN, "Input pin", "Wiring", "Circuit input: a switch at top level, a port inside a subcircuit.", List.of(WIDTH, LABEL),
                p -> List.of(new Pin("out", true, w(p), new Point(2, 0))), null, 2, 1);
        lib.add(PIN_OUT, "Output pin", "Wiring", "Circuit output: a probe at top level, a port inside a subcircuit.", List.of(WIDTH, LABEL),
                p -> List.of(new Pin("in", false, w(p), new Point(0, 0))), null, 2, 1);
        lib.add(TUNNEL, "Tunnel", "Wiring", "Connects to every tunnel with the same label without a wire.", List.of(WIDTH, TUNNEL_LABEL),
                p -> List.of(new Pin("t", false, w(p), new Point(0, 0))), null, 3, 1);
        StandardParts.register(lib);
        return lib;
    }

    /** Parses decimal, 0x hex or 0b binary text. */
    public static long parseLong(String s) {
        String v = s.trim().toLowerCase().replace("_", "");
        try {
            if (v.startsWith("0b")) return Long.parseUnsignedLong(v.substring(2), 2);
            if (v.startsWith("0x")) return Long.parseUnsignedLong(v.substring(2), 16);
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a number: " + s);
        }
    }
}
