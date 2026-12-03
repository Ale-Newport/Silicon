package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.hdl.HdlTranslator;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.logic.parts.Probe;
import io.github.alenewport.silicon.schematic.Elaboration;
import io.github.alenewport.silicon.schematic.Elaborator;
import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.Schematic;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

/**
 * The learning path: small challenges from gates to programs. A circuit challenge starts from a
 * sheet with labelled input and output pins and is checked by simulating the project's main
 * circuit, through every input combination or a scripted clocked sequence; a program challenge
 * starts from a source file and is checked by running it with several inputs, each under an
 * instruction budget. Every challenge has a reference solution that passes its own check.
 */
final class Challenges {
    /** Instructions one program run may take. */
    static final long BUDGET = 5_000_000;
    /** Time steps a circuit may take to settle after an input change before it counts as oscillating. */
    private static final int SETTLE_STEPS = 100_000;
    private static final String CLOCK = "clk";

    record Port(String name, int width) { }

    record Result(boolean passed, String message) {
        static Result pass(String m) { return new Result(true, m); }
        static Result fail(String m) { return new Result(false, m); }
    }

    /** Inputs to change, whether a clock pulse follows, and the outputs expected afterwards. */
    record Step(Map<String, Long> set, boolean clock, Map<String, Long> expect) { }

    sealed interface Challenge permits CircuitChallenge, ProgramChallenge {
        String id();
        String title();
        String description();
    }

    record CircuitChallenge(String id, String title, String description, List<Port> inputs, List<Port> outputs,
                            Set<String> forbidden, List<Step> steps, Supplier<Project> reference) implements Challenge {
        /** A fresh project with the challenge's pins on its main sheet. */
        Project starter() {
            Project p = new Project(title);
            Schematic s = p.addCircuit(new Schematic(id));
            s.setDescription(description);
            p.setMainCircuit(id);
            for (int i = 0; i < inputs.size(); i++) {
                Port port = inputs.get(i);
                s.add(new Part(port.name(), PartLibrary.PIN_IN, new Point(0, 4 * i)).set("label", port.name()).set("width", port.width()));
            }
            for (int i = 0; i < outputs.size(); i++) {
                Port port = outputs.get(i);
                s.add(new Part(port.name(), PartLibrary.PIN_OUT, new Point(36, 4 * i)).set("label", port.name()).set("width", port.width()));
            }
            s.notes().add(new Schematic.Note(new Point(0, -5), title + ": build the circuit between the pins, then press Check in the Learn tab."));
            return p;
        }
    }

    record ProgramChallenge(String id, String title, String description, String file, String starter, String reference,
                            Function<Toolchain.Program, Result> test) implements Challenge { }

    private Challenges() { }

    private static final List<Challenge> ALL = List.of(
            new CircuitChallenge("not-from-nand", "NOT from NAND",
                    "Make y the opposite of a using only NAND gates. Hint: a NAND gate with both inputs tied together.",
                    ports("a"), ports("y"), allBut("NAND"),
                    truthTable(ports("a"), in -> Map.of("y", 1 - in.get("a"))),
                    () -> translate("module not_from_nand(input a, output y);\n  nand g(y, a, a);\nendmodule\n", "not_from_nand")),
            new CircuitChallenge("xor", "XOR from basic gates",
                    "y is 1 when exactly one of a and b is 1. Use AND, OR and NOT gates (no XOR, XNOR or adders).",
                    ports("a", "b"), ports("y"), Set.of("XOR", "XNOR", "HALF_ADDER", "FULL_ADDER", "ADDER", "SUBTRACTOR", "ALU"),
                    truthTable(ports("a", "b"), in -> Map.of("y", in.get("a") ^ in.get("b"))),
                    () -> translate("module xor_gate(input a, input b, output y);\n  assign y = (a & ~b) | (~a & b);\nendmodule\n", "xor_gate")),
            new CircuitChallenge("half-adder", "Half adder",
                    "Add two bits: sum is the low bit of a + b and carry the high bit. Use gates, not the adder parts.",
                    ports("a", "b"), ports("sum", "carry"), Set.of("HALF_ADDER", "FULL_ADDER", "ADDER", "SUBTRACTOR", "ALU"),
                    truthTable(ports("a", "b"), in -> Map.of("sum", (in.get("a") + in.get("b")) & 1, "carry", (in.get("a") + in.get("b")) >> 1)),
                    () -> translate("module half_adder(input a, input b, output sum, output carry);\n  assign sum = a ^ b;\n  assign carry = a & b;\nendmodule\n", "half_adder")),
            new CircuitChallenge("full-adder", "Full adder",
                    "Add three bits a + b + cin into sum and cout. Gates and Half adder parts are allowed (two half adders and an OR gate do it).",
                    ports("a", "b", "cin"), ports("sum", "cout"), Set.of("FULL_ADDER", "ADDER", "SUBTRACTOR", "ALU"),
                    truthTable(ports("a", "b", "cin"), in -> {
                        long t = in.get("a") + in.get("b") + in.get("cin");
                        return Map.of("sum", t & 1, "cout", t >> 1);
                    }),
                    () -> translate("""
                            module full_adder(input a, input b, input cin, output sum, output cout);
                              assign sum = a ^ b ^ cin;
                              assign cout = (a & b) | (cin & (a ^ b));
                            endmodule
                            """, "full_adder")),
            new CircuitChallenge("adder-4", "4-bit adder",
                    "Add the 4-bit numbers a and b and the carry cin: sum gets the low 4 bits, cout the carry out. Split the buses "
                            + "with Splitters, chain four Full adders and join the sum bits with a Joiner (no Adder or ALU parts).",
                    List.of(new Port("a", 4), new Port("b", 4), new Port("cin", 1)), List.of(new Port("sum", 4), new Port("cout", 1)),
                    Set.of("ADDER", "SUBTRACTOR", "ALU"),
                    truthTable(List.of(new Port("a", 4), new Port("b", 4), new Port("cin", 1)), in -> {
                        long t = in.get("a") + in.get("b") + in.get("cin");
                        return Map.of("sum", t & 15, "cout", t >> 4);
                    }),
                    Challenges::adder4),
            new CircuitChallenge("mux", "Multiplexer",
                    "y follows a while sel is 0 and b while sel is 1. Use gates, not the Multiplexer part.",
                    ports("a", "b", "sel"), ports("y"), Set.of("MUX", "DEMUX"),
                    truthTable(ports("a", "b", "sel"), in -> Map.of("y", in.get("sel") == 0 ? in.get("a") : in.get("b"))),
                    () -> translate("module mux2(input a, input b, input sel, output y);\n  assign y = (a & ~sel) | (b & sel);\nendmodule\n", "mux2")),
            new CircuitChallenge("d-latch", "D latch",
                    "While en is 1, q follows d; while en is 0, q keeps its last value. Build it from gates with feedback "
                            + "(four NAND gates and a NOT gate work), not from latch or flip-flop parts.",
                    ports("d", "en"), ports("q"), Set.of("D_LATCH", "SR_LATCH", "DFF", "JK_FF", "T_FF", "COUNTER", "SHIFT_REGISTER", "RAM"),
                    latchSteps(),
                    () -> translate("""
                            module d_latch(input d, input en, output q);
                              wire dn, s, r, qn;
                              not g0(dn, d);
                              nand g1(s, d, en);
                              nand g2(r, dn, en);
                              nand g3(q, s, qn);
                              nand g4(qn, r, q);
                            endmodule
                            """, "d_latch")),
            new CircuitChallenge("register", "Register with load and clear",
                    "A 4-bit register: on each rising edge of clk, q becomes 0 if clr is 1, else d if load is 1, and otherwise keeps "
                            + "its value. Nothing changes between clock edges. Use a D flip-flop (which powers up as 0) and gates.",
                    List.of(new Port(CLOCK, 1), new Port("load", 1), new Port("clr", 1), new Port("d", 4)), List.of(new Port("q", 4)),
                    Set.of("COUNTER", "SHIFT_REGISTER", "RAM"), registerSteps(), Challenges::register),
            new CircuitChallenge("counter", "4-bit counter",
                    "q counts up by one on each rising edge of clk while en is 1, wrapping from 15 to 0, and holds while en is 0. "
                            + "It starts at 0. Use D flip-flops with an adder or gates, not the Counter part.",
                    List.of(new Port(CLOCK, 1), new Port("en", 1)), List.of(new Port("q", 4)),
                    Set.of("COUNTER"), counterSteps(), Challenges::counter),
            new ProgramChallenge("sum-array", "Sum an array (assembly)",
                    "In RISC-V assembly, return from main the sum of the first count words of array. The checker writes its own "
                            + "count (0 to 16) and numbers into the program before running it.",
                    "sum.s", """
                    # Return from main the sum of the first `count` words of `array`.
                    # The checker overwrites count and array (up to 16 words) before each run.
                            .data
                            .globl count
                            .globl array
                    count:  .word 5
                    array:  .word 3, 1, 4, 1, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0

                            .text
                            .globl main
                    main:
                            # Hint: la t0, count / lw t1, 0(t0) loads count; la t2, array points at the words.
                            li a0, 0                # replace with the sum
                            ret
                    """, """
                    # Return from main the sum of the first `count` words of `array`.
                            .data
                            .globl count
                            .globl array
                    count:  .word 5
                    array:  .word 3, 1, 4, 1, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0

                            .text
                            .globl main
                    main:
                            la t0, count
                            lw t1, 0(t0)            # words left
                            la t2, array            # next word
                            li a0, 0                # running sum
                    loop:
                            beqz t1, done
                            lw t3, 0(t2)
                            add a0, a0, t3
                            addi t2, t2, 4
                            addi t1, t1, -1
                            j loop
                    done:
                            ret
                    """, Challenges::sumArray),
            new ProgramChallenge("fibonacci", "Fibonacci (SiliconC)",
                    "In SiliconC, return from main the n-th Fibonacci number: fib(0) = 0, fib(1) = 1 and fib(n) = fib(n-1) + fib(n-2). "
                            + "The checker sets the global n to values from 0 to 23.",
                    "fib.sc", """
                    // Return the n-th Fibonacci number from main: fib(0) = 0, fib(1) = 1,
                    // fib(n) = fib(n-1) + fib(n-2). The checker sets n to values from 0 to 23.
                    int n = 10;

                    int main() {
                        return 0;
                    }
                    """, """
                    // Return the n-th Fibonacci number from main: fib(0) = 0, fib(1) = 1,
                    // fib(n) = fib(n-1) + fib(n-2). The checker sets n to values from 0 to 23.
                    int n = 10;

                    int main() {
                        int a = 0;
                        int b = 1;
                        for (int i = 0; i < n; i++) {
                            int next = a + b;
                            a = b;
                            b = next;
                        }
                        return a;
                    }
                    """, Challenges::fibonacci),
            new ProgramChallenge("reverse", "Reverse a line (SiliconC)",
                    "In SiliconC, read one line from the console (up to 80 characters, ended by a newline) and print it backwards "
                            + "followed by a newline. Type into the Console to try it.",
                    "reverse.sc", """
                    // Read one line (at most 80 characters, ended by '\\n') with getchar
                    // and print it backwards with putchar, followed by '\\n'.
                    extern int getchar();
                    extern int putchar(int c);

                    int main() {
                        return 0;
                    }
                    """, """
                    // Read one line (at most 80 characters, ended by '\\n') with getchar
                    // and print it backwards with putchar, followed by '\\n'.
                    extern int getchar();
                    extern int putchar(int c);

                    char line[80];

                    int main() {
                        int n = 0;
                        while (1) {
                            int c = getchar();
                            if (c == '\\n') break;
                            if (n < 80) {
                                line[n] = c;
                                n++;
                            }
                        }
                        while (n > 0) {
                            n--;
                            putchar(line[n]);
                        }
                        putchar('\\n');
                        return 0;
                    }
                    """, Challenges::reverse));

    /** Every challenge, in learning order. */
    static List<Challenge> all() { return ALL; }

    static Challenge byId(String id) {
        return ALL.stream().filter(c -> c.id().equals(id)).findFirst().orElse(null);
    }

    // ---- circuits -----------------------------------------------------------------------------

    /** Checks the main circuit of {@code p} (which the caller must not share with the UI). */
    static Result check(CircuitChallenge c, Project p) {
        Schematic main = p.mainCircuit() == null ? null : p.circuit(p.mainCircuit());
        if (main == null) return Result.fail("The project has no main circuit.");
        String bad = forbiddenPart(c, p, main, new HashSet<>());
        if (bad != null) return Result.fail(bad);
        Map<String, Part> inPins = pins(main, PartLibrary.PIN_IN), outPins = pins(main, PartLibrary.PIN_OUT);
        for (Port port : c.inputs()) {
            String err = checkPin(inPins.get(port.name()), port, "input");
            if (err != null) return Result.fail(err);
        }
        for (Port port : c.outputs()) {
            String err = checkPin(outPins.get(port.name()), port, "output");
            if (err != null) return Result.fail(err);
        }
        Elaboration e;
        try {
            e = Elaborator.elaborate(p, p.mainCircuit(), PartLibrary.standard());
        } catch (IllegalArgumentException ex) {
            return Result.fail("The circuit cannot be simulated: " + ex.getMessage());
        }
        if (!e.diagnostics().isEmpty()) return Result.fail("Fix this problem first: " + e.diagnostics().getFirst().message()
                + (e.diagnostics().getFirst().partId() == null ? "" : " (part " + e.diagnostics().getFirst().partId() + ")"));
        Map<String, Input> in = new LinkedHashMap<>();
        for (Port port : c.inputs()) {
            Input x = e.inputs().get(inPins.get(port.name()).id());
            if (x == null) return Result.fail("Input \"" + port.name() + "\" is not connected to anything.");
            in.put(port.name(), x);
        }
        Map<String, Probe> out = new LinkedHashMap<>();
        for (Port port : c.outputs()) {
            if (!(e.component(outPins.get(port.name()).id()) instanceof Probe x)) return Result.fail("Output \"" + port.name() + "\" is not connected to anything.");
            out.put(port.name(), x);
        }

        Simulator sim = new Simulator(e.netlist());
        Map<String, Long> now = new LinkedHashMap<>();
        for (Port port : c.inputs()) now.put(port.name(), 0L);
        String where = "at power-up";
        try {
            in.values().forEach(x -> x.set(sim, 0));
            sim.settle(SETTLE_STEPS);
            for (Step s : c.steps()) {
                now.putAll(s.set());
                where = describe(now, s.clock());
                for (var en : s.set().entrySet()) in.get(en.getKey()).set(sim, en.getValue());
                sim.settle(SETTLE_STEPS);
                if (s.clock()) {
                    in.get(CLOCK).set(sim, 1);
                    sim.settle(SETTLE_STEPS);
                    in.get(CLOCK).set(sim, 0);
                    sim.settle(SETTLE_STEPS);
                }
                for (Port port : c.outputs()) {
                    Long want = s.expect().get(port.name());
                    if (want == null) continue;
                    Value v = out.get(port.name()).value();
                    if (v.isAllZ()) return Result.fail("Output \"" + port.name() + "\" is not driven by anything: connect it to your circuit.");
                    if (!v.isFullyKnown() || v.asLong() != want)
                        return Result.fail("With " + where + ": " + port.name() + " should be " + want + " but is "
                                + (v.isFullyKnown() ? Long.toString(v.asLong()) : "unknown (" + v + ")") + ".");
                }
            }
        } catch (SimulationException ex) {
            return Result.fail("With " + where + " the circuit never settles: it oscillates.");
        }
        return Result.pass("Correct! All " + c.steps().size() + " checks passed.");
    }

    private static String describe(Map<String, Long> inputs, boolean clock) {
        String s = inputs.entrySet().stream().filter(en -> !en.getKey().equals(CLOCK))
                .map(en -> en.getKey() + "=" + en.getValue()).collect(Collectors.joining(" "));
        return clock ? s + " and a clock pulse" : s;
    }

    private static String checkPin(Part pin, Port port, String kind) {
        if (pin == null) return "Add an " + kind + " pin labelled \"" + port.name() + "\" to the main circuit.";
        int w = PartLibrary.WIDTH.intValue(pin);
        if (w != port.width()) return "The " + kind + " pin \"" + port.name() + "\" must be " + port.width() + " bit" + (port.width() == 1 ? "" : "s") + " wide, not " + w + ".";
        return null;
    }

    private static Map<String, Part> pins(Schematic s, String type) {
        Map<String, Part> m = new LinkedHashMap<>();
        for (Part p : Project.ports(s, type)) m.putIfAbsent(Project.portName(p), p);
        return m;
    }

    /** The first part the challenge does not allow on the main circuit or any subcircuit it uses, as a message. */
    private static String forbiddenPart(CircuitChallenge c, Project p, Schematic s, Set<String> seen) {
        if (!seen.add(s.name())) return null;
        for (Part part : s.parts()) {
            if (c.forbidden().contains(part.type())) {
                PartType t = PartLibrary.standard().get(part.type());
                return "This challenge does not allow the " + (t == null ? part.type() : t.name()) + " part"
                        + (s.name().equals(p.mainCircuit()) ? "" : " (on sheet \"" + s.name() + "\")") + ". Build it from simpler parts.";
            }
            if (part.type().equals(PartLibrary.SUB)) {
                Schematic child = p.circuit(PartLibrary.CIRCUIT.value(part));
                if (child != null) {
                    String bad = forbiddenPart(c, p, child, seen);
                    if (bad != null) return bad;
                }
            }
        }
        return null;
    }

    private static List<Port> ports(String... names) {
        return Arrays.stream(names).map(n -> new Port(n, 1)).toList();
    }

    /** Every library part except wiring, ports, subcircuits and {@code allowed}. */
    private static Set<String> allBut(String... allowed) {
        Set<String> keep = new HashSet<>(List.of(allowed));
        keep.addAll(List.of(PartLibrary.PIN_IN, PartLibrary.PIN_OUT, PartLibrary.TUNNEL, PartLibrary.SUB));
        return PartLibrary.standard().all().stream().map(PartType::id).filter(id -> !keep.contains(id)).collect(Collectors.toUnmodifiableSet());
    }

    /** One step per input combination, each checking every output. */
    private static List<Step> truthTable(List<Port> inputs, Function<Map<String, Long>, Map<String, Long>> f) {
        int bits = inputs.stream().mapToInt(Port::width).sum();
        List<Step> steps = new ArrayList<>();
        for (long v = 0; v < 1L << bits; v++) {
            Map<String, Long> set = new LinkedHashMap<>();
            long rest = v;
            for (Port p : inputs) {
                set.put(p.name(), rest & Value.mask(p.width()));
                rest >>>= p.width();
            }
            steps.add(new Step(set, false, f.apply(set)));
        }
        return steps;
    }

    /** Changes one input at a time, so the check never depends on which of two simultaneous changes wins. */
    private static List<Step> latchSteps() {
        List<Step> steps = new ArrayList<>();
        long d = 0, en = 0, q = 0;
        for (String change : "en1 d1 d0 d1 en0 d0 d1 en1 d0 en0 d1 d0".split(" ")) {
            String name = change.substring(0, change.length() - 1);
            long v = change.charAt(change.length() - 1) - '0';
            if (name.equals("d")) d = v;
            else en = v;
            if (en == 1) q = d;
            steps.add(new Step(Map.of(name, v), false, Map.of("q", q)));
        }
        return steps;
    }

    private static List<Step> registerSteps() {
        long[][] script = {{0, 0, 9}, {1, 0, 5}, {0, 0, 12}, {1, 0, 12}, {1, 1, 7}, {1, 0, 15}, {0, 1, 3}, {0, 0, 6}, {1, 0, 10}};
        List<Step> steps = new ArrayList<>();
        long q = 0;
        for (long[] s : script) {
            Map<String, Long> set = Map.of("load", s[0], "clr", s[1], "d", s[2]);
            steps.add(new Step(set, false, Map.of("q", q)));
            q = s[1] == 1 ? 0 : s[0] == 1 ? s[2] : q;
            steps.add(new Step(Map.of(), true, Map.of("q", q)));
        }
        return steps;
    }

    private static List<Step> counterSteps() {
        List<Step> steps = new ArrayList<>();
        steps.add(new Step(Map.of(), true, Map.of("q", 0L)));
        steps.add(new Step(Map.of("en", 1L), false, Map.of("q", 0L)));
        for (int i = 1; i <= 18; i++) steps.add(new Step(Map.of(), true, Map.of("q", (long) (i & 15))));
        steps.add(new Step(Map.of("en", 0L), true, Map.of("q", 2L)));
        steps.add(new Step(Map.of(), true, Map.of("q", 2L)));
        steps.add(new Step(Map.of("en", 1L), true, Map.of("q", 3L)));
        return steps;
    }

    // ---- reference circuits -------------------------------------------------------------------

    private static Project translate(String verilog, String top) {
        return HdlTranslator.translate(top + ".v", verilog, top);
    }

    /** The challenge's starting sheet; references add parts to it. */
    private static Project start(String id) {
        return ((CircuitChallenge) byId(id)).starter();
    }

    /**
     * Adds {@code part} with a tunnel on each named pin ({@code "pin=net"}), so pins on the same
     * net connect by label without routed wires.
     */
    private static void place(Schematic s, Part part, String... pinNets) {
        s.add(part);
        PartType t = PartLibrary.standard().get(part.type());
        for (String pn : pinNets) {
            String[] kv = pn.split("=");
            PartType.Pin pin = t.pins(part).stream().filter(x -> x.name().equals(kv[0])).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(part.type() + " has no pin " + kv[0]));
            s.add(new Part(s.newId("t"), PartLibrary.TUNNEL, part.pinPosition(pin.offset()))
                    .set("label", kv[1]).set("width", pin.width()).mirror(!pin.output()));
        }
    }

    private static Schematic mainOf(Project p) { return p.circuit(p.mainCircuit()); }

    /** Tunnels on the starter's own pins, named after the ports. */
    private static void tunnelPorts(Schematic s) {
        for (Part pin : List.copyOf(s.parts())) {
            PartType t = PartLibrary.standard().get(pin.type());
            PartType.Pin pp = t.pins(pin).getFirst();
            s.add(new Part(s.newId("t"), PartLibrary.TUNNEL, pin.pinPosition(pp.offset()))
                    .set("label", Project.portName(pin)).set("width", pp.width()).mirror(!pp.output()));
        }
    }

    private static Project adder4() {
        Project p = start("adder-4");
        Schematic s = mainOf(p);
        tunnelPorts(s);
        place(s, new Part("split_a", "SPLITTER", new Point(8, 20)).set("fields", "1,1,1,1"), "bus=a", "f0=a0", "f1=a1", "f2=a2", "f3=a3");
        place(s, new Part("split_b", "SPLITTER", new Point(8, 34)).set("fields", "1,1,1,1"), "bus=b", "f0=b0", "f1=b1", "f2=b2", "f3=b3");
        for (int i = 0; i < 4; i++)
            place(s, new Part("fa" + i, "FULL_ADDER", new Point(24, 20 + 10 * i)),
                    "a=a" + i, "b=b" + i, "cin=" + (i == 0 ? "cin" : "c" + i), "sum=s" + i, "carry=" + (i == 3 ? "cout" : "c" + (i + 1)));
        place(s, new Part("join", "JOINER", new Point(40, 20)).set("fields", "1,1,1,1"), "f0=s0", "f1=s1", "f2=s2", "f3=s3", "bus=sum");
        return p;
    }

    private static Project register() {
        Project p = start("register");
        Schematic s = mainOf(p);
        tunnelPorts(s);
        place(s, new Part("not_clr", "NOT", new Point(8, 24)), "in=clr", "out=keep");
        place(s, new Part("wide", "BIT_EXTENDER", new Point(18, 24)).set("inWidth", 1).set("outWidth", 4).set("signed", "signed"), "in=keep", "out=mask");
        place(s, new Part("gate_d", "AND", new Point(30, 24)).set("width", 4), "in0=d", "in1=mask", "out=next");
        place(s, new Part("write_en", "OR", new Point(30, 34)), "in0=load", "in1=clr", "out=write");
        place(s, new Part("reg", "DFF", new Point(42, 24)).set("width", 4), "D=next", "CLK=clk", "EN=write", "Q=q");
        s.add(new Part("no_reset", "GROUND", new Point(44, 28)));
        return p;
    }

    private static Project counter() {
        Project p = start("counter");
        Schematic s = mainOf(p);
        tunnelPorts(s);
        place(s, new Part("one", "CONST", new Point(8, 24)).set("width", 4).set("value", "0x1"), "out=one");
        place(s, new Part("zero", "CONST", new Point(8, 30)).set("value", "0x0"), "out=zero");
        place(s, new Part("inc", "ADDER", new Point(18, 24)).set("width", 4), "a=q", "b=one", "cin=zero", "sum=next");
        place(s, new Part("count", "DFF", new Point(32, 24)).set("width", 4), "D=next", "CLK=clk", "EN=en", "Q=q");
        s.add(new Part("no_reset", "GROUND", new Point(34, 28)));
        return p;
    }

    // ---- programs -----------------------------------------------------------------------------

    /** Builds and tests the text of a program challenge. */
    static Result check(ProgramChallenge c, String text) {
        Toolchain.Build b = Toolchain.build(new Toolchain.SourceFile(c.file(), SourceLang.ofFile(c.file()), text, null));
        if (!b.ok()) return Result.fail("It does not build yet: " + b.diagnostics().getFirst());
        return c.test().apply(b.program());
    }

    /** Runs {@code t} to the end; null when it exited, else what went wrong. */
    private static String finish(Target t, String input) {
        return switch (Target.runToEnd(t, input, BUDGET)) {
            case HALTED -> null;
            case FAULT -> "it crashed: " + t.fault();
            case WAITING_INPUT -> "it is still waiting for console input";
            case BUDGET, BREAKPOINT -> "it did not finish within " + BUDGET + " instructions (an endless loop?)";
        };
    }

    private static Result sumArray(Toolchain.Program p) {
        long[][] cases = {{3, 1, 4, 1, 5}, {}, {42}, LongStream.rangeClosed(1, 16).toArray(), {1000, 2000, 3000, 7}};
        for (long[] a : cases) {
            Target t = Target.load(p);
            try {
                t.poke("count", new long[]{a.length});
                t.poke("array", a);
            } catch (IllegalArgumentException e) {
                return Result.fail("Keep the count and array labels: " + e.getMessage() + ".");
            }
            String what = "With count = " + a.length + " and array " + Arrays.toString(a);
            String problem = finish(t, null);
            if (problem != null) return Result.fail(what + ", " + problem + ".");
            long sum = LongStream.of(a).sum();
            if (t.exitCode() != sum) return Result.fail(what + ", main returned " + t.exitCode() + " instead of " + sum + ".");
        }
        return Result.pass("Correct! The sum is right for all " + cases.length + " arrays.");
    }

    private static Result fibonacci(Toolchain.Program p) {
        int[] ns = {0, 1, 2, 3, 10, 20, 23};
        for (int n : ns) {
            Target t = Target.load(p);
            try {
                t.poke("n", new long[]{n});
            } catch (IllegalArgumentException e) {
                return Result.fail("Keep the global variable n: " + e.getMessage() + ".");
            }
            String problem = finish(t, null);
            if (problem != null) return Result.fail("With n = " + n + ", " + problem + ".");
            long a = 0, b = 1;
            for (int i = 0; i < n; i++) {
                long next = a + b;
                a = b;
                b = next;
            }
            if (t.exitCode() != a) return Result.fail("With n = " + n + ", main returned " + t.exitCode() + " instead of " + a + ".");
        }
        return Result.pass("Correct! fib(n) is right for n = " + Arrays.toString(ns) + ".");
    }

    private static Result reverse(Toolchain.Program p) {
        String[] lines = {"hello", "Silicon", "a", "", "racecar 2026!", "x".repeat(40) + "y".repeat(40)};
        for (String line : lines) {
            Target t = Target.load(p);
            String problem = finish(t, line + "\n");
            if (problem != null) return Result.fail("With the line \"" + line + "\", " + problem + ".");
            String want = new StringBuilder(line).reverse().toString(), got = t.takeOutput();
            if (!got.equals(want + "\n") && !got.equals(want))
                return Result.fail("For \"" + line + "\" it printed \"" + got.replace("\n", "\\n") + "\" instead of \"" + want + "\\n\".");
        }
        return Result.pass("Correct! All " + lines.length + " lines came out reversed.");
    }
}
