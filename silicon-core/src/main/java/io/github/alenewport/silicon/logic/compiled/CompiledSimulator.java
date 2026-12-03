package io.github.alenewport.silicon.logic.compiled;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Driver;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Buffer;
import io.github.alenewport.silicon.logic.parts.Clock;
import io.github.alenewport.silicon.logic.parts.Constant;
import io.github.alenewport.silicon.logic.parts.CycleModel;
import io.github.alenewport.silicon.logic.parts.DFlipFlop;
import io.github.alenewport.silicon.logic.parts.Gate;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.logic.parts.Joiner;
import io.github.alenewport.silicon.logic.parts.Not;
import io.github.alenewport.silicon.logic.parts.Probe;
import io.github.alenewport.silicon.logic.parts.PullResistor;
import io.github.alenewport.silicon.logic.parts.Splitter;
import io.github.alenewport.silicon.logic.parts.TriState;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Zero-delay cycle-based simulator for synchronous designs. Net values live in primitive
 * {@code long[]} planes; combinational components are evaluated once per pass in topological order
 * with no event queue; sequential components (anything with {@link Component#isSequential()}) are
 * state machines that observe their inputs between passes.
 *
 * <p>{@link #settle()}: sequential parts observe the current inputs (this is where clock edges are
 * seen, with data inputs still at their pre-edge values), then one combinational pass runs; this
 * repeats until no sequential output changes. {@link #cycle()} drives the designated clock 1 then 0,
 * settling after each.
 *
 * <p>Supported components: {@link Input}, {@link Clock} (only on the designated clock net),
 * {@link Constant}, {@link Gate}, {@link Not}, {@link Buffer}, {@link TriState}, {@link DFlipFlop},
 * {@link Probe}, {@link PullResistor} and every {@link CycleModel}. Delays are ignored, so glitches
 * and races visible in the event simulator do not exist here. Results are read with
 * {@link #get(Net)}: {@link Net#value()} is not updated, and parts with internal state share it with
 * any event simulator on the same netlist, so run one engine per netlist at a time.
 */
public final class CompiledSimulator {
    private enum Kind { SOURCE, GENERIC, GATE, NOT, BUFFER, TRISTATE, SPLITTER, JOINER, DFF }

    private static final int CLK_Z = 2; // clock codes: val | unk << 1, so 0, 1, Z = 2, X = 3

    private static final class Node {
        final Component c;
        final Kind kind;
        final CycleModel model;
        final int[] in, out, slot;
        final Value[] inVals, outVals;
        final long m;
        final Gate.Op op;
        Value source;
        long seen = -1;
        long qv, qu;
        int lastClk;

        Node(Component c, Kind kind, CycleModel model) {
            this.c = c;
            this.kind = kind;
            this.model = model;
            m = c.outputCount() > 0 ? Value.mask(c.outputWidth(0)) : 0;
            op = c instanceof Gate g ? g.op() : null;
            in = new int[c.inputCount()];
            out = new int[c.outputCount()];
            slot = new int[c.outputCount()];
            for (int i = 0; i < in.length; i++) in[i] = c.input(i) == null ? -1 : c.input(i).id();
            for (int i = 0; i < out.length; i++) out[i] = c.output(i) == null ? -1 : c.output(i).id();
            inVals = new Value[in.length];
            outVals = new Value[out.length];
        }
    }

    private final Netlist netlist;
    private final long[] mask, val, unk;
    private final int[][] slotsOfNet;
    private final long[] slotVal, slotUnk;
    private final int[] pull;
    /** Per net: value of {@link #tick} when it last changed; nodes skip evaluation when no input changed. */
    private final long[] stamp;
    private long tick;
    private final boolean[] observed;
    private final Node[] sources, comb, seq;
    private final Map<Component, Node> sourceOf = new HashMap<>();
    private final Node clock;
    private int maxIterations = 1000;
    private long cycles;

    /** Compiles a netlist without a clock (combinational designs, or clocks driven through inputs). */
    public CompiledSimulator(Netlist netlist) { this(netlist, null); }

    /**
     * @param clock the net whose rising edges {@link #cycle()} produces; must be driven only by an
     *     {@link Input} or a {@link Clock}
     * @throws SimulationException for unsupported components, a combinational cycle or a bad clock
     */
    public CompiledSimulator(Netlist netlist, Net clock) {
        this.netlist = netlist;
        List<Net> nets = netlist.nets();
        int n = nets.size();
        mask = new long[n];
        val = new long[n];
        unk = new long[n];
        pull = new int[n];
        stamp = new long[n];
        for (Net net : nets) mask[net.id()] = Value.mask(net.width());
        if (clock != null) checkOwned(clock);

        List<Node> src = new ArrayList<>(), cmb = new ArrayList<>(), sq = new ArrayList<>();
        List<String> unsupported = new ArrayList<>();
        for (Component c : netlist.components()) {
            switch (c) {
                case PullResistor p -> {
                    if (p.input(0) != p.output(0)) throw new SimulationException(p + " must have the same net on its input and output");
                    if (p.output(0) != null) pull[p.output(0).id()] = p.pullsUp() ? 1 : -1;
                }
                case Probe _ -> { }
                case Input i -> src.add(source(c, i.value()));
                case Clock k -> {
                    if (clock == null || k.output(0) != clock)
                        throw new SimulationException(k + " is not on the designated clock net; the compiled engine supports one clock");
                    src.add(source(c, Value.ZERO));
                }
                case Constant k -> src.add(source(c, k.value()));
                case Gate _ -> cmb.add(new Node(c, Kind.GATE, null));
                case Not _ -> cmb.add(new Node(c, Kind.NOT, null));
                case Buffer _ -> cmb.add(new Node(c, Kind.BUFFER, null));
                case TriState _ -> cmb.add(new Node(c, Kind.TRISTATE, null));
                case DFlipFlop _ -> sq.add(new Node(c, Kind.DFF, null));
                case Splitter x -> cmb.add(new Node(c, Kind.SPLITTER, x));
                case Joiner x -> cmb.add(new Node(c, Kind.JOINER, x));
                case CycleModel m -> {
                    if (c.outputCount() == 0) continue;
                    (c.isSequential() ? sq : cmb).add(new Node(c, Kind.GENERIC, m));
                }
                default -> unsupported.add(c.toString());
            }
        }
        if (!unsupported.isEmpty()) throw new SimulationException("not supported by the compiled engine: " + unsupported);
        sources = src.toArray(Node[]::new);
        seq = sq.toArray(Node[]::new);
        observed = new boolean[seq.length];
        comb = levelize(cmb);
        this.clock = clock == null ? null : clockSource(clock);

        int[] driverCount = new int[n];
        List<Node> all = new ArrayList<>(src);
        all.addAll(cmb);
        all.addAll(sq);
        for (Node node : all) for (int o : node.out) if (o >= 0) driverCount[o]++;
        slotsOfNet = new int[n][];
        int slots = 0;
        for (Node node : all)
            for (int i = 0; i < node.out.length; i++) {
                int o = node.out[i];
                node.slot[i] = -1;
                if (o < 0 || (driverCount[o] < 2 && pull[o] == 0)) continue;
                int[] s = slotsOfNet[o] == null ? new int[0] : slotsOfNet[o];
                s = java.util.Arrays.copyOf(s, s.length + 1);
                s[s.length - 1] = node.slot[i] = slots++;
                slotsOfNet[o] = s;
            }
        for (int i = 0; i < n; i++) if (pull[i] != 0 && slotsOfNet[i] == null) slotsOfNet[i] = new int[0];
        slotVal = new long[slots];
        slotUnk = new long[slots];
        reset();
    }

    private Node source(Component c, Value initial) {
        Node node = new Node(c, Kind.SOURCE, null);
        node.source = initial;
        sourceOf.put(c, node);
        return node;
    }

    private Node clockSource(Net clockNet) {
        List<Driver> drivers = clockNet.drivers();
        if (drivers.size() != 1 || !sourceOf.containsKey(drivers.get(0).owner())
                || !(drivers.get(0).owner() instanceof Input || drivers.get(0).owner() instanceof Clock))
            throw new SimulationException("clock net " + clockNet.name() + " must be driven by exactly one Input or Clock");
        return sourceOf.get(drivers.get(0).owner());
    }

    /** Topological order of combinational nodes; rejects combinational cycles. */
    private static Node[] levelize(List<Node> nodes) {
        Map<Component, Integer> index = new HashMap<>();
        for (int i = 0; i < nodes.size(); i++) index.put(nodes.get(i).c, i);
        List<List<Integer>> succ = new ArrayList<>();
        int[] indegree = new int[nodes.size()];
        for (int i = 0; i < nodes.size(); i++) succ.add(new ArrayList<>());
        for (int i = 0; i < nodes.size(); i++) {
            Component c = nodes.get(i).c;
            for (int p = 0; p < c.inputCount(); p++) {
                if (c.input(p) == null) continue;
                for (Driver d : c.input(p).drivers()) {
                    Integer from = index.get(d.owner());
                    if (from == null) continue;
                    succ.get(from).add(i);
                    indegree[i]++;
                }
            }
        }
        ArrayDeque<Integer> ready = new ArrayDeque<>();
        for (int i = 0; i < nodes.size(); i++) if (indegree[i] == 0) ready.add(i);
        Node[] order = new Node[nodes.size()];
        int k = 0;
        while (!ready.isEmpty()) {
            int i = ready.poll();
            order[k++] = nodes.get(i);
            for (int j : succ.get(i)) if (--indegree[j] == 0) ready.add(j);
        }
        if (k < order.length) {
            List<String> stuck = new ArrayList<>();
            for (int i = 0; i < nodes.size() && stuck.size() < 10; i++) if (indegree[i] > 0) stuck.add(nodes.get(i).c.toString());
            throw new SimulationException("combinational cycle: the compiled engine needs every loop to pass through a sequential part; involved: " + stuck);
        }
        return order;
    }

    public Netlist netlist() { return netlist; }
    public long cycles() { return cycles; }

    public void setMaxIterations(int n) {
        if (n < 1) throw new IllegalArgumentException("maxIterations must be >= 1");
        maxIterations = n;
    }

    /** Power-on state: nets Z, sequential parts reset (RAM contents are kept), then settles. */
    public void reset() {
        for (int i = 0; i < val.length; i++) {
            val[i] = 0;
            unk[i] = mask[i];
        }
        java.util.Arrays.fill(stamp, 0);
        tick = 0;
        for (Node node : comb) node.seen = -1;
        for (Node node : seq) node.seen = -1;
        java.util.Arrays.fill(slotVal, 0);
        java.util.Arrays.fill(slotUnk, -1L);
        for (int i = 0; i < val.length; i++) if (pull[i] != 0) resolve(i);
        if (clock != null && clock.c instanceof Clock) clock.source = Value.ZERO;
        for (Node s : seq) {
            if (s.kind == Kind.DFF) {
                s.qv = s.qu = 0;
                s.lastClk = CLK_Z;
            } else {
                s.model.resetState();
                readInputs(s);
            }
            emit(s);
        }
        cycles = 0;
        settle();
    }

    /** Sets the value an {@link Input} drives; takes effect at the next {@link #settle()}. */
    public void set(Input input, Value v) {
        Node node = sourceOf.get(input);
        if (node == null) throw new IllegalArgumentException(input + " is not an input of this netlist");
        if (v.width() != input.outputWidth(0)) throw new IllegalArgumentException(input + " is " + input.outputWidth(0) + " bits, got " + v.width());
        node.source = v;
    }

    public void set(Input input, long bits) { set(input, Value.of(input.outputWidth(0), bits)); }

    /** Current value of a net (as of the last settle). */
    public Value get(Net net) {
        checkOwned(net);
        int i = net.id();
        return Value.raw(net.width(), val[i], unk[i]);
    }

    private void checkOwned(Net net) {
        List<Net> nets = netlist.nets();
        if (net.id() >= nets.size() || nets.get(net.id()) != net) throw new IllegalArgumentException("net " + net.name() + " belongs to another netlist");
    }

    /** One full clock period on the designated clock: rising edge, settle, falling edge, settle. */
    public void cycle() {
        if (clock == null) throw new IllegalStateException("no clock net was designated");
        clock.source = Value.ONE;
        settle();
        clock.source = Value.ZERO;
        settle();
        cycles++;
    }

    /**
     * Propagates input changes to a fixed point.
     *
     * @throws SimulationException if sequential outputs keep changing for more than the iteration
     *     limit (a loop through a latch or an asynchronous RAM read path)
     */
    public void settle() {
        for (Node s : sources) writeOut(s, 0, s.source.val(), s.source.unk());
        sequentialPass();
        combinationalPass();
        for (int i = 0; sequentialPass(); i++) {
            if (i >= maxIterations) throw new SimulationException("compiled simulation did not settle within " + maxIterations + " iterations (loop through a latch or RAM read path?)");
            combinationalPass();
        }
    }

    /** True when an input changed since the node was last evaluated. */
    private boolean dirty(Node node) {
        if (node.seen < 0) return true;
        for (int a : node.in) if (a >= 0 && stamp[a] > node.seen) return true;
        return false;
    }

    // Two phases so that every part samples its inputs before any of them changes an output.
    private boolean sequentialPass() {
        for (int i = 0; i < seq.length; i++) {
            Node s = seq[i];
            observed[i] = dirty(s);
            if (!observed[i]) continue;
            s.seen = tick;
            if (s.kind == Kind.DFF) dffObserve(s);
            else {
                readInputs(s);
                s.model.observe(s.inVals);
            }
        }
        boolean changed = false;
        for (int i = 0; i < seq.length; i++) if (observed[i]) changed |= emit(seq[i]);
        return changed;
    }

    private boolean emit(Node s) {
        return s.kind == Kind.DFF ? writeOut(s, 0, s.qv, s.qu) : computeAndWrite(s);
    }

    private int code(int net) { return net < 0 ? CLK_Z : (int) (val[net] & 1 | (unk[net] & 1) << 1); }

    /** {@link DFlipFlop}'s evaluate rules on primitive state. Pins: d, clk, en, rst. */
    private void dffObserve(Node s) {
        DFlipFlop ff = (DFlipFlop) s.c;
        int clk = code(s.in[1]), prev = s.lastClk;
        s.lastClk = clk;
        if (s.in[3] >= 0) {
            int rst = code(s.in[3]);
            if (rst == 1) {
                s.qv = ff.resetValue().val();
                s.qu = 0;
                return;
            }
            if (rst != 0) {
                s.qv = s.qu = s.m;
                return;
            }
        }
        int from = ff.fallingEdge() ? 1 : 0, to = 1 - from;
        boolean edge = prev == from && clk == to;
        boolean maybeEdge = !edge && clk >= CLK_Z && prev != clk;
        int en = code(s.in[2]);
        boolean enabled = s.in[2] < 0 || en == 1, enUnknown = s.in[2] >= 0 && en >= CLK_Z;
        if (edge && enabled) {
            int d = s.in[0];
            s.qu = d < 0 ? s.m : unk[d];
            s.qv = (d < 0 ? 0 : val[d]) | s.qu;
        } else if ((edge && enUnknown) || maybeEdge) s.qv = s.qu = s.m;
    }

    private void combinationalPass() {
        for (Node node : comb) {
            if (!dirty(node)) continue;
            node.seen = tick;
            switch (node.kind) {
                case GATE -> gate(node);
                case NOT -> {
                    int a = node.in[0];
                    long m = node.m;
                    long v = a < 0 ? 0 : val[a], u = a < 0 ? m : unk[a];
                    long k0 = ~u & v, k1 = ~u & ~v & m;
                    long x = ~(k0 | k1) & m;
                    writeOut(node, 0, k1 | x, x);
                }
                case BUFFER -> {
                    int a = node.in[0];
                    long m = node.m;
                    long v = a < 0 ? 0 : val[a], u = a < 0 ? m : unk[a];
                    writeOut(node, 0, v | u, u);
                }
                case SPLITTER -> {
                    int a = node.in[0];
                    long v = a < 0 ? 0 : val[a], u = a < 0 ? -1L : unk[a];
                    for (int i = 0, lo = 0; i < node.out.length; lo += node.c.outputWidth(i++)) writeOut(node, i, v >>> lo, u >>> lo);
                }
                case JOINER -> {
                    long v = 0, u = 0;
                    for (int i = 0, lo = 0; i < node.in.length; lo += node.c.inputWidth(i++)) {
                        int a = node.in[i];
                        v |= (a < 0 ? 0 : val[a]) << lo;
                        u |= (a < 0 ? Value.mask(node.c.inputWidth(i)) : unk[a]) << lo;
                    }
                    writeOut(node, 0, v, u);
                }
                case TRISTATE -> {
                    int d = node.in[0], e = node.in[1];
                    long m = node.m;
                    boolean enKnown = e >= 0 && unk[e] == 0;
                    if (enKnown && val[e] == 1) {
                        long v = d < 0 ? 0 : val[d], u = d < 0 ? m : unk[d];
                        writeOut(node, 0, v | u, u);
                    } else if (enKnown) writeOut(node, 0, 0, m);
                    else writeOut(node, 0, m, m);
                }
                default -> {
                    readInputs(node);
                    computeAndWrite(node);
                }
            }
        }
    }

    private void gate(Node node) {
        Gate.Op op = node.op;
        long m = node.m;
        long k0, k1;
        switch (op) {
            case AND, NAND -> {
                k0 = 0;
                k1 = m;
                for (int a : node.in) {
                    long v = a < 0 ? 0 : val[a], u = a < 0 ? m : unk[a];
                    k0 |= ~u & ~v;
                    k1 &= ~u & v;
                }
            }
            case OR, NOR -> {
                k0 = m;
                k1 = 0;
                for (int a : node.in) {
                    long v = a < 0 ? 0 : val[a], u = a < 0 ? m : unk[a];
                    k0 &= ~u & ~v;
                    k1 |= ~u & v;
                }
            }
            default -> {
                long known = m, r = 0;
                for (int a : node.in) {
                    long v = a < 0 ? 0 : val[a], u = a < 0 ? m : unk[a];
                    known &= ~u;
                    r ^= v;
                }
                k0 = known & ~r;
                k1 = known & r;
            }
        }
        if (op == Gate.Op.NAND || op == Gate.Op.NOR || op == Gate.Op.XNOR) {
            long t = k0;
            k0 = k1;
            k1 = t;
        }
        long x = ~(k0 | k1) & m;
        writeOut(node, 0, k1 & m | x, x);
    }

    private void readInputs(Node node) {
        for (int i = 0; i < node.in.length; i++) {
            int a = node.in[i];
            node.inVals[i] = a < 0 ? Value.allZ(node.c.inputWidth(i)) : Value.raw(node.c.inputWidth(i), val[a], unk[a]);
        }
    }

    private boolean computeAndWrite(Node node) {
        node.model.compute(node.inVals, node.outVals);
        boolean changed = false;
        for (int i = 0; i < node.out.length; i++) {
            Value v = node.outVals[i];
            if (v.width() != node.c.outputWidth(i))
                throw new SimulationException(node.c + " produced " + v.width() + " bits on " + node.c.outputWidth(i) + "-bit output " + i);
            changed |= writeOut(node, i, v.val(), v.unk());
        }
        return changed;
    }

    /** Writes one output; returns true when the net's resolved value changed. */
    private boolean writeOut(Node node, int i, long v, long u) {
        int net = node.out[i];
        if (net < 0) return false;
        v &= mask[net];
        u &= mask[net];
        int s = node.slot[i];
        if (s < 0) {
            if (val[net] == v && unk[net] == u) return false;
            val[net] = v;
            unk[net] = u;
        } else {
            slotVal[s] = v;
            slotUnk[s] = u;
            if (!resolve(net)) return false;
        }
        stamp[net] = ++tick;
        return true;
    }

    private boolean resolve(int net) {
        int w = Long.bitCount(mask[net]);
        Value r = Value.allZ(w);
        for (int s : slotsOfNet[net]) r = r.resolve(Value.raw(w, slotVal[s], slotUnk[s]));
        if (pull[net] != 0) r = r.resolve(PullResistor.pull(r, pull[net] > 0));
        if (val[net] == r.val() && unk[net] == r.unk()) return false;
        val[net] = r.val();
        unk[net] = r.unk();
        return true;
    }
}
