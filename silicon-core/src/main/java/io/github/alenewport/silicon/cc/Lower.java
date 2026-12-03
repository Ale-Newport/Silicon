package io.github.alenewport.silicon.cc;

import io.github.alenewport.silicon.cc.Ast.*;
import io.github.alenewport.silicon.cc.Sema.Func;
import io.github.alenewport.silicon.cc.Sema.Var;
import io.github.alenewport.silicon.cc.ir.Ir;
import io.github.alenewport.silicon.cc.ir.Ir.Block;
import io.github.alenewport.silicon.cc.ir.Ir.Imm;
import io.github.alenewport.silicon.cc.ir.Ir.Insn;
import io.github.alenewport.silicon.cc.ir.Ir.Kind;
import io.github.alenewport.silicon.cc.ir.Ir.Op;
import io.github.alenewport.silicon.cc.ir.Ir.Reg;
import io.github.alenewport.silicon.cc.ir.Ir.Value;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Translates a checked program to IR. Scalar locals whose address is never taken live in virtual
 * registers; everything else (globals, arrays, structs, address-taken or volatile locals) lives in
 * memory. Implicit conversions are applied here: only narrowing to char ({@code & 0xFF}) and bool
 * ({@code != 0}) needs code, as every other integer value already has its 32-bit representation.
 */
final class Lower {
    private static final Imm ZERO = new Imm(0);

    /** An lvalue address: {@code base + offset}. */
    private record Addr(Value base, int offset) { }

    private final Ir.Module mod = new Ir.Module();
    private final Map<String, String> strings = new HashMap<>();
    private Ir.Function f;
    private Block cur;
    private Pos pos;
    private Type retType;
    private final Map<Var, Reg> regs = new HashMap<>();
    private final Map<Var, Integer> slots = new HashMap<>();
    private final Deque<Block> breaks = new ArrayDeque<>(), continues = new ArrayDeque<>();
    private Map<VarDecl, Var> locals;

    static Ir.Module lower(Sema.Program p) {
        Lower l = new Lower();
        l.locals = p.locals();
        for (Var v : p.globals()) if (v.defined) l.global(v);
        for (Func fn : p.functions()) l.function(fn);
        l.mod.asm.addAll(p.asm());
        return l.mod;
    }

    // ---- globals ----

    private void global(Var v) {
        Type t = v.type;
        byte[] init = null;
        List<Ir.Reloc> relocs = new ArrayList<>();
        if (v.init != null) {
            init = new byte[t.size()];
            fill(init, relocs, t, v.init, 0);
        }
        Type elem = t;
        while (elem.isArray()) elem = elem.base;
        mod.globals.add(new Ir.Global(v.name, t.size(), t.align(), init, relocs, elem.isConst, false));
    }

    private void fill(byte[] img, List<Ir.Reloc> relocs, Type t, Init init, int off) {
        if (t.isArray()) {
            if (init instanceof ExprInit ei && ei.expr() instanceof StrLit s) {
                byte[] b = s.bytes.getBytes(StandardCharsets.ISO_8859_1);
                System.arraycopy(b, 0, img, off, Math.min(b.length, t.len));
                return;
            }
            List<Init> items = ((ListInit) init).items();
            for (int k = 0; k < items.size() && k < t.len; k++) fill(img, relocs, t.base, items.get(k), off + k * t.base.size());
        } else if (t.isStruct()) {
            List<Init> items = ((ListInit) init).items();
            List<Type.Struct.Field> fs = t.struct.fields;
            for (int k = 0; k < items.size() && k < fs.size(); k++) fill(img, relocs, fs.get(k).type(), items.get(k), off + fs.get(k).offset());
        } else {
            Expr e = ((ExprInit) init).expr();
            Integer c = Sema.constEval(e);
            if (c != null) {
                int v = Sema.narrow(c, t);
                for (int k = 0; k < t.size(); k++) img[off + k] = (byte) (v >>> (8 * k));
            } else {
                Sema.AddrConst a = Sema.addrConst(e);
                relocs.add(new Ir.Reloc(off, a.str() != null ? string(a.str()) : a.sym().name(), a.offset()));
            }
        }
    }

    /** Returns the label of a (deduplicated) read-only string literal. */
    private String string(StrLit s) {
        return strings.computeIfAbsent(s.bytes, b -> {
            String name = ".Lstr" + strings.size();
            byte[] raw = (b + "\0").getBytes(StandardCharsets.ISO_8859_1);
            mod.globals.add(new Ir.Global(name, raw.length, 1, raw, List.of(), true, true));
            return name;
        });
    }

    // ---- functions ----

    private void function(Func fn) {
        FuncDecl d = fn.def;
        retType = fn.type.base;
        f = new Ir.Function(fn.name, fn.type.variadic, !retType.isVoid(), d.pos());
        mod.functions.add(f);
        regs.clear();
        slots.clear();
        cur = f.newBlock();
        pos = d.pos();
        for (Var v : fn.params) {
            Reg r = f.newReg();
            f.params.add(r);
            if (v.inMemory()) store(new Addr(frame(alloc(v)), 0), r, v.type);
            else regs.put(v, r);
        }
        block(d.body());
        pos = d.body().pos();
        // close the final block and any unreachable blocks left behind after break/continue/return
        for (Block b : f.blocks) {
            cur = b;
            if (!terminated()) emitRet(f.returnsValue ? ZERO : null);
        }
    }

    private int alloc(Var v) {
        int s = f.newSlot(v.type.size(), v.type.align());
        slots.put(v, s);
        return s;
    }

    // ---- emission helpers ----

    private Insn emit(Kind k) {
        Insn i = new Insn(k);
        i.pos = pos;
        cur.insns.add(i);
        return i;
    }

    private boolean terminated() { return !cur.insns.isEmpty() && cur.terminator().isTerminator(); }

    private Reg bin(Op op, Value a, Value b) {
        if (a instanceof Imm x && b instanceof Imm y) {
            Reg r = f.newReg();
            mov(r, new Imm(op.eval(x.value(), y.value())));
            return r;
        }
        Insn i = emit(Kind.BIN);
        i.op = op;
        i.dst = f.newReg();
        i.a = a;
        i.b = b;
        return i.dst;
    }

    private void mov(Reg dst, Value src) {
        Insn i = emit(Kind.MOV);
        i.dst = dst;
        i.a = src;
    }

    private Reg copy(Value v) {
        Reg r = f.newReg();
        mov(r, v);
        return r;
    }

    private Reg frame(int slot) {
        Insn i = emit(Kind.FRAME);
        i.dst = f.newReg();
        i.slot = slot;
        return i.dst;
    }

    private Reg sym(String name) {
        Insn i = emit(Kind.SYM);
        i.dst = f.newReg();
        i.sym = name;
        return i.dst;
    }

    private void jump(Block t) {
        if (terminated()) return;
        emit(Kind.JUMP).t = t;
    }

    private void branch(Value c, Block t, Block fb) {
        Insn i = emit(Kind.BR);
        i.a = c;
        i.t = t;
        i.f = fb;
    }

    private void emitRet(Value v) { emit(Kind.RET).a = v; }

    /** Starts emitting into {@code b}, which follows the current block. */
    private void at(Block b) { cur = b; }

    /** Starts a fresh block for code following an unconditional transfer (it is unreachable unless jumped to). */
    private void deadBlock() { cur = f.newBlock(); }

    private Value load(Addr a, Type t) {
        Insn i = emit(Kind.LOAD);
        i.dst = f.newReg();
        i.a = a.base;
        i.offset = a.offset;
        i.size = t.size();
        i.isVolatile = t.isVolatile;
        return i.dst;
    }

    private void store(Addr a, Value v, Type t) {
        Insn i = emit(Kind.STORE);
        i.a = a.base;
        i.offset = a.offset;
        i.b = v;
        i.size = t.size();
        i.isVolatile = t.isVolatile;
    }

    private Value materialize(Addr a) { return a.offset == 0 ? a.base : bin(Op.ADD, a.base, new Imm(a.offset)); }

    /** Applies the implicit conversion from {@code from} to {@code to}. */
    private Value coerce(Value v, Type from, Type to) {
        Type.Kind k = to.kind;
        if (k != Type.Kind.CHAR && k != Type.Kind.BOOL) return v;
        if (from.kind == k || (k == Type.Kind.CHAR && from.kind == Type.Kind.BOOL)) return v;
        if (v instanceof Imm i) return new Imm(Sema.narrow(i.value(), to));
        return k == Type.Kind.CHAR ? bin(Op.AND, v, new Imm(0xFF)) : bin(Op.NE, v, ZERO);
    }

    private Value scale(Value v, int n) {
        if (n == 1) return v;
        if (v instanceof Imm i) return new Imm(i.value() * n);
        if (Integer.bitCount(n) == 1) return bin(Op.SHL, v, new Imm(Integer.numberOfTrailingZeros(n)));
        return bin(Op.MUL, v, new Imm(n));
    }

    // ---- statements ----

    private void block(Ast.Block b) { for (Stmt s : b.stmts()) stmt(s); }

    private void stmt(Stmt s) {
        pos = s.pos();
        switch (s) {
            case VarDecl d -> local(locals.get(d));
            case Ast.Block b -> block(b);
            case ExprStmt e -> rvalue(e.expr());
            case If i -> {
                Block t = f.newBlock(), join = f.newBlock(), e = i.otherwise() != null ? f.newBlock() : join;
                cond(i.cond(), t, e);
                at(t);
                stmt(i.then());
                jump(join);
                if (i.otherwise() != null) {
                    at(e);
                    stmt(i.otherwise());
                    jump(join);
                }
                at(join);
            }
            case While w -> {
                Block head = f.newBlock(), body = f.newBlock(), exit = f.newBlock();
                jump(head);
                at(head);
                pos = w.cond().pos;
                cond(w.cond(), body, exit);
                at(body);
                loopBody(w.body(), exit, head);
                jump(head);
                at(exit);
            }
            case DoWhile w -> {
                Block body = f.newBlock(), test = f.newBlock(), exit = f.newBlock();
                jump(body);
                at(body);
                loopBody(w.body(), exit, test);
                jump(test);
                at(test);
                pos = w.cond().pos;
                cond(w.cond(), body, exit);
                at(exit);
            }
            case For fo -> {
                if (fo.init() instanceof Ast.Block b) block(b);
                else if (fo.init() != null) stmt(fo.init());
                Block head = f.newBlock(), body = f.newBlock(), step = f.newBlock(), exit = f.newBlock();
                jump(head);
                at(head);
                if (fo.cond() != null) {
                    pos = fo.cond().pos;
                    cond(fo.cond(), body, exit);
                } else jump(body);
                at(body);
                loopBody(fo.body(), exit, step);
                jump(step);
                at(step);
                if (fo.step() != null) {
                    pos = fo.step().pos;
                    rvalue(fo.step());
                }
                jump(head);
                at(exit);
            }
            case Break _ -> {
                jump(breaks.peek());
                deadBlock();
            }
            case Continue _ -> {
                jump(continues.peek());
                deadBlock();
            }
            case Return r -> {
                Value v = null;
                if (r.value() != null) {
                    v = rvalue(r.value());
                    if (f.returnsValue) v = coerce(v, Sema.decay(r.value().type), retType);
                    else v = null;
                }
                emitRet(v);
                deadBlock();
            }
            case Switch sw -> switchStmt(sw);
            case Case _ -> throw new AssertionError("case outside switch");
            case Asm a -> emit(Kind.ASM).text = a.text();
            case Empty _ -> { }
        }
    }

    private void loopBody(Stmt body, Block brk, Block cont) {
        breaks.push(brk);
        continues.push(cont);
        stmt(body);
        breaks.pop();
        continues.pop();
    }

    private void switchStmt(Switch sw) {
        Value v = rvalue(sw.value());
        Block exit = f.newBlock();
        Map<Case, Block> targets = new HashMap<>();
        Block dflt = exit;
        for (Stmt s : sw.body().stmts()) {
            if (s instanceof Case c) {
                Block b = f.newBlock();
                targets.put(c, b);
                if (c.value == null) dflt = b;
            }
        }
        for (Stmt s : sw.body().stmts()) {
            if (s instanceof Case c && c.value != null) {
                Block next = f.newBlock();
                branch(bin(Op.EQ, v, new Imm(c.constant)), targets.get(c), next);
                at(next);
            }
        }
        jump(dflt);
        deadBlock();
        breaks.push(exit);
        for (Stmt s : sw.body().stmts()) {
            if (s instanceof Case c) {
                jump(targets.get(c));
                at(targets.get(c));
            } else stmt(s);
        }
        breaks.pop();
        jump(exit);
        at(exit);
    }

    private void local(Var v) {
        if (!v.inMemory()) {
            Reg r = f.newReg();
            regs.put(v, r);
            if (v.init instanceof ExprInit ei) mov(r, coerce(rvalue(ei.expr()), Sema.decay(ei.expr().type), v.type));
            return;
        }
        Reg base = frame(alloc(v));
        if (v.init != null) {
            if (v.init instanceof ListInit || (v.init instanceof ExprInit ei && ei.expr() instanceof StrLit && v.type.isArray()))
                memLoop(base, null, v.type.size(), v.type.align());
            initLocal(new Addr(base, 0), v.type, v.init);
        }
    }

    private void initLocal(Addr a, Type t, Init init) {
        if (t.isArray()) {
            if (init instanceof ExprInit ei && ei.expr() instanceof StrLit s) {
                for (int k = 0; k < s.bytes.length() && k < t.len; k++) store(new Addr(a.base, a.offset + k), new Imm(s.bytes.charAt(k)), Type.CHAR);
                return;
            }
            List<Init> items = ((ListInit) init).items();
            for (int k = 0; k < items.size() && k < t.len; k++) initLocal(new Addr(a.base, a.offset + k * t.base.size()), t.base, items.get(k));
        } else if (t.isStruct() && init instanceof ListInit li) {
            List<Type.Struct.Field> fs = t.struct.fields;
            for (int k = 0; k < li.items().size() && k < fs.size(); k++)
                initLocal(new Addr(a.base, a.offset + fs.get(k).offset()), fs.get(k).type(), li.items().get(k));
        } else {
            Expr e = ((ExprInit) init).expr();
            if (t.isStruct()) {
                memLoop(materialize(a), materialize(lvalue(e)), t.size(), t.align());
                return;
            }
            store(a, coerce(rvalue(e), Sema.decay(e.type), t), t);
        }
    }

    /** Copies {@code size} bytes from {@code src} to {@code dst}, or zeroes them when {@code src} is null. */
    private void memLoop(Value dst, Value src, int size, int align) {
        int unit = align >= 4 && size % 4 == 0 ? 4 : 1;
        Type ut = unit == 4 ? Type.UINT : Type.CHAR;
        if (size / unit <= 16) {
            for (int k = 0; k < size; k += unit) store(new Addr(dst, k), src == null ? ZERO : load(new Addr(src, k), ut), ut);
            return;
        }
        Reg i = copy(ZERO);
        Block head = f.newBlock(), body = f.newBlock(), exit = f.newBlock();
        jump(head);
        at(head);
        branch(bin(Op.LTU, i, new Imm(size)), body, exit);
        at(body);
        Value v = src == null ? ZERO : load(new Addr(bin(Op.ADD, src, i), 0), ut);
        store(new Addr(bin(Op.ADD, dst, i), 0), v, ut);
        mov(i, bin(Op.ADD, i, new Imm(unit)));
        jump(head);
        at(exit);
    }

    // ---- conditions ----

    /** Branches to {@code t} if {@code e} is non-zero, else to {@code fb}, with short-circuit evaluation. */
    private void cond(Expr e, Block t, Block fb) {
        Integer c = Sema.constEval(e);
        if (c != null) {
            jump(c != 0 ? t : fb);
            deadBlock();
            return;
        }
        if (e instanceof Binary b && (b.op.equals("&&") || b.op.equals("||"))) {
            Block mid = f.newBlock();
            if (b.op.equals("&&")) cond(b.l, mid, fb);
            else cond(b.l, t, mid);
            at(mid);
            cond(b.r, t, fb);
            return;
        }
        if (e instanceof Unary u && u.op.equals("!")) {
            cond(u.e, fb, t);
            return;
        }
        branch(rvalue(e), t, fb);
    }

    // ---- expressions ----

    private Addr lvalue(Expr e) {
        return switch (e) {
            case Ident id when id.sym instanceof Var v -> {
                if (v.global) yield new Addr(sym(v.name), 0);
                Integer s = slots.get(v);
                if (s == null) throw new AssertionError("variable " + v.name + " is not in memory");
                yield new Addr(frame(s), 0);
            }
            case Ident id -> new Addr(sym(id.name), 0);
            case StrLit s -> new Addr(sym(string(s)), 0);
            case Unary u when u.op.equals("*") -> new Addr(rvalue(u.e), 0);
            case Index ix -> {
                Value base = rvalue(ix.a);
                Value idx = rvalue(ix.i);
                int size = ix.type.size();
                if (idx instanceof Imm i) yield new Addr(base, i.value() * size);
                yield new Addr(bin(Op.ADD, base, scale(idx, size)), 0);
            }
            case Member m -> {
                Addr a = m.arrow ? new Addr(rvalue(m.e), 0) : lvalue(m.e);
                yield new Addr(a.base, a.offset + m.field.offset());
            }
            case Assign a -> {
                rvalue(a);
                yield lvalue(a.l);
            }
            default -> throw new AssertionError("not an lvalue: " + e.getClass().getSimpleName());
        };
    }

    /** Whether {@code e} names a variable kept in a virtual register. */
    private Reg regOf(Expr e) {
        return e instanceof Ident id && id.sym instanceof Var v ? regs.get(v) : null;
    }

    /** Evaluates {@code e} to a 32-bit word (arrays and functions yield their address; void yields 0). */
    private Value rvalue(Expr e) {
        if (e.type.isArray() || e.type.isFunc()) return materialize(lvalue(e));
        return switch (e) {
            case IntLit l -> new Imm((int) l.value);
            case StrLit s -> sym(string(s));
            case Ident id -> {
                if (id.sym instanceof Var v) {
                    if (v.constValue != null) yield new Imm(v.constValue);
                    Reg r = regs.get(v);
                    if (r != null) yield copy(r);  // snapshot: later side effects must not change this value
                }
                yield load(lvalue(id), id.type);
            }
            case VaStart _ -> {
                Insn i = emit(Kind.VASTART);
                i.dst = f.newReg();
                yield i.dst;
            }
            case SizeofType s -> new Imm(s.resolved.size());
            case SizeofExpr s -> new Imm(s.e.type.size());
            case Cast c -> {
                Value v = rvalue(c.e);
                yield c.type.isVoid() ? ZERO : coerce(v, Sema.decay(c.e.type), c.type);
            }
            case Unary u -> switch (u.op) {
                case "-" -> bin(Op.SUB, ZERO, rvalue(u.e));
                case "~" -> bin(Op.XOR, rvalue(u.e), new Imm(-1));
                case "+" -> rvalue(u.e);
                case "!" -> bin(Op.EQ, rvalue(u.e), ZERO);
                case "&" -> materialize(lvalue(u.e));
                case "*" -> load(lvalue(u), u.type);
                default -> incDec(u.e, u.op, true);
            };
            case Postfix p -> incDec(p.e, p.op, false);
            case Binary b -> binary(b);
            case Assign a -> assign(a);
            case Cond c -> {
                Block ta = f.newBlock(), tb = f.newBlock(), join = f.newBlock();
                Reg res = f.newReg();
                cond(c.c, ta, tb);
                at(ta);
                Value va = rvalue(c.a);
                if (!c.type.isVoid()) mov(res, coerce(va, Sema.decay(c.a.type), c.type));
                jump(join);
                at(tb);
                Value vb = rvalue(c.b);
                if (!c.type.isVoid()) mov(res, coerce(vb, Sema.decay(c.b.type), c.type));
                jump(join);
                at(join);
                yield c.type.isVoid() ? ZERO : res;
            }
            case Call c -> call(c);
            case Index ix -> load(lvalue(ix), ix.type);
            case Member m -> load(lvalue(m), m.type);
        };
    }

    private Value binary(Binary b) {
        switch (b.op) {
            case "," -> {
                rvalue(b.l);
                return rvalue(b.r);
            }
            case "&&", "||" -> {
                Block t = f.newBlock(), fb = f.newBlock(), join = f.newBlock();
                Reg res = f.newReg();
                cond(b, t, fb);
                at(t);
                mov(res, new Imm(1));
                jump(join);
                at(fb);
                mov(res, ZERO);
                jump(join);
                at(join);
                return res;
            }
            default -> {
                Value l = rvalue(b.l);
                Value r = rvalue(b.r);
                return arith(b.op, b.opType, l, Sema.decay(b.l.type), r, Sema.decay(b.r.type));
            }
        }
    }

    private Value arith(String op, Type opType, Value l, Type lt, Value r, Type rt) {
        if (opType.isPointer() && (op.equals("+") || op.equals("-"))) {
            if (lt.isPointer() && rt.isPointer()) {
                Value diff = bin(Op.SUB, l, r);
                int size = Sema.elemSize(lt.base);
                return size == 1 ? diff : bin(Op.DIV, diff, new Imm(size));
            }
            if (rt.isPointer()) return bin(Op.ADD, r, scale(l, Sema.elemSize(rt.base)));
            return bin(op.equals("+") ? Op.ADD : Op.SUB, l, scale(r, Sema.elemSize(lt.base)));
        }
        return bin(Sema.binOp(op, opType), l, r);
    }

    private Value assign(Assign a) {
        Type lt = a.l.type;
        Type rt = Sema.decay(a.r.type);
        if (lt.isStruct()) {
            Addr dst = lvalue(a.l);
            Addr src = lvalue(a.r);
            memLoop(materialize(dst), materialize(src), lt.size(), lt.align());
            return ZERO;
        }
        Reg reg = regOf(a.l);
        Addr addr = reg == null ? lvalue(a.l) : null;
        Value nv;
        if (a.op.equals("=")) {
            nv = coerce(rvalue(a.r), rt, lt);
        } else {
            Value old = reg != null ? reg : load(addr, lt);
            Value r = rvalue(a.r);
            nv = coerce(arith(a.op.substring(0, a.op.length() - 1), a.opType, old, Sema.decay(lt), r, rt), a.opType, lt);
        }
        if (reg != null) {
            mov(reg, nv);
            return copy(reg);
        }
        store(addr, nv, lt);
        return nv;
    }

    private Value incDec(Expr target, String op, boolean prefix) {
        Type t = Sema.decay(target.type);
        int step = t.isPointer() ? Sema.elemSize(t.base) : 1;
        Op o = op.equals("++") ? Op.ADD : Op.SUB;
        Reg reg = regOf(target);
        if (reg != null) {
            Reg old = copy(reg);
            Value nv = coerce(bin(o, old, new Imm(step)), t.isPointer() ? t : Type.INT, t);
            mov(reg, nv);
            return prefix ? copy(reg) : old;
        }
        Addr a = lvalue(target);
        Value old = load(a, target.type);
        Value nv = coerce(bin(o, old, new Imm(step)), t.isPointer() ? t : Type.INT, t);
        store(a, nv, target.type);
        return prefix ? nv : old;
    }

    private Value call(Call c) {
        Insn i;
        Type ft;
        if (c.fn instanceof Ident id && id.sym instanceof Func fn) {
            ft = fn.type;
            i = new Insn(Kind.CALL);
            i.sym = fn.name;
        } else {
            Value target = rvalue(c.fn);
            ft = Sema.decay(c.fn.type).base;
            i = new Insn(Kind.CALL);
            i.a = target;
        }
        List<Value> args = new ArrayList<>();
        for (int k = 0; k < c.args.size(); k++) {
            Expr arg = c.args.get(k);
            Value v = rvalue(arg);
            if (k < ft.params.size()) v = coerce(v, Sema.decay(arg.type), ft.params.get(k));
            args.add(v);
        }
        i.args = args;
        i.pos = pos;
        if (!ft.base.isVoid()) i.dst = f.newReg();
        cur.insns.add(i);
        return i.dst != null ? i.dst : ZERO;
    }
}
