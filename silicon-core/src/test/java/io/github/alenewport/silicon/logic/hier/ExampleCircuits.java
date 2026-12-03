package io.github.alenewport.silicon.logic.hier;

import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Adder;
import io.github.alenewport.silicon.logic.parts.Constant;
import io.github.alenewport.silicon.logic.parts.Counter;
import io.github.alenewport.silicon.logic.parts.DFlipFlop;
import io.github.alenewport.silicon.logic.parts.Gate;
import io.github.alenewport.silicon.logic.parts.Joiner;
import io.github.alenewport.silicon.logic.parts.Splitter;

/** Structural and behavioural versions of the same designs, shared by several test classes. */
public final class ExampleCircuits {
    private ExampleCircuits() { }

    /** sum = a ^ b ^ cin, cout = a·b + (a ^ b)·cin, from two-input gates. */
    public static CircuitDef fullAdderFromGates() {
        return new CircuitDef("fa")
                .input("a", 1).input("b", 1).input("cin", 1).output("sum", 1).output("cout", 1)
                .wire("x", 1).wire("g", 1).wire("p", 1)
                .part("x1", () -> new Gate(Gate.Op.XOR), "a", "b", "x")
                .part("x2", () -> new Gate(Gate.Op.XOR), "x", "cin", "sum")
                .part("a1", () -> new Gate(Gate.Op.AND), "a", "b", "g")
                .part("a2", () -> new Gate(Gate.Op.AND), "x", "cin", "p")
                .part("o1", () -> new Gate(Gate.Op.OR), "g", "p", "cout");
    }

    private static int[] ones(int n) {
        int[] a = new int[n];
        java.util.Arrays.fill(a, 1);
        return a;
    }

    /** n-bit ripple-carry adder from {@link #fullAdderFromGates()}: ports a, b, cin, sum, cout. */
    public static CircuitDef rippleAdder(int n) {
        CircuitDef fa = fullAdderFromGates();
        CircuitDef d = new CircuitDef("ripple" + n)
                .input("a", n).input("b", n).input("cin", 1).output("sum", n).output("cout", 1);
        String[] as = new String[n], bs = new String[n], ss = new String[n];
        for (int i = 0; i < n; i++) {
            d.wire(as[i] = "a" + i, 1).wire(bs[i] = "b" + i, 1).wire(ss[i] = "s" + i, 1);
            if (i > 0) d.wire("c" + i, 1);
        }
        int[] bits = ones(n);
        if (n == 1) {
            d.sub("fa0", fa, "a", "b", "cin", "sum", "cout");
            return d;
        }
        d.part("splitA", () -> new Splitter(bits).withDelay(0), concat("a", as));
        d.part("splitB", () -> new Splitter(bits).withDelay(0), concat("b", bs));
        for (int i = 0; i < n; i++)
            d.sub("fa" + i, fa, as[i], bs[i], i == 0 ? "cin" : "c" + i, ss[i], i == n - 1 ? "cout" : "c" + (i + 1));
        String[] joinPins = java.util.Arrays.copyOf(ss, n + 1);
        joinPins[n] = "sum";
        d.part("join", () -> new Joiner(bits).withDelay(0), joinPins);
        return d;
    }

    private static String[] concat(String first, String[] rest) {
        String[] r = new String[rest.length + 1];
        r[0] = first;
        System.arraycopy(rest, 0, r, 1, rest.length);
        return r;
    }

    /** The same ports as {@link #rippleAdder(int)}, implemented by one {@link Adder}. */
    public static CircuitDef behavioralAdder(int n) {
        return new CircuitDef("adder" + n)
                .input("a", n).input("b", n).input("cin", 1).output("sum", n).output("cout", 1)
                .part("add", () -> new Adder(n), "a", "b", "cin", "sum", "cout");
    }

    /**
     * Synchronous n-bit up counter from D flip-flops: bit i toggles when all lower bits are 1.
     * Ports: clk, q.
     */
    public static CircuitDef counterFromFlipFlops(int n) {
        CircuitDef d = new CircuitDef("ffcounter" + n).input("clk", 1).output("q", n).wire("one", 1);
        d.part("vcc", () -> new Constant(Value.ONE), "one");
        String[] qs = new String[n + 1];
        for (int i = 0; i < n; i++) d.wire(qs[i] = "q" + i, 1).wire("d" + i, 1);
        String prev = null;
        for (int i = 0; i < n; i++) {
            String toggle;
            if (i == 0) toggle = "one";
            else if (i == 1) toggle = "q0";
            else {
                d.wire(toggle = "t" + i, 1);
                d.part("and" + i, () -> new Gate(Gate.Op.AND), prev, "q" + (i - 1), toggle);
            }
            prev = toggle;
            d.part("x" + i, () -> new Gate(Gate.Op.XOR), "q" + i, toggle, "d" + i);
            d.part("ff" + i, () -> new DFlipFlop(1), "d" + i, "clk", null, null, "q" + i);
        }
        qs[n] = "q";
        d.part("join", () -> new Joiner(ones(n)).withDelay(0), qs);
        return d;
    }

    /** The same ports as {@link #counterFromFlipFlops(int)}, implemented by one {@link Counter}. */
    public static CircuitDef behavioralCounter(int n) {
        return new CircuitDef("counter" + n).input("clk", 1).output("q", n)
                .part("cnt", () -> new Counter(n), "clk", null, null, null, null, null, "q", null);
    }
}
