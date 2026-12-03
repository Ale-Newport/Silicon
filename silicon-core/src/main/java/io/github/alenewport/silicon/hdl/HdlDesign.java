package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Input;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An elaborated Verilog design: a flat {@link Netlist} ready for a
 * {@link io.github.alenewport.silicon.logic.Simulator}. Top-level input ports are {@link Input}
 * components (initially 0) so callers can drive them; signals are addressed by hierarchical
 * names such as {@code "u1/sum"}.
 */
public final class HdlDesign {
    private final Netlist netlist;
    private final Map<String, Input> inputs;
    private final Map<String, Net> outputs;
    private final Map<String, Var> vars;
    final HdlContext ctx;
    final boolean stateful;

    HdlDesign(Netlist netlist, Map<String, Input> inputs, Map<String, Net> outputs, Map<String, Var> vars, HdlContext ctx, boolean stateful) {
        this.netlist = netlist;
        this.inputs = Collections.unmodifiableMap(inputs);
        this.outputs = Collections.unmodifiableMap(outputs);
        this.vars = vars;
        this.ctx = ctx;
        this.stateful = stateful;
    }

    /** Parses and elaborates {@code top}. Throws {@link HdlException} with a precise location on bad input. */
    public static HdlDesign elaborate(String file, String source, String top, HdlRunner.Limits limits) {
        return HdlElaborator.elaborate(file, Parser.parse(file, source), top, limits);
    }

    public static HdlDesign elaborate(String source, String top) {
        return elaborate("<source>", source, top, HdlRunner.Limits.DEFAULT);
    }

    public Netlist netlist() { return netlist; }

    /** Top-level input ports by name, in declaration order. */
    public Map<String, Input> inputs() { return inputs; }

    /** Top-level output (and inout) port nets by name, in declaration order. */
    public Map<String, Net> outputs() { return outputs; }

    /** Net of a signal by hierarchical name, or null. */
    public Net net(String path) {
        Var v = vars.get(path);
        return v == null ? null : v.net;
    }

    /** Current value of a signal (a variable's procedural value), or null if there is no such signal. */
    public Value value(String path) {
        Var v = vars.get(path);
        return v == null ? null : v.read();
    }

    /** Every signal's current value, by hierarchical name. */
    public Map<String, Value> values() {
        Map<String, Value> out = new LinkedHashMap<>();
        vars.forEach((k, v) -> out.put(k, v.read()));
        return out;
    }

    /** Lines printed so far by $display, $write, $strobe and $monitor. */
    public List<String> output() { return Collections.unmodifiableList(ctx.lines); }

    /** True once $finish (or $stop) has executed. */
    public boolean finished() { return ctx.finished; }
}
