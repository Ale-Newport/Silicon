package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.hdl.Ast.*;
import io.github.alenewport.silicon.hdl.ExprCompiler.Param;
import io.github.alenewport.silicon.hdl.ExprCompiler.Type;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.Schematic;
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
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Translates structural and simple RTL Verilog into schematics built from standard parts: one
 * sheet per module (per parameter set), laid out and wired by {@link AutoLayout}.
 *
 * <p>Translatable: ports (PIN_IN/PIN_OUT), gate primitives, continuous assignments whose
 * right-hand side uses only {@code ~ & | ^ ~^}, constants, names, constant bit- and part-selects,
 * concatenations, replications and the tri-state form {@code c ? x : 'bz}; module instances (SUB);
 * selects and concatenations as assignment targets and output connections; and registers written as
 * {@code always @(posedge clk) q <= d;} optionally with {@code if (en)} and an asynchronous
 * reset to zero ({@code always @(posedge clk or posedge rst) if (rst) q <= 0; else q <= d;}, or
 * {@code negedge rst_n} with {@code if (!rst_n)}). Selects, concatenations and unsigned width
 * changes become zero-delay SPLITTER and JOINER parts. Anything else is rejected with an
 * {@link HdlException} naming the construct and its location.
 */
public final class HdlTranslator {
    /** Bound on parts per sheet, so translated circuits stay readable. */
    public static final int MAX_PARTS = 2000;

    private final String file;
    private final Map<String, ModuleDecl> modules;
    private final Project project;
    private final PartLibrary lib = PartLibrary.standard();
    private final Map<String, String> done = new HashMap<>();
    private final Deque<String> stack = new ArrayDeque<>();

    private HdlTranslator(String file, Map<String, ModuleDecl> modules, String projectName) {
        this.file = file;
        this.modules = modules;
        this.project = new Project(projectName);
    }

    public static Project translate(String source, String top) { return translate("<source>", source, top); }

    /** Translates {@code top} and every module it instantiates; the main circuit is {@code top}. */
    public static Project translate(String file, String source, String top) {
        Map<String, ModuleDecl> modules = Parser.parse(file, source);
        ModuleDecl m = modules.get(top);
        if (m == null) throw new HdlException(file, 1, 1, "no module named '" + top + "'");
        HdlTranslator t = new HdlTranslator(file, modules, top);
        String name = t.module(m, Map.of(), m.pos());
        t.project.setMainCircuit(name);
        return t.project;
    }

    private HdlException err(Pos at, String msg) { return new HdlException(file, at.line(), at.col(), msg); }

    private HdlException cannot(Pos at, String construct) {
        return err(at, "cannot translate " + construct + " to standard parts");
    }

    private String module(ModuleDecl m, Map<String, Param> overrides, Pos at) {
        String name = overrides.isEmpty() ? m.name()
                : m.name() + "#" + overrides.values().stream().map(p -> p.name() + "=" + p.value()).collect(Collectors.joining(","));
        if (done.containsKey(name)) return done.get(name);
        if (stack.contains(m.name())) throw err(at, "recursive instantiation of module '" + m.name() + "'");
        if (stack.size() >= HdlElaborator.MAX_DEPTH) throw err(at, "module hierarchy is deeper than " + HdlElaborator.MAX_DEPTH + " levels");
        stack.push(m.name());
        Sheet sh = new Sheet(name, ModuleInfo.build(file, m, overrides));
        sh.build();
        project.addCircuit(sh.schematic);
        stack.pop();
        done.put(name, name);
        return name;
    }

    /** Builds one module's sheet. Nets are integer ids; nodes record which net each pin uses. */
    private final class Sheet {
        final Schematic schematic;
        final ModuleInfo info;
        final ExprCompiler c;
        final List<AutoLayout.Node> nodes = new ArrayList<>();
        final Map<Var, Integer> netOf = new HashMap<>();
        final Map<String, Integer> constants = new HashMap<>();
        final Set<Var> registers = new HashSet<>();
        /** Parts of a variable driven through selects: storage lo -> {width, net}. */
        final Map<Var, TreeMap<Integer, int[]>> pieces = new LinkedHashMap<>();
        int nets;

        Sheet(String name, ModuleInfo info) {
            this.schematic = new Schematic(name);
            this.info = info;
            this.c = info.compiler;
            schematic.setDescription("Translated from Verilog module " + info.module.name());
        }

        int net(Var v) { return netOf.computeIfAbsent(v, k -> nets++); }

        AutoLayout.Node node(String id, String type) {
            if (nodes.size() >= MAX_PARTS) throw err(info.module.pos(), "module '" + info.module.name() + "' needs more than " + MAX_PARTS + " parts");
            Part p = schematic.add(new Part(schematic.part(id) == null ? id : schematic.newId(id), type, new Point(0, 0)));
            AutoLayout.Node n = new AutoLayout.Node(p);
            nodes.add(n);
            return n;
        }

        void build() {
            for (Var v : info.ports) {
                switch (v.dir) {
                    case "input" -> node(v.name, PartLibrary.PIN_IN).to("out", net(v)).part.set("label", v.name).set("width", v.width());
                    case "output" -> node(v.name, PartLibrary.PIN_OUT).to("in", net(v)).part.set("label", v.name).set("width", v.width());
                    default -> throw cannot(v.pos, "inout port '" + v.name + "'");
                }
            }
            for (Item it : info.module.items()) {
                switch (it) {
                    case Decl d -> {
                        Var v = info.vars.get(d.name());
                        if (d.init() == null || v == null) continue;
                        if (v.reg) {
                            if (!v.init.isZero()) throw cannot(d.pos(), "a non-zero initial value for '" + v.name + "' (registers power up as 0)");
                        } else drive(v, d.init(), 0, d.pos());
                    }
                    case ContAssign a -> {
                        int delay = a.delay() == null ? 0 : c.constSmall(a.delay(), "delay", 1_000_000_000);
                        if (delay < 0 || delay > 1000) throw cannot(a.delay().pos(), "a delay outside 0..1000");
                        int w = c.lvalue(a.lhs(), false).width();
                        if (a.lhs() instanceof Id id) drive(c.var(id), a.rhs(), delay, a.pos());
                        else {
                            int r = expr(a.rhs(), w);
                            if (delay > 0) {
                                int o = nets++;
                                node("buf", "BUFFER").to("in", r).to("out", o).part.set("width", w).set("delay", delay);
                                r = o;
                            }
                            assign(a.lhs(), r);
                        }
                    }
                    case GateInst g -> gate(g);
                    case ModInst mi -> instance(mi);
                    case Proc p -> {
                        if (p.initial()) throw cannot(p.pos(), "an initial block");
                        register(p);
                    }
                }
            }
            for (Var v : info.vars.values())
                if (v.reg && !registers.contains(v)) throw cannot(v.pos, "variable '" + v.name + "', which is not written by a register pattern");
            pieces.forEach(this::join);
            AutoLayout.place(schematic, nodes, p -> project.typeOf(p, lib));
        }

        /** Drives {@code target}'s net with {@code rhs}; the final part carries the assignment's delay. */
        void drive(Var target, Expr rhs, int delay, Pos at) {
            int w = target.width();
            Type t = c.type(rhs);
            int out = net(target);
            gen(rhs, w, Math.max(w, t.width()), t.signed(), out, delay);
        }

        /** Net carrying {@code e} as a {@code w}-bit value (Verilog assignment-context rules). */
        int expr(Expr e, int w) {
            Type t = c.type(e);
            return gen(e, w, Math.max(w, t.width()), t.signed(), -1, 0);
        }

        void checkWidth(Id id, int w) {
            Var v = c.var(id);
            if (v.width() != w) throw cannot(id.pos(), "'" + id.name() + "' (" + v.width() + " bits) where " + w + " bits are required");
        }

        /** {@code net} itself when no destination is given, otherwise a buffer driving {@code dest}. */
        int place(int net, int w, int dest, int delay) {
            if (dest < 0) return net;
            node("buf", "BUFFER").to("in", net).to("out", dest).part.set("width", w).set("delay", delay);
            return dest;
        }

        static String fields(List<Integer> widths) {
            return widths.stream().map(String::valueOf).collect(Collectors.joining(","));
        }

        /** Net of storage bits [lo, lo + width) of {@code v}. */
        int slice(Var v, int lo, int width) {
            if (lo == 0 && width == v.width()) return net(v);
            List<Integer> f = new ArrayList<>();
            if (lo > 0) f.add(lo);
            f.add(width);
            if (lo + width < v.width()) f.add(v.width() - lo - width);
            int o = nets++;
            node("split", "SPLITTER").to("bus", net(v)).to("f" + (lo > 0 ? 1 : 0), o).part.set("fields", fields(f));
            return o;
        }

        /** Zero-extends or truncates an unsigned value; sign extension has no standard part here. */
        int resize(int net, int from, int to, boolean signed, Pos at) {
            if (from == to) return net;
            int o = nets++;
            if (from > to) {
                node("split", "SPLITTER").to("bus", net).to("f0", o).part.set("fields", fields(List.of(to, from - to)));
                return o;
            }
            if (signed) throw cannot(at, "sign extension of a " + from + "-bit value to " + to + " bits");
            node("join", "JOINER").to("f0", net).to("f1", constant(Value.of(to - from, 0))).to("bus", o).part.set("fields", fields(List.of(from, to - from)));
            return o;
        }

        /** Joins {@code items} (most significant first, each self-determined), repeated {@code times}. */
        int concat(List<Expr> items, int times) {
            List<Integer> parts = new ArrayList<>(), widths = new ArrayList<>();
            for (Expr x : items.reversed()) {
                Type t = c.type(x);
                parts.add(gen(x, t.width(), t.width(), t.signed(), -1, 0));
                widths.add(t.width());
            }
            List<Integer> in = new ArrayList<>(), f = new ArrayList<>();
            for (int k = 0; k < times; k++) {
                in.addAll(parts);
                f.addAll(widths);
            }
            if (in.size() == 1) return in.getFirst();
            if (in.size() > 64) throw cannot(items.getFirst().pos(), "a concatenation of more than 64 fields");
            int o = nets++;
            AutoLayout.Node n = node("join", "JOINER");
            for (int k = 0; k < in.size(); k++) n.to("f" + k, in.get(k));
            n.to("bus", o).part.set("fields", fields(f));
            return o;
        }

        /** Drives the target {@code lhs} (a name, select or concatenation) from {@code src}. */
        void assign(Expr lhs, int src) {
            if (lhs instanceof Id id) {
                node("buf", "BUFFER").to("in", src).to("out", net(c.var(id))).part.set("width", c.var(id).width()).set("delay", 0);
                return;
            }
            List<Expr> targets = lhs instanceof Concat k ? k.items().reversed() : List.of(lhs);
            List<Integer> widths = new ArrayList<>();
            for (Expr t : targets) widths.add(c.type(t).width());
            AutoLayout.Node split = targets.size() == 1 ? null : node("split", "SPLITTER").to("bus", src);
            if (split != null) split.part.set("fields", fields(widths));
            for (int k = 0; k < targets.size(); k++) {
                int part = split == null ? src : nets++;
                if (split != null) split.to("f" + k, part);
                Expr t = targets.get(k);
                switch (t) {
                    case Id id -> assign(id, part);
                    case Index ix -> piece(c.var(ix.base()), c.bitOf(ix), 1, part, ix.pos());
                    case Range r -> {
                        int[] lw = c.rangeOf(r);
                        piece(c.var(r.base()), lw[0], lw[1], part, r.pos());
                    }
                    case Concat k2 -> assign(k2, part);
                    default -> throw cannot(t.pos(), "this assignment target");
                }
            }
        }

        void piece(Var v, int lo, int width, int net, Pos at) {
            TreeMap<Integer, int[]> m = pieces.computeIfAbsent(v, k -> new TreeMap<>());
            var below = m.floorEntry(lo + width - 1);
            if (below != null && below.getKey() + below.getValue()[0] > lo) throw cannot(at, "overlapping drivers of bits of '" + v.name + "'");
            m.put(lo, new int[]{width, net});
        }

        /** Joins a variable's separately driven pieces; bits nobody drives stay unconnected (Z). */
        void join(Var v, TreeMap<Integer, int[]> m) {
            AutoLayout.Node n = node("join", "JOINER");
            List<Integer> f = new ArrayList<>();
            int at = 0;
            for (var e : m.entrySet()) {
                if (e.getKey() > at) f.add(e.getKey() - at);
                n.to("f" + f.size(), e.getValue()[1]);
                f.add(e.getValue()[0]);
                at = e.getKey() + e.getValue()[0];
            }
            if (at < v.width()) f.add(v.width() - at);
            n.to("bus", net(v)).part.set("fields", fields(f));
        }

        /**
         * Net carrying {@code e} truncated to {@code w} bits, where the Verilog context width is
         * {@code cw} and signedness {@code cs}. Only bitwise operators are allowed, so every name
         * must already be {@code w} bits wide. {@code dest} (or -1 for a new net) receives the result.
         */
        int gen(Expr e, int w, int cw, boolean cs, int dest, int delay) {
            if (c.isConst(e)) {
                Value v = c.compile(e, cw, cs).eval(null).resize(w);
                if (!v.isFullyKnown()) throw cannot(e.pos(), "a constant with x or z bits");
                if (dest < 0) return constant(v);
                node("c", "CONST").to("out", dest).part.set("width", w).set("value", "0x" + Long.toHexString(v.val()));
                return dest;
            }
            return switch (e) {
                case Id id -> {
                    Var v = c.var(id);
                    yield place(resize(net(v), v.width(), w, cs, id.pos()), w, dest, delay);
                }
                case Index ix when c.var(ix.base()) != null -> {
                    if (!c.isConst(ix.index())) throw cannot(ix.pos(), "a bit-select with a variable index (needs a multiplexer)");
                    yield place(resize(slice(c.var(ix.base()), c.bitOf(ix), 1), 1, w, false, ix.pos()), w, dest, delay);
                }
                case Range r when c.var(r.base()) != null -> {
                    int[] lw = c.rangeOf(r);
                    yield place(resize(slice(c.var(r.base()), lw[0], lw[1]), lw[1], w, false, r.pos()), w, dest, delay);
                }
                case Concat k -> place(resize(concat(k.items(), 1), c.type(k).width(), w, false, k.pos()), w, dest, delay);
                case Repl r -> place(resize(concat(r.body().items(), (int) c.constant(r.count()).asLong()), c.type(r).width(), w, false, r.pos()), w, dest, delay);
                case Unary u when u.op().equals("~") -> {
                    if (u.operand() instanceof Binary b && Set.of("&", "|", "^").contains(b.op())) {
                        String op = switch (b.op()) { case "&" -> "NAND"; case "|" -> "NOR"; default -> "XNOR"; };
                        yield gate(op, operands(b, b.op()), w, cw, cs, dest, delay);
                    }
                    int in = gen(u.operand(), w, cw, cs, -1, 0);
                    int o = dest >= 0 ? dest : nets++;
                    node("not", "NOT").to("in", in).to("out", o).part.set("width", w).set("delay", delay);
                    yield o;
                }
                case Binary b when Set.of("&", "|", "^").contains(b.op()) ->
                        gate(switch (b.op()) { case "&" -> "AND"; case "|" -> "OR"; default -> "XOR"; }, operands(b, b.op()), w, cw, cs, dest, delay);
                case Binary b when b.op().equals("~^") || b.op().equals("^~") -> gate("XNOR", List.of(b.left(), b.right()), w, cw, cs, dest, delay);
                case Cond k when c.isConst(k.otherwise()) && c.compile(k.otherwise(), cw, cs).eval(null).resize(w).isAllZ() -> {
                    Type ct = c.type(k.cond());
                    if (ct.width() != 1) throw cannot(k.cond().pos(), "a " + ct.width() + "-bit tri-state enable");
                    int en = gen(k.cond(), 1, 1, ct.signed(), -1, 0);
                    int in = gen(k.then(), w, cw, cs, -1, 0);
                    int o = dest >= 0 ? dest : nets++;
                    node("tri", "TRISTATE").to("in", in).to("en", en).to("out", o).part.set("width", w).set("delay", delay);
                    yield o;
                }
                default -> throw cannot(e.pos(), describe(e));
            };
        }

        /** Flattens a chain of one associative operator into its operands. */
        List<Expr> operands(Expr e, String op) {
            if (e instanceof Binary b && b.op().equals(op)) {
                List<Expr> out = new ArrayList<>(operands(b.left(), op));
                out.addAll(operands(b.right(), op));
                return out;
            }
            return List.of(e);
        }

        int gate(String type, List<Expr> ins, int w, int cw, boolean cs, int dest, int delay) {
            List<Integer> in = new ArrayList<>();
            for (Expr x : ins) in.add(gen(x, w, cw, cs, -1, 0));
            // A gate takes at most 8 inputs: fold longer chains through inner gates of the base operator.
            String base = type.equals("NAND") ? "AND" : type.equals("NOR") ? "OR" : type.equals("XNOR") ? "XOR" : type;
            while (in.size() > 8) {
                List<Integer> chunk = new ArrayList<>(in.subList(0, 8));
                in.subList(0, 8).clear();
                in.addFirst(gateNode(base, chunk, w, -1, 0));
            }
            return gateNode(type, in, w, dest, delay);
        }

        int gateNode(String type, List<Integer> ins, int w, int dest, int delay) {
            int o = dest >= 0 ? dest : nets++;
            AutoLayout.Node n = node("g", type);
            for (int i = 0; i < ins.size(); i++) n.to("in" + i, ins.get(i));
            n.to("out", o).part.set("width", w).set("inputs", ins.size()).set("delay", delay);
            return o;
        }

        int constant(Value v) {
            String key = v.width() + ":" + v.val();
            Integer id = constants.get(key);
            if (id != null) return id;
            int o = nets++;
            node("c", "CONST").to("out", o).part.set("width", v.width()).set("value", "0x" + Long.toHexString(v.val()));
            constants.put(key, o);
            return o;
        }

        String describe(Expr e) {
            return switch (e) {
                case Binary b -> "operator '" + b.op() + "'";
                case Unary u -> "operator '" + u.op() + "'";
                case Index ix -> "a bit-select of a parameter";
                case Range r -> "a part-select of a parameter";
                case Cond k -> "the conditional operator (only 'c ? x : 'bz' tri-states are supported)";
                case SysCall s -> "system function " + s.name();
                default -> "this expression";
            };
        }

        /** 1-bit net for a gate terminal, as the elaborator evaluates it (an expression truncated to 1 bit). */
        int terminal(Expr e) {
            Type t = c.type(e);
            return gen(e, 1, Math.max(1, t.width()), t.signed(), -1, 0);
        }

        int outTerminal(Expr e) {
            if (!(e instanceof Id id) || c.var(id) == null) throw cannot(e.pos(), "a gate output that is not a plain net");
            c.lvalue(id, false);
            checkWidth(id, 1);
            return net(c.var(id));
        }

        void gate(GateInst g) {
            int d = g.delay() == null ? 0 : c.constSmall(g.delay(), "delay", 1_000_000_000);
            if (d < 0 || d > 1000) throw cannot(g.delay().pos(), "a delay outside 0..1000");
            List<Expr> t = g.terms();
            switch (g.type()) {
                case "not", "buf" -> {
                    if (t.size() < 2) throw err(g.pos(), g.type() + " needs at least one output and one input");
                    int in = terminal(t.getLast());
                    for (int k = 0; k < t.size() - 1; k++)
                        node(g.name() != null ? g.name() : "g", g.type().equals("not") ? "NOT" : "BUFFER")
                                .to("in", in).to("out", outTerminal(t.get(k))).part.set("delay", d);
                }
                case "bufif0", "bufif1" -> {
                    if (t.size() != 3) throw err(g.pos(), g.type() + " needs (output, input, control)");
                    int out = outTerminal(t.get(0)), in = terminal(t.get(1)), en = terminal(t.get(2));
                    if (g.type().equals("bufif0")) {
                        int inv = nets++;
                        node("not", "NOT").to("in", en).to("out", inv).part.set("delay", 0);
                        en = inv;
                    }
                    node(g.name() != null ? g.name() : "tri", "TRISTATE").to("in", in).to("en", en).to("out", out).part.set("delay", d);
                }
                default -> {
                    if (t.size() < 3) throw err(g.pos(), g.type() + " needs an output and at least two inputs");
                    if (t.size() > 9) throw cannot(g.pos(), "a gate with more than 8 inputs");
                    AutoLayout.Node n = node(g.name() != null ? g.name() : "g", g.type().toUpperCase());
                    for (int k = 1; k < t.size(); k++) n.to("in" + (k - 1), terminal(t.get(k)));
                    n.to("out", outTerminal(t.get(0))).part.set("inputs", t.size() - 1).set("delay", d);
                }
            }
        }

        void instance(ModInst mi) {
            ModuleDecl cm = modules.get(mi.module());
            if (cm == null) throw err(mi.pos(), "unknown module '" + mi.module() + "'");
            List<Decl> formal = ModuleInfo.overridable(cm);
            Map<String, Param> overrides = new LinkedHashMap<>();
            for (int i = 0; i < mi.params().size(); i++) {
                Conn pc = mi.params().get(i);
                if (pc.expr() == null) continue;
                String name = pc.name() != null ? pc.name() : i < formal.size() ? formal.get(i).name() : null;
                if (name == null || formal.stream().noneMatch(d -> d.name().equals(name)))
                    throw err(pc.pos(), "module '" + cm.name() + "' has no such overridable parameter");
                overrides.put(name, new Param(name, c.constant(pc.expr()), c.type(pc.expr()).signed()));
            }
            String child = module(cm, overrides, mi.pos());
            ModuleInfo ci = ModuleInfo.build(file, cm, overrides);
            AutoLayout.Node n = node(mi.name(), PartLibrary.SUB);
            n.part.set("circuit", child).set("label", mi.name());
            Set<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < mi.ports().size(); i++) {
                Conn pc = mi.ports().get(i);
                Var port = pc.name() != null ? ci.vars.get(pc.name()) : i < ci.ports.size() ? ci.ports.get(i) : null;
                if (port == null || port.dir == null) throw err(pc.pos(), "module '" + cm.name() + "' has no such port");
                if (!seen.add(port.name)) throw err(pc.pos(), "port '" + port.name + "' is connected twice");
                Expr e = pc.expr();
                if (e == null) continue;
                if (port.dir.equals("input")) n.to(port.name, expr(e, port.width()));
                else if (e instanceof Id id && c.var(id) != null && c.var(id).width() == port.width()) {
                    c.lvalue(id, false);
                    n.to(port.name, net(c.var(id)));
                } else {
                    int w = c.lvalue(e, false).width();
                    int o = nets++;
                    n.to(port.name, o);
                    assign(e, resize(o, port.width(), w, false, e.pos()));
                }
            }
        }

        // ---- registers ----

        void register(Proc p) {
            String shape = "an always block (only 'always @(posedge clk) q <= d;' registers, optionally with 'if (en)' "
                    + "and an asynchronous reset to 0, can be translated)";
            if (!(p.body() instanceof EventCtl ec) || ec.events().isEmpty() || ec.events().size() > 2
                    || ec.events().stream().anyMatch(ev -> ev.edge() == null || !(ev.expr() instanceof Id))) throw cannot(p.pos(), shape);
            Stmt body = unwrap(ec.body());
            Ast.Event clock = ec.events().get(0);
            Id rst = null;
            boolean rstLow = false;
            List<Assign> resets = null;
            if (ec.events().size() == 2) {
                if (!(body instanceof If f) || f.otherwise() == null) throw cannot(p.pos(), shape);
                Expr cond = f.cond();
                if (cond instanceof Unary u && (u.op().equals("!") || u.op().equals("~")) && u.operand() instanceof Id id) {
                    rst = id;
                    rstLow = true;
                } else if (cond instanceof Id id) rst = id;
                else throw cannot(cond.pos(), "a reset condition other than 'rst' or '!rst_n'");
                String name = rst.name();
                Ast.Event re = ec.events().stream().filter(ev -> ((Id) ev.expr()).name().equals(name)).findFirst()
                        .orElseThrow(() -> cannot(cond.pos(), "a reset that is not in the event list"));
                if (!re.edge().equals(rstLow ? "negedge" : "posedge"))
                    throw cannot(cond.pos(), "a reset whose edge does not match its active level");
                clock = ec.events().get(0) == re ? ec.events().get(1) : ec.events().get(0);
                resets = nonBlocking(f.then());
                body = unwrap(f.otherwise());
            }
            Id clk = (Id) clock.expr();
            if (c.var(clk) == null) throw cannot(clk.pos(), "a clock that is not a signal");
            checkWidth(clk, 1);
            if (rst != null) checkWidth(rst, 1);
            Expr en = null;
            if (body instanceof If g) {
                if (g.otherwise() != null) throw cannot(g.pos(), "an if/else inside a register (needs a multiplexer)");
                en = g.cond();
                Type et = c.type(en);
                if (et.width() != 1) throw cannot(en.pos(), "a " + et.width() + "-bit enable");
                body = unwrap(g.then());
            }
            List<Assign> loads = nonBlocking(body);
            if (resets != null) {
                Set<String> a = names(resets), b = names(loads);
                if (!a.equals(b)) throw cannot(p.pos(), "a reset branch that does not reset exactly the registers loaded (" + a + " vs " + b + ")");
                for (Assign r : resets)
                    if (!c.isConst(r.rhs()) || !c.constant(r.rhs()).isZero()) throw cannot(r.rhs().pos(), "a reset value other than 0");
            }
            int clkNet = net(c.var(clk));
            int enNet = en == null ? constant(Value.ONE) : terminal(en);
            int rstNet = constant(Value.ZERO);
            if (rst != null) {
                rstNet = net(c.var(rst));
                if (rstLow) {
                    int inv = nets++;
                    node("not", "NOT").to("in", rstNet).to("out", inv).part.set("delay", 0);
                    rstNet = inv;
                }
            }
            for (Assign a : loads) {
                Var q = c.var((Id) a.lhs());
                if (!registers.add(q)) throw cannot(a.pos(), "a second register process writing '" + q.name + "'");
                int d = expr(a.rhs(), q.width());
                node("ff", "DFF").to("D", d).to("CLK", clkNet).to("EN", enNet).to("RST", rstNet).to("Q", net(q)).part
                        .set("width", q.width()).set("edge", clock.edge().equals("negedge") ? "falling" : "rising").set("label", q.name);
            }
        }

        Stmt unwrap(Stmt s) {
            while (s instanceof Block b && b.body().size() == 1) s = b.body().get(0);
            return s;
        }

        List<Assign> nonBlocking(Stmt s) {
            List<Stmt> list = s instanceof Block b ? b.body() : List.of(s);
            List<Assign> out = new ArrayList<>();
            for (Stmt x : list) {
                if (!(x instanceof Assign a)) throw cannot(x.pos(), "a statement other than 'q <= expression;' in a register");
                if (a.blocking()) throw cannot(a.pos(), "a blocking assignment in a clocked block");
                if (!(a.lhs() instanceof Id id)) throw cannot(a.lhs().pos(), "a register assignment to a bit-select, part-select or concatenation");
                c.lvalue(id, true);
                out.add(a);
            }
            if (out.isEmpty()) throw cannot(s.pos(), "an empty register block");
            return out;
        }

        Set<String> names(List<Assign> as) {
            Set<String> out = new LinkedHashSet<>();
            for (Assign a : as) out.add(((Id) a.lhs()).name());
            return out;
        }
    }
}
