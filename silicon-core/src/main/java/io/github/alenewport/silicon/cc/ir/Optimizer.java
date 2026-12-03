package io.github.alenewport.silicon.cc.ir;

import io.github.alenewport.silicon.cc.ir.Ir.Block;
import io.github.alenewport.silicon.cc.ir.Ir.Function;
import io.github.alenewport.silicon.cc.ir.Ir.Imm;
import io.github.alenewport.silicon.cc.ir.Ir.Insn;
import io.github.alenewport.silicon.cc.ir.Ir.Kind;
import io.github.alenewport.silicon.cc.ir.Ir.Op;
import io.github.alenewport.silicon.cc.ir.Ir.Reg;
import io.github.alenewport.silicon.cc.ir.Ir.Value;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * IR optimizations. Value-based passes are block-local (the IR is not SSA, so facts are dropped at
 * block boundaries); dead code elimination uses global liveness. Passes run to a fixed point.
 * Volatile loads, stores, calls and inline asm are never removed or reordered.
 */
public final class Optimizer {
    private static final int MAX_ROUNDS = 20;

    /** Individually toggleable passes. */
    public record Options(boolean constantFolding, boolean algebraic, boolean copyPropagation, boolean cse,
                          boolean deadCode, boolean unreachableBlocks, boolean strengthReduction) {
        public static final Options NONE = new Options(false, false, false, false, false, false, false);
        public static final Options ALL = new Options(true, true, true, true, true, true, true);

        public boolean any() { return constantFolding || algebraic || copyPropagation || cse || deadCode || unreachableBlocks || strengthReduction; }
    }

    private Optimizer() { }

    public static void optimize(Ir.Module m, Options o) {
        if (!o.any()) return;
        for (Function f : m.functions) optimize(f, o);
    }

    static void optimize(Function f, Options o) {
        for (int round = 0; round < MAX_ROUNDS; round++) {
            boolean changed = false;
            if (o.unreachableBlocks) changed |= simplifyCfg(f);
            for (Block b : f.blocks) changed |= local(b, o);
            if (o.deadCode) changed |= deadCode(f);
            if (!changed) return;
        }
    }

    // ---- block-local value passes ----

    private record Expr(Op op, Value a, Value b) { }

    private static boolean local(Block b, Options o) {
        boolean changed = false;
        Map<Integer, Value> known = new HashMap<>();    // reg -> constant or copied register
        Map<Expr, Reg> avail = new HashMap<>();         // available pure expressions
        Map<String, Reg> availSym = new HashMap<>();    // SYM/FRAME results
        List<Insn> insns = b.insns;
        for (int k = 0; k < insns.size(); k++) {
            Insn i = insns.get(k);
            // 1. substitute operands
            Value a = subst(i.a, known, o), bb = subst(i.b, known, o);
            if (!Objects.equals(a, i.a) || !Objects.equals(bb, i.b)) { i.a = a; i.b = bb; changed = true; }
            if (i.args != null) {
                for (int j = 0; j < i.args.size(); j++) {
                    Value v = subst(i.args.get(j), known, o);
                    if (!v.equals(i.args.get(j))) { i.args.set(j, v); changed = true; }
                }
            }
            // 2. simplify
            Insn n = simplify(i, o);
            if (o.cse && n.kind == Kind.BIN) {
                Reg prev = avail.get(new Expr(n.op, n.a, n.b));
                if (prev != null) n = mov(n, prev);
            } else if (o.cse && (n.kind == Kind.SYM || n.kind == Kind.FRAME)) {
                Reg prev = availSym.get(key(n));
                if (prev != null) n = mov(n, prev);
            }
            if (n != i) { insns.set(k, n); changed = true; }
            // 3. kill facts about the redefined register
            if (n.dst != null) {
                Reg d = n.dst;
                known.remove(d.id());
                known.values().removeIf(v -> v.equals(d));
                avail.entrySet().removeIf(e -> e.getValue().equals(d) || d.equals(e.getKey().a) || d.equals(e.getKey().b));
                availSym.values().removeIf(v -> v.equals(d));
            }
            // 4. record new facts
            if (n.kind == Kind.MOV && !n.a.equals(n.dst)) known.put(n.dst.id(), n.a);
            if (n.kind == Kind.BIN && !n.dst.equals(n.a) && !n.dst.equals(n.b)) avail.put(new Expr(n.op, n.a, n.b), n.dst);
            if (n.kind == Kind.SYM || n.kind == Kind.FRAME) availSym.put(key(n), n.dst);
        }
        return changed;
    }

    private static String key(Insn i) { return i.kind == Kind.SYM ? "s" + i.sym : "f" + i.slot; }

    private static Value subst(Value v, Map<Integer, Value> known, Options o) {
        if (!(v instanceof Reg r)) return v;
        Value k = known.get(r.id());
        if (k instanceof Imm && o.constantFolding) return k;
        if (k instanceof Reg && o.copyPropagation) return k;
        return v;
    }

    private static Insn mov(Insn from, Value src) {
        Insn m = new Insn(Kind.MOV);
        m.dst = from.dst;
        m.a = src;
        m.pos = from.pos;
        return m;
    }

    private static boolean isPow2(int v) { return v > 0 && Integer.bitCount(v) == 1; }

    private static final Map<Op, Op> MIRROR = Map.of(Op.LT, Op.GT, Op.GT, Op.LT, Op.LE, Op.GE, Op.GE, Op.LE,
            Op.LTU, Op.GTU, Op.GTU, Op.LTU, Op.LEU, Op.GEU, Op.GEU, Op.LEU, Op.EQ, Op.EQ, Op.NE, Op.NE);

    /** Returns a simplified replacement for {@code i} (or {@code i} itself). */
    static Insn simplify(Insn i, Options o) {
        if (i.kind == Kind.BR && o.constantFolding && i.a instanceof Imm c) {
            Insn j = new Insn(Kind.JUMP);
            j.t = c.value() != 0 ? i.t : i.f;
            j.pos = i.pos;
            return j;
        }
        if (i.kind != Kind.BIN) return i;
        Value a = i.a, b = i.b;
        if (o.constantFolding && a instanceof Imm x && b instanceof Imm y) return mov(i, new Imm(i.op.eval(x.value(), y.value())));
        if (!o.algebraic && !o.strengthReduction) return i;
        // canonical form: immediate on the right
        if (a instanceof Imm && b instanceof Reg && (i.op.isCommutative() || MIRROR.containsKey(i.op)) && o.algebraic) {
            Insn s = new Insn(Kind.BIN);
            s.op = i.op.isCommutative() ? i.op : MIRROR.get(i.op);
            s.dst = i.dst;
            s.a = b;
            s.b = a;
            s.pos = i.pos;
            i = s;
            a = i.a;
            b = i.b;
        }
        if (o.algebraic) {
            if (b instanceof Imm y) {
                int c = y.value();
                switch (i.op) {
                    case ADD, SUB, OR, XOR, SHL, SHR, SAR -> { if (c == 0 || (c & 31) == 0 && (i.op == Op.SHL || i.op == Op.SHR || i.op == Op.SAR)) return mov(i, a); }
                    case MUL -> { if (c == 1) return mov(i, a); if (c == 0) return mov(i, b); }
                    case DIV, DIVU -> { if (c == 1) return mov(i, a); }
                    case REM, REMU -> { if (c == 1) return mov(i, new Imm(0)); }
                    case AND -> { if (c == -1) return mov(i, a); if (c == 0) return mov(i, b); }
                    case LTU -> { if (c == 0) return mov(i, new Imm(0)); }
                    case GEU -> { if (c == 0) return mov(i, new Imm(1)); }
                    default -> { }
                }
            }
            if (a instanceof Imm x && x.value() == 0 && (i.op == Op.SHL || i.op == Op.SHR || i.op == Op.SAR || i.op == Op.MUL || i.op == Op.AND))
                return mov(i, a);
            if (a instanceof Reg && a.equals(b)) {
                switch (i.op) {
                    case SUB, XOR, NE, LT, LTU, GT, GTU -> { return mov(i, new Imm(0)); }
                    case EQ, LE, LEU, GE, GEU -> { return mov(i, new Imm(1)); }
                    case AND, OR -> { return mov(i, a); }
                    default -> { }
                }
            }
        }
        if (o.strengthReduction && b instanceof Imm y && isPow2(y.value()) && y.value() > 1) {
            int sh = Integer.numberOfTrailingZeros(y.value());
            Op op = switch (i.op) {
                case MUL -> Op.SHL;
                case DIVU -> Op.SHR;
                case REMU -> Op.AND;
                default -> null;
            };
            if (op != null) {
                Insn s = new Insn(Kind.BIN);
                s.op = op;
                s.dst = i.dst;
                s.a = a;
                s.b = new Imm(op == Op.AND ? y.value() - 1 : sh);
                s.pos = i.pos;
                return s;
            }
        }
        return i;
    }

    // ---- dead code elimination ----

    /** Computes live-out register sets per block (classic backward dataflow). */
    public static Map<Block, BitSet> liveOut(Function f) {
        Map<Block, BitSet> use = new IdentityHashMap<>(), def = new IdentityHashMap<>(), in = new IdentityHashMap<>(), out = new IdentityHashMap<>();
        Map<Block, List<Block>> preds = predecessors(f);
        for (Block b : f.blocks) {
            BitSet u = new BitSet(), d = new BitSet();
            for (Insn i : b.insns) {
                for (Value v : i.uses()) if (v instanceof Reg r && !d.get(r.id())) u.set(r.id());
                if (i.dst != null) d.set(i.dst.id());
            }
            use.put(b, u);
            def.put(b, d);
            in.put(b, (BitSet) u.clone());
            out.put(b, new BitSet());
        }
        Deque<Block> work = new ArrayDeque<>(f.blocks);
        Set<Block> queued = new HashSet<>(f.blocks);
        while (!work.isEmpty()) {
            Block b = work.poll();
            queued.remove(b);
            BitSet o = new BitSet();
            for (Block s : b.successors()) o.or(in.get(s));
            out.put(b, o);
            BitSet ni = (BitSet) o.clone();
            ni.andNot(def.get(b));
            ni.or(use.get(b));
            if (!ni.equals(in.get(b))) {
                in.put(b, ni);
                for (Block p : preds.get(b)) if (queued.add(p)) work.add(p);
            }
        }
        return out;
    }

    static Map<Block, List<Block>> predecessors(Function f) {
        Map<Block, List<Block>> preds = new IdentityHashMap<>();
        for (Block b : f.blocks) preds.put(b, new ArrayList<>());
        for (Block b : f.blocks) for (Block s : b.successors()) preds.get(s).add(b);
        return preds;
    }

    private static boolean deadCode(Function f) {
        boolean changed = false;
        Map<Block, BitSet> out = liveOut(f);
        for (Block b : f.blocks) {
            BitSet live = (BitSet) out.get(b).clone();
            for (int k = b.insns.size() - 1; k >= 0; k--) {
                Insn i = b.insns.get(k);
                boolean selfMove = i.kind == Kind.MOV && i.a.equals(i.dst);
                if (selfMove || (i.dst != null && i.isPure() && !live.get(i.dst.id()))) {
                    b.insns.remove(k);
                    changed = true;
                    continue;
                }
                // "t = <op>; v = t" with t dead afterwards becomes "v = <op>"
                if (i.kind == Kind.MOV && i.a instanceof Reg t && k > 0 && t.equals(b.insns.get(k - 1).dst) && !live.get(t.id())) {
                    b.insns.get(k - 1).dst = i.dst;
                    b.insns.remove(k);
                    changed = true;
                    continue;
                }
                if (i.dst != null) live.clear(i.dst.id());
                for (Value v : i.uses()) if (v instanceof Reg r) live.set(r.id());
            }
        }
        return changed;
    }

    // ---- control-flow simplification ----

    private static boolean simplifyCfg(Function f) {
        boolean changed = false;
        // branches with identical targets
        for (Block b : f.blocks) {
            Insn t = b.terminator();
            if (t.kind == Kind.BR && t.t == t.f) {
                Insn j = new Insn(Kind.JUMP);
                j.t = t.t;
                j.pos = t.pos;
                b.insns.set(b.insns.size() - 1, j);
                changed = true;
            }
        }
        // thread jumps through blocks that only jump elsewhere
        Block entry = f.blocks.getFirst();
        for (Block b : f.blocks) {
            Insn t = b.terminator();
            if (t.kind == Kind.JUMP) { Block d = forward(t.t); if (d != t.t) { t.t = d; changed = true; } }
            if (t.kind == Kind.BR) {
                Block dt = forward(t.t), df = forward(t.f);
                if (dt != t.t || df != t.f) { t.t = dt; t.f = df; changed = true; }
            }
        }
        // drop unreachable blocks
        Set<Block> reach = new HashSet<>();
        Deque<Block> work = new ArrayDeque<>(List.of(entry));
        while (!work.isEmpty()) {
            Block b = work.pop();
            if (reach.add(b)) work.addAll(b.successors());
        }
        changed |= f.blocks.removeIf(b -> !reach.contains(b));
        // merge a block into its only predecessor when that predecessor jumps straight to it
        Map<Block, List<Block>> preds = predecessors(f);
        for (Iterator<Block> it = f.blocks.iterator(); it.hasNext(); ) {
            Block b = it.next();
            List<Block> ps = preds.get(b);
            if (b == entry || ps.size() != 1) continue;
            Block p = ps.getFirst();
            if (p == b || p.terminator().kind != Kind.JUMP || !f.blocks.contains(p)) continue;
            p.insns.removeLast();
            p.insns.addAll(b.insns);
            for (Block s : b.successors()) {
                List<Block> sp = preds.get(s);
                sp.replaceAll(x -> x == b ? p : x);
            }
            it.remove();
            changed = true;
        }
        return changed;
    }

    /** Follows chains of blocks containing only a jump (bounded, so cycles of empty blocks terminate). */
    private static Block forward(Block b) {
        for (int n = 0; n < 64 && b.insns.size() == 1 && b.terminator().kind == Kind.JUMP && b.terminator().t != b; n++) b = b.terminator().t;
        return b;
    }
}
