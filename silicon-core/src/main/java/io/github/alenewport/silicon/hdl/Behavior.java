package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.hdl.Ast.*;
import io.github.alenewport.silicon.hdl.ExprCompiler.Ev;
import io.github.alenewport.silicon.hdl.ExprCompiler.Lvalue;
import io.github.alenewport.silicon.hdl.ExprCompiler.Type;
import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * An {@code initial} or {@code always} block. The statement tree is compiled into a flat program
 * with jumps so the process can suspend at any delay or event control and resume later: delays
 * use simulator timers, event controls wake the process through its input nets (every net any of
 * its event or wait expressions reads).
 */
final class Behavior extends Component {
    static final long MAX_DELAY = 1L << 48;

    enum Op { ASSIGN, JUMP, BRANCH, DELAY, WAIT, WAITCOND, REPINIT, REPTEST, CASE, DISPLAY, WRITE, STROBE, MONITOR, FINISH }

    static final class Instr {
        final Op op;
        final Pos pos;
        Lvalue lv;
        Ev ev;
        boolean blocking;
        int target;
        int slot;
        String[] edges;
        Ev[] events;
        String kind;
        Ev[][] labels;
        int[] targets;
        List<Display.Arg> args;

        Instr(Op op, Pos pos) {
            this.op = op;
            this.pos = pos;
        }
    }

    private enum State { RUN, TIMER, EVENT, COND, DONE }

    private record Saved(int pc, State state, Value[] last, long[] counters) { }

    private final Instr[] code;
    private final HdlContext ctx;
    private final ExprCompiler c;
    private final String where;
    private final String scope;
    private final long[] counters;
    private int pc;
    private State state = State.DONE;
    private Value[] last;

    private Behavior(int[] inWidths, Instr[] code, int slots, HdlContext ctx, ExprCompiler c, String where, String scope) {
        super(inWidths, new int[0]);
        this.c = c;
        this.code = code;
        this.counters = new long[slots];
        this.ctx = ctx;
        this.where = where;
        this.scope = scope;
        withDelay(0);
    }

    /** A compiled process together with the nets it must listen to. */
    record Compiled(Behavior behavior, Net[] inputs) { }

    static Compiled compile(ExprCompiler c, Proc p, HdlContext ctx, String scope) {
        Builder b = new Builder(c);
        Stmt body = p.body();
        if (!p.initial() && body instanceof EventCtl e && e.events().stream().allMatch(ev -> ev.edge() == null)) {
            // Level-sensitive always block (@* or @(a or b)): run once at time 0, then on changes.
            b.stmt(e.body() == null ? new Null(e.pos()) : e.body());
            b.waitOn(e);
        } else b.stmt(body);
        if (!p.initial()) b.emit(Op.JUMP, p.pos()).target = 0;
        int[] widths = new int[b.listen.size()];
        Net[] nets = new Net[widths.length];
        int i = 0;
        for (Net n : b.listen) {
            nets[i] = n;
            widths[i++] = n.width();
        }
        String where = c.file + ":" + p.pos().line() + ":" + p.pos().col();
        return new Compiled(new Behavior(widths, b.code.toArray(new Instr[0]), b.slots, ctx, c, where, scope), nets);
    }

    @Override
    public String typeName() { return "process"; }

    @Override
    protected void init(Simulator sim) {
        pc = 0;
        last = null;
        java.util.Arrays.fill(counters, 0);
        state = State.RUN;
        run(sim);
    }

    @Override
    protected void evaluate(Simulator sim) {
        if (ctx.finished) return;
        if (state == State.EVENT) {
            Instr w = code[pc];
            boolean fire = false;
            for (int i = 0; i < w.events.length; i++) {
                Value v = w.events[i].eval(sim);
                if (edge(w.edges[i], last[i], v)) fire = true;
                last[i] = v;
            }
            if (!fire) return;
        } else if (state != State.COND || !Ops.isTrue(code[pc].ev.eval(sim))) return;
        pc++;
        state = State.RUN;
        run(sim);
    }

    @Override
    protected void onTimer(Simulator sim) {
        if (state != State.TIMER || ctx.finished) return;
        state = State.RUN;
        run(sim);
    }

    static boolean edge(String kind, Value prev, Value cur) {
        if (kind == null) return !prev.equals(cur);
        Value p = prev.bit(0), c = cur.bit(0);
        if (p.equals(c)) return false;
        return kind.equals("posedge") ? p.isZero() || c.isOne() : p.isOne() || c.isZero();
    }

    private void run(Simulator sim) {
        long limit = ctx.limits.maxStatementsPerActivation();
        for (long steps = 0; ; steps++) {
            if (ctx.finished || pc >= code.length) {
                state = State.DONE;
                return;
            }
            if (steps >= limit)
                throw new SimulationException(where + ": process executed " + limit + " statements at time " + sim.now()
                        + " without waiting (a loop with no delay or event control?)");
            Instr in = code[pc];
            switch (in.op) {
                case ASSIGN -> {
                    in.lv.write(sim, in.ev.eval(sim), in.blocking);
                    pc++;
                }
                case JUMP -> pc = in.target;
                case BRANCH -> pc = Ops.isTrue(in.ev.eval(sim)) ? pc + 1 : in.target;
                case DELAY -> {
                    pc++;
                    long d = amount(in, sim);
                    if (d == 0) continue;
                    sim.scheduleTimer(this, d);
                    state = State.TIMER;
                    return;
                }
                case WAIT -> {
                    last = new Value[in.events.length];
                    for (int i = 0; i < last.length; i++) last[i] = in.events[i].eval(sim);
                    state = State.EVENT;
                    return;
                }
                case WAITCOND -> {
                    if (!Ops.isTrue(in.ev.eval(sim))) {
                        state = State.COND;
                        return;
                    }
                    pc++;
                }
                case REPINIT -> {
                    counters[in.slot] = Math.max(0, amount(in, sim));
                    pc++;
                }
                case REPTEST -> {
                    if (counters[in.slot] <= 0) pc = in.target;
                    else {
                        counters[in.slot]--;
                        pc++;
                    }
                }
                case CASE -> {
                    Value v = in.ev.eval(sim);
                    int t = in.target;
                    search:
                    for (int i = 0; i < in.labels.length; i++)
                        for (Ev l : in.labels[i])
                            if (Ops.caseMatch(in.kind, v, l.eval(sim))) {
                                t = in.targets[i];
                                break search;
                            }
                    pc = t;
                }
                case DISPLAY, WRITE -> {
                    ctx.print(Display.format(in.args, sim, scope) + (in.op == Op.DISPLAY ? "\n" : ""));
                    pc++;
                }
                case STROBE -> {
                    ctx.strobe(in.args, scope);
                    pc++;
                }
                case MONITOR -> {
                    ctx.monitor(in.args, scope);
                    pc++;
                }
                case FINISH -> {
                    ctx.finished = true;
                    pc++;
                }
            }
        }
    }

    /** Value of a delay or repeat count; X/Z counts as 0. */
    private long amount(Instr in, Simulator sim) {
        Value v = in.ev.eval(sim);
        if (!v.isFullyKnown()) return 0;
        long n = in.blocking ? v.asSigned() : v.asLong();
        if (in.op == Op.DELAY && (n < 0 || n > MAX_DELAY))
            throw new SimulationException(c.file + ":" + in.pos.line() + ":" + in.pos.col() + ": delay " + n + " is out of range 0.." + MAX_DELAY);
        return n;
    }

    @Override
    protected Object saveState() { return new Saved(pc, state, last == null ? null : last.clone(), counters.clone()); }

    @Override
    protected void restoreState(Object s) {
        Saved v = (Saved) s;
        pc = v.pc;
        state = v.state;
        last = v.last == null ? null : v.last.clone();
        System.arraycopy(v.counters, 0, counters, 0, counters.length);
    }

    /** Compiles statements into the flat program. */
    private static final class Builder {
        final ExprCompiler c;
        final List<Instr> code = new ArrayList<>();
        final Set<Net> listen = new LinkedHashSet<>();
        int slots;

        Builder(ExprCompiler c) { this.c = c; }

        Instr emit(Op op, Pos pos) {
            Instr i = new Instr(op, pos);
            code.add(i);
            return i;
        }

        int here() { return code.size(); }

        Instr withValue(Op op, Pos pos, Expr e) {
            Instr i = emit(op, pos);
            i.ev = c.self(e);
            i.blocking = c.type(e).signed();
            return i;
        }

        void stmt(Stmt s) {
            switch (s) {
                case Block b -> b.body().forEach(this::stmt);
                case Assign a -> {
                    Lvalue lv = c.lvalue(a.lhs(), true);
                    Instr i = emit(Op.ASSIGN, a.pos());
                    i.lv = lv;
                    i.ev = c.rvalue(a.rhs(), lv.width());
                    i.blocking = a.blocking();
                }
                case If f -> {
                    Instr br = withValue(Op.BRANCH, f.pos(), f.cond());
                    stmt(f.then());
                    if (f.otherwise() != null) {
                        Instr j = emit(Op.JUMP, f.pos());
                        br.target = here();
                        stmt(f.otherwise());
                        j.target = here();
                    } else br.target = here();
                }
                case Case cs -> caseStmt(cs);
                case For f -> {
                    stmt(f.init());
                    int top = here();
                    Instr br = withValue(Op.BRANCH, f.pos(), f.cond());
                    stmt(f.body());
                    stmt(f.step());
                    emit(Op.JUMP, f.pos()).target = top;
                    br.target = here();
                }
                case While w -> {
                    int top = here();
                    Instr br = withValue(Op.BRANCH, w.pos(), w.cond());
                    stmt(w.body());
                    emit(Op.JUMP, w.pos()).target = top;
                    br.target = here();
                }
                case Repeat r -> {
                    int slot = slots++;
                    withValue(Op.REPINIT, r.pos(), r.count()).slot = slot;
                    int top = here();
                    Instr t = emit(Op.REPTEST, r.pos());
                    t.slot = slot;
                    stmt(r.body());
                    emit(Op.JUMP, r.pos()).target = top;
                    t.target = here();
                }
                case Forever f -> {
                    int top = here();
                    stmt(f.body());
                    emit(Op.JUMP, f.pos()).target = top;
                }
                case Delay d -> {
                    withValue(Op.DELAY, d.pos(), d.amount());
                    if (d.body() != null) stmt(d.body());
                }
                case EventCtl e -> {
                    waitOn(e);
                    if (e.body() != null) stmt(e.body());
                }
                case Wait w -> {
                    withValue(Op.WAITCOND, w.pos(), w.cond());
                    listenTo(w.cond());
                    if (w.body() != null) stmt(w.body());
                }
                case SysTask t -> sysTask(t);
                case Null _ -> { }
            }
        }

        void waitOn(EventCtl e) {
            Instr i = emit(Op.WAIT, e.pos());
            List<Ast.Event> evs = e.events();
            if (evs.isEmpty()) {
                Set<Var> reads = new LinkedHashSet<>();
                if (e.body() != null) collectReads(e.body(), reads);
                if (reads.isEmpty()) throw c.err(e.pos(), "@* has nothing to wait for");
                evs = new ArrayList<>();
                for (Var v : reads) evs.add(new Ast.Event(null, new Id(e.pos(), v.name)));
            }
            i.edges = new String[evs.size()];
            i.events = new Ev[evs.size()];
            for (int k = 0; k < evs.size(); k++) {
                i.edges[k] = evs.get(k).edge();
                i.events[k] = c.self(evs.get(k).expr());
                listenTo(evs.get(k).expr());
            }
        }

        void listenTo(Expr e) {
            Set<Var> vs = new LinkedHashSet<>();
            c.reads(e, vs);
            if (vs.isEmpty()) throw c.err(e.pos(), "event or wait expression reads no signal, so it would never change");
            for (Var v : vs) listen.add(v.net);
        }

        void caseStmt(Case cs) {
            Type t = c.type(cs.expr());
            int w = t.width();
            boolean signed = t.signed();
            for (CaseItem it : cs.items())
                for (Expr l : it.labels()) {
                    Type lt = c.type(l);
                    w = Math.max(w, lt.width());
                    signed &= lt.signed();
                }
            Instr ci = emit(Op.CASE, cs.pos());
            ci.ev = c.compile(cs.expr(), w, signed);
            ci.kind = cs.kind();
            List<Ev[]> labels = new ArrayList<>();
            List<Integer> targets = new ArrayList<>();
            List<Instr> exits = new ArrayList<>();
            int dflt = -1;
            for (CaseItem it : cs.items()) {
                int start = here();
                if (it.labels().isEmpty()) dflt = start;
                else {
                    Ev[] ls = new Ev[it.labels().size()];
                    for (int k = 0; k < ls.length; k++) ls[k] = c.compile(it.labels().get(k), w, signed);
                    labels.add(ls);
                    targets.add(start);
                }
                stmt(it.body());
                exits.add(emit(Op.JUMP, it.pos()));
            }
            int end = here();
            for (Instr j : exits) j.target = end;
            ci.labels = labels.toArray(new Ev[0][]);
            ci.targets = targets.stream().mapToInt(Integer::intValue).toArray();
            ci.target = dflt >= 0 ? dflt : end;
        }

        void sysTask(SysTask t) {
            switch (t.name()) {
                case "$display", "$write", "$strobe", "$monitor" -> {
                    Op op = switch (t.name()) {
                        case "$display" -> Op.DISPLAY;
                        case "$write" -> Op.WRITE;
                        case "$strobe" -> Op.STROBE;
                        default -> Op.MONITOR;
                    };
                    emit(op, t.pos()).args = Display.compile(c, t.args());
                }
                case "$finish", "$stop" -> emit(Op.FINISH, t.pos());
                case "$dumpfile", "$dumpvars", "$dumpon", "$dumpoff", "$dumpall", "$timeformat" -> { }
                default -> throw c.err(t.pos(), "unsupported system task " + t.name());
            }
        }

        private void collectReads(Stmt s, Set<Var> out) {
            switch (s) {
                case Block b -> b.body().forEach(x -> collectReads(x, out));
                case Assign a -> c.reads(a.rhs(), out);
                case If f -> {
                    c.reads(f.cond(), out);
                    collectReads(f.then(), out);
                    if (f.otherwise() != null) collectReads(f.otherwise(), out);
                }
                case Case cs -> {
                    c.reads(cs.expr(), out);
                    for (CaseItem it : cs.items()) {
                        it.labels().forEach(l -> c.reads(l, out));
                        collectReads(it.body(), out);
                    }
                }
                case For f -> {
                    collectReads(f.init(), out);
                    c.reads(f.cond(), out);
                    collectReads(f.step(), out);
                    collectReads(f.body(), out);
                }
                case While w -> {
                    c.reads(w.cond(), out);
                    collectReads(w.body(), out);
                }
                case Repeat r -> {
                    c.reads(r.count(), out);
                    collectReads(r.body(), out);
                }
                case Forever f -> collectReads(f.body(), out);
                case Delay d -> { if (d.body() != null) collectReads(d.body(), out); }
                case EventCtl e -> { if (e.body() != null) collectReads(e.body(), out); }
                case Wait w -> {
                    c.reads(w.cond(), out);
                    if (w.body() != null) collectReads(w.body(), out);
                }
                case SysTask t -> t.args().forEach(x -> { if (!(x instanceof Str)) c.reads(x, out); });
                case Null _ -> { }
            }
        }
    }
}
