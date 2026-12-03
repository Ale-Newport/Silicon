package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.hdl.Ast.*;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Type-checks expressions and compiles them into evaluator trees, applying the IEEE 1364 rules
 * for expression width (context- vs self-determined operands) and signedness.
 */
final class ExprCompiler {
    /** A compiled expression. {@code sim} supplies {@code $time}; it is null for constants. */
    @FunctionalInterface
    interface Ev {
        Value eval(Simulator sim);
    }

    record Type(int width, boolean signed) { }

    /** A parameter value. */
    record Param(String name, Value value, boolean signed) { }

    /** Part of an assignment target: {@code width} bits of {@code var} starting at storage bit {@code lo}. */
    record LvPart(Var var, int lo, int width) { }

    /** An assignment target; parts are listed MSB first, as in a concatenation. */
    record Lvalue(List<LvPart> parts, int width) {
        void write(Simulator sim, Value v, boolean blocking) {
            int off = 0;
            for (int i = parts.size() - 1; i >= 0; i--) {
                LvPart p = parts.get(i);
                p.var.driver.write(sim, p.lo, v.slice(off, p.width), blocking);
                off += p.width;
            }
        }
    }

    private static final Set<String> ARITH = Set.of("+", "-", "*", "/", "%");
    private static final Set<String> BITWISE = Set.of("&", "|", "^", "~^", "^~");
    private static final Set<String> SHIFT = Set.of("<<", ">>", "<<<", ">>>");
    private static final Set<String> COMPARE = Set.of("<", "<=", ">", ">=", "==", "!=", "===", "!==");

    final String file;
    private final Map<String, ?> names;
    private final boolean constOnly;

    /** {@code names} maps identifiers to {@link Param}s and {@link Var}s. */
    ExprCompiler(String file, Map<String, ?> names) { this(file, names, false); }

    private ExprCompiler(String file, Map<String, ?> names, boolean constOnly) {
        this.file = file;
        this.names = names;
        this.constOnly = constOnly;
    }

    HdlException err(Pos at, String msg) { return new HdlException(file, at.line(), at.col(), msg); }

    private Object lookup(Id id) {
        Object o = names.get(id.name());
        if (o == null) throw err(id.pos(), "undeclared identifier '" + id.name() + "'");
        if (constOnly && o instanceof Var) throw err(id.pos(), "'" + id.name() + "' is not a constant (only parameters may appear here)");
        return o;
    }

    /** The variable or net named by {@code id}, or null if it is a parameter. */
    Var var(Id id) { return lookup(id) instanceof Var v ? v : null; }

    // ---- constants ----

    /** Evaluates a constant expression (literals and parameters) with its self-determined type. */
    Value constant(Expr e) {
        ExprCompiler c = constOnly ? this : new ExprCompiler(file, names, true);
        return c.self(e).eval(null);
    }

    /** Evaluates a constant expression assigned to a {@code w}-bit target. */
    Value rvalueConst(Expr e, int w) {
        ExprCompiler c = constOnly ? this : new ExprCompiler(file, names, true);
        return c.rvalue(e, w).eval(null);
    }

    /** A constant expression as an integer; X/Z bits are an error. */
    long constInt(Expr e, String what) {
        ExprCompiler c = constOnly ? this : new ExprCompiler(file, names, true);
        Type t = c.type(e);
        Value v = c.compile(e, t.width, t.signed).eval(null);
        if (!v.isFullyKnown()) throw err(e.pos(), what + " has unknown (x/z) bits");
        return t.signed ? v.asSigned() : v.asLong();
    }

    /** A constant converted to an int within ±{@code limit}. */
    int constSmall(Expr e, String what, int limit) {
        long v = constInt(e, what);
        if (Math.abs(v) > limit) throw err(e.pos(), what + " " + v + " is out of range (limit " + limit + ")");
        return (int) v;
    }

    boolean isConst(Expr e) {
        return switch (e) {
            case Num n -> true;
            case Str s -> false;
            case Id id -> names.get(id.name()) instanceof Param;
            case Index ix -> isConst(ix.base()) && isConst(ix.index());
            case Range r -> isConst(r.base()) && isConst(r.msb()) && isConst(r.lsb());
            case Unary u -> isConst(u.operand());
            case Binary b -> isConst(b.left()) && isConst(b.right());
            case Cond c -> isConst(c.cond()) && isConst(c.then()) && isConst(c.otherwise());
            case Concat c -> c.items().stream().allMatch(this::isConst);
            case Repl r -> isConst(r.count()) && isConst(r.body());
            case SysCall s -> !s.name().equals("$time") && s.args().stream().allMatch(this::isConst);
        };
    }

    // ---- types ----

    Type type(Expr e) {
        Type t = switch (e) {
            case Num n -> new Type(n.value().width(), n.signed());
            case Str s -> throw err(s.pos(), "string literals are only allowed as $display arguments");
            case Id id -> lookup(id) instanceof Param p ? new Type(p.value().width(), p.signed()) : new Type(((Var) lookup(id)).width(), ((Var) lookup(id)).signed);
            case Index ix -> {
                lookup(ix.base());
                type(ix.index());
                yield new Type(1, false);
            }
            case Range r -> new Type(rangeOf(r)[1], false);
            case Unary u -> {
                Type o = type(u.operand());
                yield switch (u.op()) {
                    case "+", "-", "~" -> o;
                    default -> new Type(1, false);
                };
            }
            case Binary b -> {
                Type l = type(b.left()), r = type(b.right());
                String op = b.op();
                if (ARITH.contains(op) || BITWISE.contains(op)) yield new Type(Math.max(l.width, r.width), l.signed && r.signed);
                if (SHIFT.contains(op)) yield l;
                yield new Type(1, false);
            }
            case Cond c -> {
                type(c.cond());
                Type a = type(c.then()), b = type(c.otherwise());
                yield new Type(Math.max(a.width, b.width), a.signed && b.signed);
            }
            case Concat c -> {
                int w = 0;
                for (Expr x : c.items()) w += type(x).width;
                yield new Type(w, false);
            }
            case Repl r -> {
                long n = constInt(r.count(), "replication count");
                if (n < 1 || n > 64) throw err(r.count().pos(), "replication count must be 1..64, got " + n);
                yield new Type((int) n * type(r.body()).width, false);
            }
            case SysCall s -> switch (s.name()) {
                case "$time" -> {
                    if (constOnly) throw err(s.pos(), "$time is not a constant");
                    yield new Type(64, false);
                }
                case "$signed", "$unsigned" -> {
                    if (s.args().size() != 1) throw err(s.pos(), s.name() + " takes one argument");
                    yield new Type(type(s.args().get(0)).width, s.name().equals("$signed"));
                }
                default -> throw err(s.pos(), "unsupported system function " + s.name());
            };
        };
        if (t.width > Value.MAX_WIDTH) throw err(e.pos(), "expression is " + t.width + " bits wide; at most 64 bits are supported");
        return t;
    }

    // ---- compilation ----

    /** Evaluator for {@code e} used where the result is {@code w} bits wide (assignments, ports). */
    Ev rvalue(Expr e, int w) {
        Type t = type(e);
        int cw = Math.max(t.width, w);
        Ev ev = compile(e, cw, t.signed);
        return cw == w ? ev : sim -> ev.eval(sim).resize(w);
    }

    /** Evaluator for a self-determined expression. */
    Ev self(Expr e) {
        Type t = type(e);
        return compile(e, t.width, t.signed);
    }

    /** Compiles {@code e} in a context of {@code w} bits; {@code s} is the signedness of the enclosing expression. */
    Ev compile(Expr e, int w, boolean s) {
        return switch (e) {
            case Num n -> {
                Value v = Ops.ext(n.value(), w, s);
                yield sim -> v;
            }
            case Str str -> throw err(str.pos(), "string literals are only allowed as $display arguments");
            case Id id -> {
                if (lookup(id) instanceof Param p) {
                    Value v = Ops.ext(p.value(), w, s);
                    yield sim -> v;
                }
                Var v = (Var) lookup(id);
                yield sim -> Ops.ext(v.read(), w, s);
            }
            case Index ix -> extend(bitSelect(ix), w);
            case Range r -> {
                int[] lw = rangeOf(r);
                Ev base = baseOf(r.base());
                yield extend(sim -> base.eval(sim).slice(lw[0], lw[1]), w);
            }
            case Unary u -> {
                String op = u.op();
                if (op.equals("+") || op.equals("-") || op.equals("~")) {
                    Ev a = compile(u.operand(), w, s);
                    yield sim -> Ops.unary(op, a.eval(sim));
                }
                Ev a = self(u.operand());
                yield extend(sim -> Ops.unary(op, a.eval(sim)), w);
            }
            case Binary b -> binary(b, w, s);
            case Cond c -> {
                Ev cond = self(c.cond()), t = compile(c.then(), w, s), f = compile(c.otherwise(), w, s);
                yield sim -> {
                    Value cv = Ops.truth(cond.eval(sim));
                    if (cv.isOne()) return t.eval(sim);
                    if (cv.isZero()) return f.eval(sim);
                    return Ops.merge(t.eval(sim), f.eval(sim));
                };
            }
            case Concat c -> {
                List<Ev> items = new ArrayList<>();
                for (Expr x : c.items()) items.add(self(x));
                type(c);
                yield extend(sim -> {
                    Value r = items.get(items.size() - 1).eval(sim);
                    for (int i = items.size() - 2; i >= 0; i--) r = r.concat(items.get(i).eval(sim));
                    return r;
                }, w);
            }
            case Repl r -> {
                int n = type(r).width / type(r.body()).width;
                Ev body = self(r.body());
                yield extend(sim -> {
                    Value one = body.eval(sim), acc = one;
                    for (int i = 1; i < n; i++) acc = acc.concat(one);
                    return acc;
                }, w);
            }
            case SysCall sc -> {
                type(sc);
                if (sc.name().equals("$time")) yield extend(sim -> Value.of(64, sim.now()), w);
                Ev a = self(sc.args().get(0));
                yield sim -> Ops.ext(a.eval(sim), w, s);
            }
        };
    }

    private static Ev extend(Ev e, int w) { return sim -> Ops.ext(e.eval(sim), w, false); }

    private Ev binary(Binary b, int w, boolean s) {
        String op = b.op();
        if (ARITH.contains(op) || BITWISE.contains(op)) {
            Ev l = compile(b.left(), w, s), r = compile(b.right(), w, s);
            if (ARITH.contains(op)) return sim -> Ops.arith(op, l.eval(sim), r.eval(sim), s);
            return sim -> Ops.bitwise(op, l.eval(sim), r.eval(sim));
        }
        if (SHIFT.contains(op)) {
            Ev l = compile(b.left(), w, s), r = self(b.right());
            return sim -> Ops.shift(op, l.eval(sim), r.eval(sim), s);
        }
        if (COMPARE.contains(op)) {
            Type tl = type(b.left()), tr = type(b.right());
            int cw = Math.max(tl.width, tr.width);
            boolean cs = tl.signed && tr.signed;
            Ev l = compile(b.left(), cw, cs), r = compile(b.right(), cw, cs);
            return extend(sim -> Ops.compare(op, l.eval(sim), r.eval(sim), cs), w);
        }
        Ev l = self(b.left()), r = self(b.right());
        return extend(sim -> Ops.logical(op, l.eval(sim), r.eval(sim)), w);
    }

    /** Evaluator for the whole value of a selectable name. */
    private Ev baseOf(Id id) {
        if (lookup(id) instanceof Param p) {
            Value v = p.value();
            return sim -> v;
        }
        Var v = (Var) lookup(id);
        return sim -> v.read();
    }

    private Var declared(Id id) {
        if (lookup(id) instanceof Param p) return new Var(p.name(), id.pos(), null, false, p.signed(), p.value().width() - 1, 0);
        return (Var) lookup(id);
    }

    private Ev bitSelect(Index ix) {
        Var d = declared(ix.base());
        Ev base = baseOf(ix.base());
        if (isConst(ix.index())) {
            int p = bitOf(ix);
            return sim -> base.eval(sim).bit(p);
        }
        Type it = type(ix.index());
        Ev idx = self(ix.index());
        return sim -> {
            Value iv = idx.eval(sim);
            if (!iv.isFullyKnown()) return Value.X;
            int p = d.position(it.signed ? iv.asSigned() : iv.asLong());
            return p < 0 ? Value.X : base.eval(sim).bit(p);
        };
    }

    /** Storage position of a constant bit-select. */
    int bitOf(Index ix) {
        Var d = declared(ix.base());
        long i = constInt(ix.index(), "bit index");
        int p = d.position(i);
        if (p < 0) throw err(ix.index().pos(), "bit index " + i + " is outside " + ix.base().name() + "[" + d.msb + ":" + d.lsb + "]");
        return p;
    }

    /** Storage {lo, width} of a constant part-select. */
    int[] rangeOf(Range r) {
        Var d = declared(r.base());
        if (!isConst(r.msb()) || !isConst(r.lsb())) throw err(r.pos(), "part-select bounds must be constant");
        long m = constInt(r.msb(), "part-select bound"), l = constInt(r.lsb(), "part-select bound");
        int pm = d.position(m), pl = d.position(l);
        if (pm < 0 || pl < 0) throw err(r.pos(), "part-select [" + m + ":" + l + "] is outside " + r.base().name() + "[" + d.msb + ":" + d.lsb + "]");
        if (pm < pl) throw err(r.pos(), "part-select [" + m + ":" + l + "] is reversed relative to " + r.base().name() + "[" + d.msb + ":" + d.lsb + "]");
        return new int[]{pl, pm - pl + 1};
    }

    // ---- assignment targets and sensitivity ----

    /** Compiles an assignment target. Procedural targets must be variables; continuous ones nets. */
    Lvalue lvalue(Expr e, boolean procedural) {
        List<LvPart> parts = new ArrayList<>();
        collect(e, parts, procedural);
        int w = parts.stream().mapToInt(LvPart::width).sum();
        if (w > Value.MAX_WIDTH) throw err(e.pos(), "assignment target is " + w + " bits wide; at most 64 bits are supported");
        return new Lvalue(List.copyOf(parts), w);
    }

    private void collect(Expr e, List<LvPart> out, boolean procedural) {
        switch (e) {
            case Id id -> {
                Var v = target(id, procedural);
                out.add(new LvPart(v, 0, v.width()));
            }
            case Index ix -> {
                Var v = target(ix.base(), procedural);
                if (!isConst(ix.index())) throw err(ix.pos(), "assignment targets need a constant bit index");
                long i = constInt(ix.index(), "bit index");
                int p = v.position(i);
                if (p < 0) throw err(ix.index().pos(), "bit index " + i + " is outside " + v.name + "[" + v.msb + ":" + v.lsb + "]");
                out.add(new LvPart(v, p, 1));
            }
            case Range r -> {
                Var v = target(r.base(), procedural);
                int[] lw = rangeOf(r);
                out.add(new LvPart(v, lw[0], lw[1]));
            }
            case Concat c -> {
                for (Expr x : c.items()) collect(x, out, procedural);
            }
            default -> throw err(e.pos(), "invalid assignment target");
        }
    }

    private Var target(Id id, boolean procedural) {
        Object o = names.get(id.name());
        if (o == null) throw err(id.pos(), "undeclared identifier '" + id.name() + "'");
        if (!(o instanceof Var v)) throw err(id.pos(), "cannot assign to parameter '" + id.name() + "'");
        if (procedural && !v.reg) throw err(id.pos(), "procedural assignment to net '" + v.name + "' (declare it as reg)");
        if (!procedural && v.reg) throw err(id.pos(), "continuous assignment to variable '" + v.name + "' (declare it as wire)");
        return v;
    }

    /** Adds every variable or net read by {@code e} to {@code out}. */
    void reads(Expr e, Set<Var> out) {
        switch (e) {
            case Num n -> { }
            case Str s -> { }
            case Id id -> {
                if (names.get(id.name()) instanceof Var v) out.add(v);
            }
            case Index ix -> {
                reads(ix.base(), out);
                reads(ix.index(), out);
            }
            case Range r -> reads(r.base(), out);
            case Unary u -> reads(u.operand(), out);
            case Binary b -> {
                reads(b.left(), out);
                reads(b.right(), out);
            }
            case Cond c -> {
                reads(c.cond(), out);
                reads(c.then(), out);
                reads(c.otherwise(), out);
            }
            case Concat c -> c.items().forEach(x -> reads(x, out));
            case Repl r -> reads(r.body(), out);
            case SysCall s -> s.args().forEach(x -> reads(x, out));
        }
    }
}
