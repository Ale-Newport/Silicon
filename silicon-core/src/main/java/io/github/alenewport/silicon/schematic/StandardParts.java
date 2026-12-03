package io.github.alenewport.silicon.schematic;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.*;
import io.github.alenewport.silicon.schematic.PartType.Pin;
import io.github.alenewport.silicon.schematic.PartType.Prop;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Registers the RTL, memory, arithmetic, switch-level and display parts. Pin layout is derived
 * from the simulation component itself (inputs down the left edge, outputs down the right), so a
 * part's pins can never disagree with its model.
 */
final class StandardParts {
    static final Prop SEL = Prop.integer("select", "Select bits", 1, 1, 6);
    static final Prop SIGNED = Prop.choice("signed", "Arithmetic", "unsigned", "unsigned", "signed");
    static final Prop SHIFT = Prop.choice("kind", "Shift", "SHL", "SHL", "SHR", "SRA", "ROL", "ROR");
    static final Prop FIELDS = Prop.text("fields", "Field widths (LSB first)", "4,4");
    static final Prop IN_WIDTH = Prop.integer("inWidth", "Input width", 8, 1, 64);
    static final Prop OUT_WIDTH = Prop.integer("outWidth", "Output width", 16, 1, 64);
    static final Prop ADDR = Prop.integer("addrBits", "Address bits", 4, 1, 20);
    static final Prop DATA = Prop.integer("dataBits", "Data bits", 8, 1, 64);
    static final Prop CONTENTS = Prop.text("contents", "Contents (hex words)", "");

    private StandardParts() { }

    private static int w(Part p) { return PartLibrary.WIDTH.intValue(p); }

    private static boolean signed(Part p) { return SIGNED.value(p).equals("signed"); }

    private static List<String> seq(String prefix, int n) {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(prefix + i);
        return l;
    }

    private static List<String> names(String... n) { return Arrays.asList(n); }

    static int[] fields(Part p) {
        String[] parts = FIELDS.value(p).split(",");
        if (parts.length < 1 || parts.length > 64) throw new IllegalArgumentException("fields: 1..64 comma-separated widths");
        int[] f = new int[parts.length];
        int sum = 0;
        for (int i = 0; i < f.length; i++) {
            try {
                f[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("fields: '" + parts[i].trim() + "' is not a width");
            }
            if (f[i] < 1 || f[i] > 64) throw new IllegalArgumentException("fields: widths must be 1..64");
            sum += f[i];
        }
        if (sum > 64) throw new IllegalArgumentException("fields: total width " + sum + " exceeds 64");
        return f;
    }

    static long[] contents(Part p) {
        String s = CONTENTS.value(p).trim();
        if (s.isEmpty()) return new long[0];
        String[] words = s.split("[\\s,]+");
        if (words.length > (1 << ADDR.intValue(p))) throw new IllegalArgumentException("contents: more words than addresses");
        long[] out = new long[words.length];
        for (int i = 0; i < words.length; i++) {
            try {
                out[i] = Long.parseUnsignedLong(words[i].replaceFirst("^0[xX]", ""), 16);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("contents: '" + words[i] + "' is not a hex word");
            }
        }
        return out;
    }

    /** Box layout from the component's own pin widths; names may be shorter than the pin count. */
    private static void box(PartLibrary lib, String id, String name, String category, String desc, List<Prop> props,
                            Function<Part, Component> make, Function<Part, List<String>> inNames, Function<Part, List<String>> outNames) {
        Function<Part, List<Pin>> pins = p -> {
            Component c = make.apply(p);
            List<String> in = inNames.apply(p), out = outNames.apply(p);
            int width = boxWidth(c);
            List<Pin> l = new ArrayList<>();
            for (int i = 0; i < c.inputCount(); i++)
                l.add(new Pin(i < in.size() ? in.get(i) : "in" + i, false, c.inputWidth(i), new Point(0, 2 * i + 1)));
            for (int i = 0; i < c.outputCount(); i++)
                l.add(new Pin(i < out.size() ? out.get(i) : "out" + i, true, c.outputWidth(i), new Point(width, 2 * i + 1)));
            return l;
        };
        Function<Part, Point> size = p -> {
            Component c = make.apply(p);
            return new Point(boxWidth(c), 2 * Math.max(1, Math.max(c.inputCount(), c.outputCount())));
        };
        lib.register(new PartType(id, name, category, desc, props, pins, make, size));
    }

    private static int boxWidth(Component c) { return c.outputCount() == 0 || c.inputCount() == 0 ? 4 : 6; }

    static void register(PartLibrary lib) {
        Prop W = PartLibrary.WIDTH, L = PartLibrary.LABEL;
        // Routing
        box(lib, "MUX", "Multiplexer", "Routing", "Selects one of 2^n data inputs.", List.of(SEL, W, L),
                p -> new Mux(SEL.intValue(p), w(p)), p -> { var l = seq("d", 1 << SEL.intValue(p)); l.add("sel"); return l; }, p -> names("y"));
        box(lib, "DEMUX", "Demultiplexer", "Routing", "Routes its input to one of 2^n outputs; others are 0.", List.of(SEL, W, L),
                p -> new Demux(SEL.intValue(p), w(p)), p -> names("d", "sel"), p -> seq("y", 1 << SEL.intValue(p)));
        box(lib, "DECODER", "Decoder", "Routing", "One-hot decoder with enable (unconnected enable = 1).", List.of(SEL, L),
                p -> new Decoder(SEL.intValue(p)), p -> names("sel", "en"), p -> seq("y", 1 << SEL.intValue(p)));
        box(lib, "PRIORITY_ENCODER", "Priority encoder", "Routing", "Index of the highest set input, plus a valid flag.", List.of(SEL, L),
                p -> new PriorityEncoder(SEL.intValue(p)), p -> seq("i", 1 << SEL.intValue(p)), p -> names("index", "valid"));
        box(lib, "SPLITTER", "Splitter", "Wiring", "Splits a bus into fields (LSB field first).", List.of(FIELDS, L),
                p -> new Splitter(fields(p)).withDelay(0), p -> names("bus"), p -> seq("f", fields(p).length));
        box(lib, "JOINER", "Joiner", "Wiring", "Joins fields into a bus (LSB field first).", List.of(FIELDS, L),
                p -> new Joiner(fields(p)).withDelay(0), p -> seq("f", fields(p).length), p -> names("bus"));
        box(lib, "BIT_EXTENDER", "Bit extender", "Wiring", "Zero/sign-extends or truncates a bus.", List.of(IN_WIDTH, OUT_WIDTH, SIGNED, L),
                p -> new BitExtender(IN_WIDTH.intValue(p), OUT_WIDTH.intValue(p), signed(p)).withDelay(0), p -> names("in"), p -> names("out"));
        // Arithmetic
        box(lib, "HALF_ADDER", "Half adder", "Arithmetic", "Adds two bits.", List.of(L),
                p -> new HalfAdder(), p -> names("a", "b"), p -> names("sum", "carry"));
        box(lib, "FULL_ADDER", "Full adder", "Arithmetic", "Adds two bits and a carry.", List.of(L),
                p -> new FullAdder(), p -> names("a", "b", "cin"), p -> names("sum", "carry"));
        box(lib, "ADDER", "Adder", "Arithmetic", "n-bit adder with carry in/out.", List.of(W, L),
                p -> new Adder(w(p)), p -> names("a", "b", "cin"), p -> names("sum", "cout"));
        box(lib, "SUBTRACTOR", "Subtractor", "Arithmetic", "n-bit subtractor with borrow in/out.", List.of(W, L),
                p -> new Subtractor(w(p)), p -> names("a", "b", "bin"), p -> names("diff", "bout"));
        box(lib, "MULTIPLIER", "Multiplier", "Arithmetic", "Full-width product (low and high halves).", List.of(W, SIGNED, L),
                p -> new Multiplier(w(p), signed(p)), p -> names("a", "b"), p -> names("lo", "hi"));
        box(lib, "DIVIDER", "Divider", "Arithmetic", "Quotient and remainder; RISC-V rules for division by zero.", List.of(W, SIGNED, L),
                p -> new Divider(w(p), signed(p)), p -> names("a", "b"), p -> names("q", "r", "div0"));
        box(lib, "SHIFTER", "Shifter", "Arithmetic", "Shift or rotate by a variable amount.", List.of(W, SHIFT, L),
                p -> new Shifter(w(p), Shifter.Kind.valueOf(SHIFT.value(p))), p -> names("in", "amount"), p -> names("out"));
        box(lib, "NEGATOR", "Negator", "Arithmetic", "Two's-complement negation.", List.of(W, L),
                p -> new Negator(w(p)), p -> names("a"), p -> names("-a"));
        box(lib, "COMPARATOR", "Comparator", "Arithmetic", "Equal / less-than / greater-than.", List.of(W, SIGNED, L),
                p -> new Comparator(w(p), signed(p)), p -> names("a", "b"), p -> names("eq", "lt", "gt"));
        box(lib, "ALU", "ALU", "Arithmetic", "Arithmetic logic unit with flags (op codes in docs/logic.md).", List.of(W, L),
                p -> new Alu(w(p)), p -> names("a", "b", "op"), p -> names("y", "zero", "neg", "carry", "ovf"));
        // Memory
        box(lib, "SR_LATCH", "SR latch", "Memory", "Set/reset latch.", List.of(L),
                p -> new SrLatch(), p -> names("S", "R"), p -> names("Q", "Q'"));
        box(lib, "D_LATCH", "D latch", "Memory", "Transparent while EN is 1.", List.of(W, L),
                p -> new DLatch(w(p)), p -> names("D", "EN"), p -> names("Q", "Q'"));
        box(lib, "JK_FF", "JK flip-flop", "Memory", "Rising-edge JK flip-flop.", List.of(L),
                p -> new JkFlipFlop(), p -> names("J", "K", "CLK"), p -> names("Q", "Q'"));
        box(lib, "T_FF", "T flip-flop", "Memory", "Toggles on rising edges while T is 1.", List.of(L),
                p -> new TFlipFlop(), p -> names("T", "CLK"), p -> names("Q", "Q'"));
        box(lib, "COUNTER", "Counter", "Memory", "Up/down counter with load, enable and async reset.", List.of(W, L),
                p -> new Counter(w(p)), p -> names("CLK", "EN", "UP", "LOAD", "D", "RST"), p -> names("Q", "carry"));
        box(lib, "SHIFT_REGISTER", "Shift register", "Memory", "Shifts towards the MSB; serial in enters bit 0.", List.of(W, L),
                p -> new ShiftRegister(w(p)), p -> names("CLK", "EN", "SIN", "LOAD", "D"), p -> names("Q"));
        box(lib, "RAM", "RAM", "Memory", "Synchronous write, asynchronous read.", List.of(ADDR, DATA, L),
                p -> new Ram(ADDR.intValue(p), DATA.intValue(p)), p -> names("addr", "din", "we", "CLK"), p -> names("dout"));
        box(lib, "ROM", "ROM", "Memory", "Read-only memory initialised from hex words.", List.of(ADDR, DATA, CONTENTS, L),
                p -> new Rom(ADDR.intValue(p), DATA.intValue(p), contents(p)), p -> names("addr"), p -> names("data"));
        // Switch level
        box(lib, "NMOS", "NMOS transistor", "Transistors", "Conducts source to drain while the gate is 1.", List.of(L),
                p -> new Nmos(), p -> names("gate", "source"), p -> names("drain"));
        box(lib, "PMOS", "PMOS transistor", "Transistors", "Conducts source to drain while the gate is 0.", List.of(L),
                p -> new Pmos(), p -> names("gate", "source"), p -> names("drain"));
        for (boolean up : new boolean[]{true, false}) {
            String id = up ? "PULL_UP" : "PULL_DOWN";
            lib.register(new PartType(id, up ? "Pull-up resistor" : "Pull-down resistor", "Transistors",
                    "Weakly drives an otherwise undriven net to " + (up ? "1." : "0."), List.of(W, L),
                    p -> List.of(new Pin("net", false, w(p), new Point(0, 1)), new Pin("net", true, w(p), new Point(0, 1))),
                    p -> new PullResistor(w(p), up), p -> new Point(2, 2)));
        }
        lib.add("POWER", "Power (1)", "Transistors", "Logic 1 supply rail.", List.of(L),
                p -> List.of(new Pin("out", true, 1, new Point(1, 2))), p -> new Constant(Value.ONE), 2, 2);
        lib.add("GROUND", "Ground (0)", "Transistors", "Logic 0 rail.", List.of(L),
                p -> List.of(new Pin("out", true, 1, new Point(1, 0))), p -> new Constant(Value.ZERO), 2, 2);
        // Displays
        box(lib, "SEVEN_SEG_DECODER", "7-segment decoder", "Outputs", "Hex digit to segments a-g (bit 0 = a).", List.of(L),
                p -> new SevenSegmentDecoder(), p -> names("digit"), p -> names("seg"));
        box(lib, "SEVEN_SEG", "7-segment display", "Outputs", "Lights segments a-g (bit 0 = a).", List.of(L),
                p -> new SevenSegmentDisplay(), p -> names("seg"), p -> names());
    }
}
