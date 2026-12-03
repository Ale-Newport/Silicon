package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.hdl.Ast.*;
import io.github.alenewport.silicon.hdl.ExprCompiler.Ev;
import io.github.alenewport.silicon.hdl.ExprCompiler.LvPart;
import io.github.alenewport.silicon.hdl.ExprCompiler.Lvalue;
import io.github.alenewport.silicon.hdl.ExprCompiler.Param;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.parts.Buffer;
import io.github.alenewport.silicon.logic.parts.Gate;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.logic.parts.Not;
import io.github.alenewport.silicon.logic.parts.TriState;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Flattens a module hierarchy onto a {@link Netlist}: one net per signal (port connections that
 * are plain same-width nets share the parent's net), a {@link RegDriver} per variable, a
 * {@link AssignComponent} per continuous assignment, standard gate parts for primitives and a
 * {@link Behavior} per initial/always block. Names are hierarchical with '/' ({@code u1/x}).
 *
 * <p>Variable drivers are created in a first pass over the whole hierarchy so they get lower
 * component ids than every process (see {@link RegDriver}).
 */
final class HdlElaborator {
    static final int MAX_DEPTH = 64, MAX_SIZE = 1_000_000;

    private record Binding(Net net, RegDriver driver) { }

    private final String file;
    private final Map<String, ModuleDecl> modules;
    private final Netlist netlist = new Netlist();
    private final HdlContext ctx;
    private final Map<String, Var> vars = new LinkedHashMap<>();
    private final Map<String, Input> inputs = new LinkedHashMap<>();
    private final Map<String, Net> outputs = new LinkedHashMap<>();
    private final List<Runnable> deferred = new ArrayList<>();
    private final Deque<String> stack = new ArrayDeque<>();
    private boolean stateful;

    private HdlElaborator(String file, Map<String, ModuleDecl> modules, HdlRunner.Limits limits) {
        this.file = file;
        this.modules = modules;
        this.ctx = new HdlContext(limits);
    }

    static HdlDesign elaborate(String file, Map<String, ModuleDecl> modules, String top, HdlRunner.Limits limits) {
        ModuleDecl m = modules.get(top);
        if (m == null)
            throw new HdlException(file, 1, 1, "no module named '" + top + "'" + (modules.isEmpty() ? " (the source defines no modules)" : "; defined: " + String.join(", ", modules.keySet())));
        HdlElaborator e = new HdlElaborator(file, modules, limits);
        e.instance(m, ModuleInfo.build(file, m, Map.of()), "", top, null, m.pos());
        for (int i = 0; i < e.deferred.size(); i++) {
            e.deferred.get(i).run();
            e.checkSize(m.pos());
        }
        return new HdlDesign(e.netlist, e.inputs, e.outputs, e.vars, e.ctx, e.stateful);
    }

    private HdlException err(Pos at, String msg) { return new HdlException(file, at.line(), at.col(), msg); }

    private void checkSize(Pos at) {
        if (netlist.nets().size() + netlist.components().size() > MAX_SIZE)
            throw err(at, "design exceeds " + MAX_SIZE + " nets and components");
    }

    private void instance(ModuleDecl m, ModuleInfo info, String prefix, String scope, Map<String, Binding> bind, Pos at) {
        if (stack.contains(m.name())) throw err(at, "recursive instantiation of module '" + m.name() + "'");
        if (stack.size() >= MAX_DEPTH) throw err(at, "module hierarchy is deeper than " + MAX_DEPTH + " levels");
        stack.push(m.name());
        boolean top = bind == null;
        for (Var v : info.vars.values()) {
            v.path = prefix + v.name;
            Binding b = top ? null : bind.get(v.name);
            if (b != null) {
                v.net = b.net;
                v.driver = v.reg ? reg(v) : b.driver;
            } else {
                v.net = netlist.net(v.path, v.width());
                if (v.reg) v.driver = reg(v);
            }
            vars.put(v.path, v);
            if (top && "input".equals(v.dir)) inputs.put(v.name, netlist.add(v.path, new Input(v.width()), v.net));
            else if (top && v.dir != null) outputs.put(v.name, v.net);
        }
        checkSize(at);
        ExprCompiler c = info.compiler;
        Set<String> instances = new HashSet<>();
        for (Item it : m.items()) {
            switch (it) {
                case Decl d -> {
                    Var v = info.vars.get(d.name());
                    if (d.init() != null && v != null && !v.reg)
                        deferred.add(() -> assign(c, prefix, d.pos(), null, new Id(d.pos(), d.name()), d.init()));
                }
                case ContAssign a -> deferred.add(() -> assign(c, prefix, a.pos(), a.delay(), a.lhs(), a.rhs()));
                case GateInst g -> deferred.add(() -> gate(c, prefix, g));
                case Proc p -> {
                    stateful = true;
                    deferred.add(() -> {
                        Behavior.Compiled bc = Behavior.compile(c, p, ctx, scope);
                        netlist.add(prefix + (p.initial() ? "initial@" : "always@") + p.pos().line(), bc.behavior(), bc.inputs());
                    });
                }
                case ModInst mi -> {
                    if (!instances.add(mi.name()) || info.names.containsKey(mi.name()))
                        throw err(mi.pos(), "duplicate name '" + mi.name() + "'");
                    child(c, prefix, scope, mi);
                }
            }
        }
        stack.pop();
    }

    private RegDriver reg(Var v) { return netlist.add(v.path, new RegDriver(v.width(), v.init), v.net, v.net); }

    private void child(ExprCompiler c, String prefix, String scope, ModInst mi) {
        ModuleDecl cm = modules.get(mi.module());
        if (cm == null) throw err(mi.pos(), "unknown module '" + mi.module() + "'");
        List<Decl> formal = ModuleInfo.overridable(cm);
        Map<String, Param> overrides = new LinkedHashMap<>();
        for (int i = 0; i < mi.params().size(); i++) {
            Conn pc = mi.params().get(i);
            String name;
            if (pc.name() != null) {
                name = pc.name();
                if (formal.stream().noneMatch(d -> d.name().equals(name)))
                    throw err(pc.pos(), "module '" + cm.name() + "' has no overridable parameter '" + name + "'");
            } else {
                if (i >= formal.size()) throw err(pc.pos(), "module '" + cm.name() + "' has only " + formal.size() + " overridable parameter(s)");
                name = formal.get(i).name();
            }
            if (pc.expr() == null) continue;
            if (overrides.put(name, new Param(name, c.constant(pc.expr()), c.type(pc.expr()).signed())) != null)
                throw err(pc.pos(), "parameter '" + name + "' is overridden twice");
        }
        ModuleInfo ci;
        try {
            ci = ModuleInfo.build(file, cm, overrides);
        } catch (HdlException e) {
            throw err(mi.pos(), "in instance '" + mi.name() + "' of '" + cm.name() + "': " + e.getMessage());
        }
        String cp = prefix + mi.name() + "/";
        Map<String, Binding> bind = new HashMap<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < mi.ports().size(); i++) {
            Conn pc = mi.ports().get(i);
            Var port;
            if (pc.name() != null) {
                port = ci.vars.get(pc.name());
                if (port == null || port.dir == null) throw err(pc.pos(), "module '" + cm.name() + "' has no port '" + pc.name() + "'");
            } else {
                if (i >= ci.ports.size()) {
                    if (pc.expr() == null && mi.ports().size() == 1) continue;
                    throw err(pc.pos(), "module '" + cm.name() + "' has only " + ci.ports.size() + " port(s)");
                }
                port = ci.ports.get(i);
            }
            if (!seen.add(port.name)) throw err(pc.pos(), "port '" + port.name + "' is connected twice");
            Expr e = pc.expr();
            if (e == null) continue;
            Var pv = e instanceof Id id ? c.var(id) : null;
            if (pv != null && pv.width() == port.width()) {
                if (port.dir.equals("input")) bind.put(port.name, new Binding(pv.net, pv.driver));
                else if (pv.reg) throw err(e.pos(), port.dir + " port '" + port.name + "' must connect to a net, but '" + pv.name + "' is a reg");
                else bind.put(port.name, new Binding(pv.net, null));
                continue;
            }
            if (port.dir.equals("inout")) throw err(e.pos(), "inout port '" + port.name + "' must connect to a net of the same width");
            if (port.dir.equals("input")) {
                Ev ev = c.rvalue(e, port.width());
                deferred.add(() -> addAssign(cp + port.name + "@port", whole(port), ev, reads(c, e), 0));
            } else {
                if (!(e instanceof Id || e instanceof Index || e instanceof Range || e instanceof Concat))
                    throw err(e.pos(), "output port '" + port.name + "' of '" + cm.name() + "' must connect to a net, a select of one or a concatenation");
                Lvalue lv = c.lvalue(e, false);
                deferred.add(() -> addAssign(cp + port.name + "@port", lv, sim -> Ops.ext(port.read(), lv.width(), port.signed), List.of(port.net), 0));
            }
        }
        instance(cm, ci, cp, scope + "." + mi.name(), bind, mi.pos());
    }

    private static Lvalue whole(Var v) { return new Lvalue(List.of(new LvPart(v, 0, v.width())), v.width()); }

    private static List<Net> reads(ExprCompiler c, Expr e) {
        Set<Var> vs = new LinkedHashSet<>();
        c.reads(e, vs);
        Set<Net> nets = new LinkedHashSet<>();
        for (Var v : vs) nets.add(v.net);
        return new ArrayList<>(nets);
    }

    private void assign(ExprCompiler c, String prefix, Pos at, Expr delay, Expr lhs, Expr rhs) {
        Lvalue lv = c.lvalue(lhs, false);
        int d = delay == null ? 0 : c.constSmall(delay, "delay", 1_000_000_000);
        if (d < 0) throw err(delay.pos(), "delay must not be negative");
        addAssign(prefix + "assign@" + at.line(), lv, c.rvalue(rhs, lv.width()), reads(c, rhs), d);
    }

    private void addAssign(String name, Lvalue lv, Ev ev, List<Net> ins, int delay) {
        List<Net> outs = new ArrayList<>();
        List<int[]> slices = new ArrayList<>();
        int off = 0;
        for (int i = lv.parts().size() - 1; i >= 0; i--) {
            LvPart p = lv.parts().get(i);
            int idx = outs.indexOf(p.var().net);
            if (idx < 0) {
                outs.add(p.var().net);
                idx = outs.size() - 1;
            }
            slices.add(new int[]{idx, p.lo(), p.width(), off});
            off += p.width();
        }
        Net[] pins = new Net[ins.size() + outs.size()];
        int[] inW = new int[ins.size()], outW = new int[outs.size()];
        for (int i = 0; i < ins.size(); i++) {
            pins[i] = ins.get(i);
            inW[i] = ins.get(i).width();
        }
        for (int i = 0; i < outs.size(); i++) {
            pins[ins.size() + i] = outs.get(i);
            outW[i] = outs.get(i).width();
        }
        netlist.add(name, new AssignComponent(inW, outW, ev, slices.toArray(new int[0][])).withDelay(delay), pins);
    }

    private void gate(ExprCompiler c, String prefix, GateInst g) {
        String name = prefix + (g.name() != null ? g.name() : g.type() + "@" + g.pos().line());
        int d = g.delay() == null ? 0 : c.constSmall(g.delay(), "delay", 1_000_000_000);
        if (d < 0) throw err(g.delay().pos(), "delay must not be negative");
        List<Expr> t = g.terms();
        switch (g.type()) {
            case "not", "buf" -> {
                if (t.size() < 2) throw err(g.pos(), g.type() + " needs at least one output and one input");
                Net in = inNet(c, t.getLast(), name);
                for (int k = 0; k < t.size() - 1; k++)
                    netlist.add(name + (t.size() > 2 ? "_" + k : ""), (g.type().equals("not") ? new Not(1) : new Buffer(1)).withDelay(d), in, outNet(c, t.get(k), name));
            }
            case "bufif0", "bufif1" -> {
                if (t.size() != 3) throw err(g.pos(), g.type() + " needs (output, input, control)");
                Net out = outNet(c, t.get(0), name), in = inNet(c, t.get(1), name), en = inNet(c, t.get(2), name);
                if (g.type().equals("bufif0")) {
                    Net inv = netlist.net(1);
                    netlist.add(name + "_inv", new Not(1).withDelay(0), en, inv);
                    en = inv;
                }
                netlist.add(name, new TriState(1).withDelay(d), in, en, out);
            }
            default -> {
                if (t.size() < 3) throw err(g.pos(), g.type() + " needs an output and at least two inputs");
                Net[] pins = new Net[t.size()];
                for (int k = 1; k < t.size(); k++) pins[k - 1] = inNet(c, t.get(k), name);
                pins[t.size() - 1] = outNet(c, t.get(0), name);
                Gate.Op op = Gate.Op.valueOf(g.type().toUpperCase());
                netlist.add(name, new Gate(op, t.size() - 1, 1).withDelay(d), pins);
            }
        }
    }

    /** Net carrying a 1-bit gate input: the signal's own net, or a new net driven by the expression. */
    private Net inNet(ExprCompiler c, Expr e, String name) {
        if (e instanceof Id id && c.var(id) instanceof Var v && v.width() == 1) return v.net;
        Net tmp = netlist.net(1);
        Var tv = new Var(tmp.name(), e.pos(), null, false, false, 0, 0);
        tv.net = tmp;
        addAssign(name + "@in", whole(tv), c.rvalue(e, 1), reads(c, e), 0);
        return tmp;
    }

    private Net outNet(ExprCompiler c, Expr e, String name) {
        Lvalue lv = c.lvalue(e, false);
        if (lv.parts().size() == 1 && lv.width() == 1 && lv.parts().get(0).var().width() == 1) return lv.parts().get(0).var().net;
        Net tmp = netlist.net(1);
        addAssign(name + "@out", lv, sim -> Ops.ext(tmp.value(), lv.width(), false), List.of(tmp), 0);
        return tmp;
    }
}
