package io.github.alenewport.silicon.isa.circuit;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Constant;
import io.github.alenewport.silicon.logic.parts.DFlipFlop;
import io.github.alenewport.silicon.logic.parts.Gate;
import io.github.alenewport.silicon.logic.parts.Not;

/**
 * Builds bit-level circuits from the primitive gates, naming every net hierarchically
 * ({@code alu.sum2}, {@code ram.w3.q0}) so a UI can find and display the datapath. Buses are
 * arrays of one-bit nets, least significant bit first. A builder made with {@link #scope} shares
 * the netlist and adds a name prefix.
 */
public final class CircuitBuilder {
    private final Netlist netlist;
    private final String prefix;
    private final CircuitBuilder root;
    private int counter;
    private Net zero, one;

    public CircuitBuilder(Netlist netlist) {
        this.netlist = netlist;
        this.prefix = "";
        this.root = this;
    }

    private CircuitBuilder(CircuitBuilder parent, String name) {
        this.netlist = parent.netlist;
        this.prefix = parent.prefix + name + ".";
        this.root = parent.root;
    }

    public Netlist netlist() { return netlist; }

    /** A builder whose nets are named {@code <this prefix><name>.<net>}. */
    public CircuitBuilder scope(String name) { return new CircuitBuilder(this, name); }

    /** Creates a one-bit net {@code <prefix><name>}. */
    public Net net(String name) { return netlist.net(prefix + name, 1); }

    /** Creates nets {@code name0 .. name(w-1)}. */
    public Net[] bus(String name, int width) {
        Net[] b = new Net[width];
        for (int i = 0; i < width; i++) b[i] = net(name + i);
        return b;
    }

    private Net auto(String kind) { return netlist.net(prefix + kind + "$" + root.counter++, 1); }

    /** Constant 0 rail, shared by the whole circuit. */
    public Net zero() {
        if (root.zero == null) {
            root.zero = netlist.net("gnd", 1);
            netlist.add("gnd", new Constant(Value.ZERO), root.zero);
        }
        return root.zero;
    }

    public Net one() {
        if (root.one == null) {
            root.one = netlist.net("vcc", 1);
            netlist.add("vcc", new Constant(Value.ONE), root.one);
        }
        return root.one;
    }

    /** Gate with an automatically named output, or {@code name} when non-null. One input passes through. */
    public Net gate(Gate.Op op, String name, Net... in) {
        if (in.length == 1 && (op == Gate.Op.AND || op == Gate.Op.OR || op == Gate.Op.XOR) && name == null) return in[0];
        if (in.length == 1) in = new Net[]{in[0], in[0]};
        Net out = name == null ? auto(op.name().toLowerCase(java.util.Locale.ROOT)) : net(name);
        Net[] pins = java.util.Arrays.copyOf(in, in.length + 1);
        pins[in.length] = out;
        netlist.add(out.name(), new Gate(op, in.length, 1), pins);
        return out;
    }

    public Net and(Net... in) { return gate(Gate.Op.AND, null, in); }
    public Net or(Net... in) { return gate(Gate.Op.OR, null, in); }
    public Net xor(Net a, Net b) { return gate(Gate.Op.XOR, null, a, b); }
    public Net nor(Net... in) { return gate(Gate.Op.NOR, null, in); }

    public Net not(Net a) { return not(null, a); }

    public Net not(String name, Net a) {
        Net out = name == null ? auto("not") : net(name);
        netlist.add(out.name(), new Not(), a, out);
        return out;
    }

    /** 2:1 multiplexer: {@code sel ? a1 : a0}. */
    public Net mux(Net sel, Net a0, Net a1) { return or(and(not(sel), a0), and(sel, a1)); }

    public Net[] mux(Net sel, Net[] a0, Net[] a1) {
        Net ns = not(sel);
        Net[] out = new Net[a0.length];
        for (int i = 0; i < out.length; i++) out[i] = or(and(ns, a0[i]), and(sel, a1[i]));
        return out;
    }

    /** Ripple-carry adder; returns {@code w + 1} nets: sum bits then carry out (named {@code sum<i>}, {@code cout}). */
    public Net[] adder(Net[] a, Net[] b, Net cin) {
        Net[] out = new Net[a.length + 1];
        Net c = cin;
        for (int i = 0; i < a.length; i++) {
            Net p = xor(a[i], b[i]);
            out[i] = gate(Gate.Op.XOR, "sum" + i, p, c);
            c = gate(Gate.Op.OR, i == a.length - 1 ? "cout" : "c" + (i + 1), and(a[i], b[i]), and(p, c));
        }
        out[a.length] = c;
        return out;
    }

    /** {@code a + 1} modulo 2^w, from a chain of half adders. */
    public Net[] increment(Net[] a) {
        Net[] out = new Net[a.length];
        out[0] = not("inc0", a[0]);
        Net c = a[0];
        for (int i = 1; i < a.length; i++) {
            out[i] = gate(Gate.Op.XOR, "inc" + i, a[i], c);
            if (i < a.length - 1) c = and(a[i], c);
        }
        return out;
    }

    /** One-hot decoder: output {@code k} (named {@code <name>k}) is 1 when {@code sel} equals k. */
    public Net[] decoder(String name, Net[] sel) {
        Net[] inv = new Net[sel.length];
        for (int i = 0; i < sel.length; i++) inv[i] = not(sel[i]);
        Net[] out = new Net[1 << sel.length];
        for (int k = 0; k < out.length; k++) {
            Net[] lits = new Net[sel.length];
            for (int i = 0; i < sel.length; i++) lits[i] = ((k >> i) & 1) == 1 ? sel[i] : inv[i];
            out[k] = gate(Gate.Op.AND, name + k, lits);
        }
        return out;
    }

    /**
     * Register of one-bit D flip-flops (rising edge, enable, asynchronous reset to the bits of
     * {@code resetValue}). Outputs are named {@code <name>.q<i>}.
     */
    public Net[] register(String name, Net[] d, Net clk, Net en, Net rst, long resetValue) {
        Net[] q = new Net[d.length];
        for (int i = 0; i < d.length; i++) {
            q[i] = netlist.net(prefix + name + ".q" + i, 1);
            netlist.add(q[i].name(), new DFlipFlop(1, false, (resetValue >>> i) & 1), d[i], clk, en, rst, q[i]);
        }
        return q;
    }
}
