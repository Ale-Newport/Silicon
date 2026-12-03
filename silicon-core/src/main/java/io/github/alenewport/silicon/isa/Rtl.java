package io.github.alenewport.silicon.isa;

import io.github.alenewport.silicon.isa.IsaSpec.Field;
import io.github.alenewport.silicon.isa.IsaSpec.FieldKind;
import io.github.alenewport.silicon.isa.IsaSpec.Register;
import io.github.alenewport.silicon.isa.IsaSpec.RegisterFile;
import io.github.alenewport.silicon.isa.Lexer.Kind;
import io.github.alenewport.silicon.isa.Lexer.Tok;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Compiler for the register-transfer semantics language (see docs/isa-designer.md). Source is
 * parsed and type-checked once and turned into a tree of closures that {@link IsaCpu} runs.
 *
 * <p>Every expression has a bit width and a signedness. Values are kept masked to their width;
 * narrower operands are zero- or sign-extended (by their own signedness) to the wider width.
 * Constants are folded with full 64-bit precision and then take their minimal width.
 */
final class Rtl {
    /** Compiled expression. */
    interface Ev { long ev(IsaCpu c); }

    /** Compiled statement. */
    interface Ex { void ex(IsaCpu c); }

    private interface Store { void set(IsaCpu c, long v); }

    /** Typed expression; {@code k} is the masked value when {@code constant}. */
    private record E(Ev ev, int w, boolean signed, boolean constant, long k) {
        long numeric() { return signed ? sx(k, w) : k; }
    }

    private record LV(Store st, int w, String what) { }

    /** Compile error at a character offset of the source. */
    static final class Error extends Exception {
        private static final long serialVersionUID = 1L;
        final int off;

        Error(int off, String msg) {
            super(msg);
            this.off = off;
        }
    }

    private static final Ex NOP = c -> { };
    private static final int MAX_DEPTH = 200;

    private final IsaSpec spec;
    private final IsaSpec.Format format;
    private final Map<String, Integer> temps = new HashMap<>();
    private final List<int[]> tempTypes = new ArrayList<>();
    private List<Tok> toks;
    private int p, depth;

    Rtl(IsaSpec spec, IsaSpec.Format format) {
        this.spec = spec;
        this.format = format;
    }

    int tempCount() { return tempTypes.size(); }

    /** Compiles a statement list (one whole semantics, or one micro-op). Temporaries persist across calls. */
    Ex compile(String src) throws Error {
        try {
            toks = Lexer.lex(src, false);
        } catch (Lexer.Error e) {
            throw new Error(e.off, e.getMessage());
        }
        p = depth = 0;
        List<Ex> body = new ArrayList<>();
        while (peek().kind() != Kind.EOF) body.add(statement());
        return seq(body);
    }

    private static Ex seq(List<Ex> body) {
        if (body.isEmpty()) return NOP;
        if (body.size() == 1) return body.get(0);
        Ex[] a = body.toArray(new Ex[0]);
        return c -> { for (Ex x : a) x.ex(c); };
    }

    // ---- tokens

    private Tok peek() { return toks.get(p); }

    /** Counts one level of nesting; the compiled closures recurse as deep as the source nests. */
    private void enter(int off) throws Error {
        if (++depth > MAX_DEPTH) throw new Error(off, "nested too deeply (limit " + MAX_DEPTH + ")");
    }

    private Tok next() { return toks.get(p++); }

    private boolean accept(String op) {
        if (peek().is(op)) { p++; return true; }
        return false;
    }

    private Tok expect(String op) throws Error {
        Tok t = peek();
        if (!t.is(op)) throw new Error(t.off(), "expected '" + op + "' but found " + t);
        return next();
    }

    // ---- statements

    private Ex statement() throws Error {
        Tok t = peek();
        if (t.kind() == Kind.IDENT) {
            switch (t.text()) {
                case "if" -> { return ifStatement(); }
                case "halt" -> {
                    next();
                    expect(";");
                    return c -> c.haltRequested = true;
                }
                case "let" -> { return let(); }
                case "push" -> {
                    if (toks.get(p + 1).is("(")) return push();
                }
                case "pop" -> {
                    if (toks.get(p + 1).is("(")) return pop();
                }
                default -> { }
            }
        }
        int at = t.off();
        LV lv = lvalue();
        expect("=");
        E rhs = expr();
        expect(";");
        return assign(lv, rhs, at);
    }

    private Ex assign(LV lv, E rhs, int at) throws Error {
        if (rhs.w > lv.w)
            throw new Error(at, "cannot assign a " + rhs.w + "-bit value to " + lv.w + "-bit " + lv.what + " (truncate with [hi:lo])");
        Ev v = ext(rhs, lv.w);
        Store st = lv.st;
        return c -> st.set(c, v.ev(c));
    }

    private Ex ifStatement() throws Error {
        enter(next().off());
        expect("(");
        int at = peek().off();
        E cond = expr();
        expect(")");
        requireBit(cond, at, "if condition");
        Ex then = block();
        Ex other = NOP;
        if (accept("else")) other = peek().is("if") ? ifStatement() : block();
        Ev cv = cond.ev;
        Ex t = then, o = other;
        depth--;
        if (other == NOP) return c -> { if (cv.ev(c) != 0) t.ex(c); };
        return c -> { if (cv.ev(c) != 0) t.ex(c); else o.ex(c); };
    }

    private Ex block() throws Error {
        if (!accept("{")) return statement();
        List<Ex> body = new ArrayList<>();
        while (!accept("}")) {
            if (peek().kind() == Kind.EOF) throw new Error(peek().off(), "missing '}'");
            body.add(statement());
        }
        return seq(body);
    }

    private Ex let() throws Error {
        next();
        Tok name = next();
        if (name.kind() != Kind.IDENT) throw new Error(name.off(), "expected a temporary name after 'let'");
        if (temps.containsKey(name.text())) throw new Error(name.off(), "temporary '" + name.text() + "' is already defined");
        if (lookupGlobal(name.text()))
            throw new Error(name.off(), "temporary '" + name.text() + "' hides a register, flag or field of the same name");
        expect("=");
        E e = expr();
        expect(";");
        int slot = tempTypes.size();
        temps.put(name.text(), slot);
        tempTypes.add(new int[]{e.w, e.signed ? 1 : 0});
        Ev v = e.ev;
        return c -> c.tmp[slot] = v.ev(c);
    }

    private int spSlot(int at) throws Error {
        if (spec.spSlot < 0) throw new Error(at, "push/pop need a register with role \"sp\"");
        return spec.spSlot;
    }

    private int cellsFor(int w) { return (w + spec.cellBits - 1) / spec.cellBits; }

    private Ex push() throws Error {
        int at = next().off();
        int sp = spSlot(at);
        expect("(");
        E e = expr();
        expect(")");
        expect(";");
        int n = cellsFor(e.w);
        checkAccess(n, at);
        Ev v = e.ev;
        long am = IsaSpec.mask(spec.addressWidth);
        return c -> {
            long val = v.ev(c);
            long a = (c.regs[sp] - n) & am;
            c.regs[sp] = a;
            c.write(a, n, val);
        };
    }

    private Ex pop() throws Error {
        int at = next().off();
        int sp = spSlot(at);
        expect("(");
        LV lv = lvalue();
        expect(")");
        expect(";");
        int n = cellsFor(lv.w);
        checkAccess(n, at);
        Store st = lv.st;
        long am = IsaSpec.mask(spec.addressWidth), m = IsaSpec.mask(lv.w);
        return c -> {
            long a = c.regs[sp];
            long val = c.read(a, n) & m;
            c.regs[sp] = (a + n) & am;
            st.set(c, val);
        };
    }

    private void checkAccess(int cells, int at) throws Error {
        if (cells * spec.cellBits > 64) throw new Error(at, "memory access of " + cells + " cells exceeds 64 bits");
    }

    // ---- lvalues

    private LV lvalue() throws Error {
        Tok t = next();
        if (t.kind() != Kind.IDENT) throw new Error(t.off(), "expected a register, flag, memory or temporary to assign, found " + t);
        String n = t.text();
        Integer tmp = temps.get(n);
        if (tmp != null) {
            int slot = tmp, w = tempTypes.get(slot)[0];
            long m = IsaSpec.mask(w);
            return new LV((c, v) -> c.tmp[slot] = v & m, w, "temporary " + n);
        }
        if (format.field(n) != null) throw new Error(t.off(), "cannot assign to instruction field '" + n + "'");
        int s = spec.specialSlot(n);
        if (s >= 0) {
            Register r = spec.registers.get(s);
            long m = IsaSpec.mask(r.width());
            return new LV((c, v) -> c.regs[s] = v & m, r.width(), "register " + n);
        }
        int[] flag = flag(n);
        if (flag != null) {
            int fs = flag[0];
            long bit = 1L << flag[1];
            int b = flag[1];
            return new LV((c, v) -> c.regs[fs] = (c.regs[fs] & ~bit) | ((v & 1) << b), 1, "flag " + n);
        }
        RegisterFile rf = spec.registerFile;
        if (rf != null && n.equals(rf.name())) {
            expect("[");
            int at = peek().off();
            E idx = expr();
            expect("]");
            long m = IsaSpec.mask(rf.width());
            if (idx.constant) {
                int slot = spec.fileSlot(checkConstIndex(idx, rf, at));
                return new LV((c, v) -> c.regs[slot] = v & m, rf.width(), rf.name() + "[...]");
            }
            Ev iv = idx.ev;
            int count = rf.count(), base = spec.fileSlot(0);
            return new LV((c, v) -> {
                long i = iv.ev(c);
                if (Long.compareUnsigned(i, count) >= 0) throw c.fault("register index " + i + " out of range");
                c.regs[base + (int) i] = v & m;
            }, rf.width(), rf.name() + "[...]");
        }
        if (rf != null && spec.registerIndex(n) >= 0 && rf.names().contains(n)) {
            int slot = spec.fileSlot(rf.names().indexOf(n));
            long m = IsaSpec.mask(rf.width());
            return new LV((c, v) -> c.regs[slot] = v & m, rf.width(), "register " + n);
        }
        int cells = memoryCells(n);
        if (cells > 0) {
            Ev addr = address();
            int w = cells * spec.cellBits;
            return new LV((c, v) -> c.write(addr.ev(c), cells, v), w, n + "[...]");
        }
        throw new Error(t.off(), "unknown name '" + n + "'");
    }

    private int checkConstIndex(E idx, RegisterFile rf, int at) throws Error {
        if (Long.compareUnsigned(idx.k, rf.count()) >= 0)
            throw new Error(at, "register index " + idx.k + " out of range (" + rf.name() + " has " + rf.count() + ")");
        return (int) idx.k;
    }

    /** Memory name M, M2, M4 or M8: number of cells per access, or 0 if not a memory name. */
    private int memoryCells(String n) throws Error {
        int cells = switch (n) {
            case "M" -> 1;
            case "M2" -> 2;
            case "M4" -> 4;
            case "M8" -> 8;
            default -> 0;
        };
        if (cells > 0) checkAccess(cells, peek().off());
        return cells;
    }

    /** Parses {@code [addr]} after a memory name. */
    private Ev address() throws Error {
        expect("[");
        int at = peek().off();
        E a = expr();
        expect("]");
        if (a.w > spec.addressWidth)
            throw new Error(at, "address expression is " + a.w + " bits but addresses are " + spec.addressWidth + " bits");
        if (a.constant && Long.compareUnsigned(a.k, spec.memoryCells) >= 0)
            throw new Error(at, "address " + a.k + " is outside memory (" + spec.memoryCells + " cells)");
        return ext(a, spec.addressWidth);
    }

    private int[] flag(String n) {
        for (int i = 0; i < spec.registers.size(); i++) {
            Integer b = spec.registers.get(i).flags().get(n);
            if (b != null) return new int[]{i, b};
        }
        return null;
    }

    private boolean lookupGlobal(String n) {
        return format.field(n) != null || spec.specialSlot(n) >= 0 || flag(n) != null
                || (spec.registerFile != null && (n.equals(spec.registerFile.name()) || spec.registerFile.names().contains(n)))
                || n.matches("M[248]?");
    }

    // ---- expressions

    private E expr() throws Error { return ternary(); }

    private E ternary() throws Error {
        int at = peek().off();
        E c = lor();
        if (!accept("?")) return c;
        requireBit(c, at, "condition");
        enter(at);
        E t = expr();
        expect(":");
        E f = ternary();
        depth--;
        int w = Math.max(t.w, f.w);
        Ev cv = c.ev, tv = ext(t, w), fv = ext(f, w);
        return new E(x -> cv.ev(x) != 0 ? tv.ev(x) : fv.ev(x), w, t.signed && f.signed, false, 0);
    }

    private E lor() throws Error {
        int d = depth;
        E a = land();
        while (peek().is("||")) {
            int at = next().off();
            enter(at);
            E b = land();
            requireBit(a, at, "'||' operand");
            requireBit(b, at, "'||' operand");
            Ev x = a.ev, y = b.ev;
            a = bool(c -> x.ev(c) != 0 || y.ev(c) != 0);
        }
        depth = d;
        return a;
    }

    private E land() throws Error {
        int d = depth;
        E a = cmp();
        while (peek().is("&&")) {
            int at = next().off();
            enter(at);
            E b = cmp();
            requireBit(a, at, "'&&' operand");
            requireBit(b, at, "'&&' operand");
            Ev x = a.ev, y = b.ev;
            a = bool(c -> x.ev(c) != 0 && y.ev(c) != 0);
        }
        depth = d;
        return a;
    }

    private interface Pred { boolean test(IsaCpu c); }

    private static E bool(Pred p) { return new E(c -> p.test(c) ? 1 : 0, 1, false, false, 0); }

    private E cmp() throws Error {
        E a = bor();
        Tok t = peek();
        if (t.kind() == Kind.OP && List.of("==", "!=", "<", "<=", ">", ">=").contains(t.text())) {
            next();
            E b = bor();
            a = binary(t.text(), a, b, t.off());
            if (List.of("==", "!=", "<", "<=", ">", ">=").contains(peek().text()) && peek().kind() == Kind.OP)
                throw new Error(peek().off(), "comparisons cannot be chained; use parentheses");
        }
        return a;
    }

    private E bor() throws Error {
        int d = depth;
        E a = bxor();
        while (peek().is("|")) { int at = next().off(); enter(at); a = binary("|", a, bxor(), at); }
        depth = d;
        return a;
    }

    private E bxor() throws Error {
        int d = depth;
        E a = band();
        while (peek().is("^")) { int at = next().off(); enter(at); a = binary("^", a, band(), at); }
        depth = d;
        return a;
    }

    private E band() throws Error {
        int d = depth;
        E a = shift();
        while (peek().is("&")) { int at = next().off(); enter(at); a = binary("&", a, shift(), at); }
        depth = d;
        return a;
    }

    private E shift() throws Error {
        int d = depth;
        E a = add();
        while (peek().is("<<") || peek().is(">>")) {
            Tok t = next();
            enter(t.off());
            a = binary(t.text(), a, add(), t.off());
        }
        depth = d;
        return a;
    }

    private E add() throws Error {
        int d = depth;
        E a = mul();
        while (peek().is("+") || peek().is("-")) {
            Tok t = next();
            enter(t.off());
            a = binary(t.text(), a, mul(), t.off());
        }
        depth = d;
        return a;
    }

    private E mul() throws Error {
        int d = depth;
        E a = unary();
        while (peek().is("*") || peek().is("/") || peek().is("%")) {
            Tok t = next();
            enter(t.off());
            a = binary(t.text(), a, unary(), t.off());
        }
        depth = d;
        return a;
    }

    private E unary() throws Error {
        Tok t = peek();
        if (t.is("-") || t.is("~") || t.is("!")) {
            next();
            enter(t.off());
            E a = unary();
            depth--;
            if (a.constant) {
                long v = a.numeric();
                return switch (t.text()) {
                    case "-" -> literal(-v);
                    case "!" -> literal(v == 0 ? 1 : 0);
                    default -> constant(~a.k & IsaSpec.mask(a.w), a.w, a.signed);
                };
            }
            Ev x = a.ev;
            long m = IsaSpec.mask(a.w);
            return switch (t.text()) {
                case "-" -> new E(c -> -x.ev(c) & m, a.w, a.signed, false, 0);
                case "~" -> new E(c -> ~x.ev(c) & m, a.w, a.signed, false, 0);
                default -> new E(c -> x.ev(c) == 0 ? 1 : 0, 1, false, false, 0);
            };
        }
        int d = depth;
        enter(t.off()); // brackets, calls and indexing nest through primary
        E e = postfix(primary());
        depth = d;
        return e;
    }

    private E postfix(E e) throws Error {
        while (peek().is("[")) {
            int at = next().off();
            enter(at);
            E hi = expr();
            E lo = hi;
            if (accept(":")) lo = expr();
            expect("]");
            if (!hi.constant || !lo.constant) throw new Error(at, "bit slice bounds must be constants");
            long h = hi.numeric(), l = lo.numeric();
            if (l < 0 || h < l || h >= e.w)
                throw new Error(at, "bit slice [" + h + ":" + l + "] is outside the " + e.w + "-bit value");
            int w = (int) (h - l + 1), sh = (int) l;
            long m = IsaSpec.mask(w);
            if (e.constant) e = constant((e.k >>> sh) & m, w, false);
            else {
                Ev x = e.ev;
                e = new E(c -> (x.ev(c) >>> sh) & m, w, false, false, 0);
            }
        }
        return e;
    }

    private E primary() throws Error {
        Tok t = next();
        if (t.kind() == Kind.NUM) return literal(t.value());
        if (t.is("(")) {
            E e = expr();
            expect(")");
            return e;
        }
        if (t.kind() != Kind.IDENT) throw new Error(t.off(), "expected an expression but found " + t);
        String n = t.text();
        if (peek().is("(") && !temps.containsKey(n)) return call(t);
        Integer tmp = temps.get(n);
        if (tmp != null) {
            int slot = tmp;
            int[] ty = tempTypes.get(slot);
            return new E(c -> c.tmp[slot], ty[0], ty[1] == 1, false, 0);
        }
        int fi = format.indexOf(n);
        if (fi >= 0) {
            Field f = format.fields().get(fi);
            int w = f.kind() == FieldKind.PCREL ? spec.addressWidth : f.width();
            return new E(c -> c.fv[fi], w, f.kind() == FieldKind.SIMM, false, 0);
        }
        int s = spec.specialSlot(n);
        if (s >= 0) return new E(c -> c.regs[s], spec.registers.get(s).width(), false, false, 0);
        int[] flag = flag(n);
        if (flag != null) {
            int fs = flag[0], b = flag[1];
            return new E(c -> (c.regs[fs] >>> b) & 1, 1, false, false, 0);
        }
        RegisterFile rf = spec.registerFile;
        if (rf != null && n.equals(rf.name())) {
            if (!peek().is("[")) throw new Error(t.off(), rf.name() + " must be indexed, e.g. " + rf.name() + "[rd]");
            next();
            int at = peek().off();
            E idx = expr();
            expect("]");
            if (idx.constant) {
                int slot = spec.fileSlot(checkConstIndex(idx, rf, at));
                return new E(c -> c.regs[slot], rf.width(), false, false, 0);
            }
            Ev iv = idx.ev;
            int count = rf.count(), base = spec.fileSlot(0);
            return new E(c -> {
                long i = iv.ev(c);
                if (Long.compareUnsigned(i, count) >= 0) throw c.fault("register index " + i + " out of range");
                return c.regs[base + (int) i];
            }, rf.width(), false, false, 0);
        }
        if (rf != null && rf.names().contains(n)) {
            int slot = spec.fileSlot(rf.names().indexOf(n));
            return new E(c -> c.regs[slot], rf.width(), false, false, 0);
        }
        int cells = memoryCells(n);
        if (cells > 0) {
            if (!peek().is("[")) throw new Error(t.off(), n + " must be indexed, e.g. " + n + "[addr]");
            Ev addr = address();
            return new E(c -> c.read(addr.ev(c), cells), cells * spec.cellBits, false, false, 0);
        }
        throw new Error(t.off(), "unknown name '" + n + "'");
    }

    private List<E> args(int min, int max, Tok fn) throws Error {
        expect("(");
        List<E> out = new ArrayList<>();
        if (!accept(")")) {
            do out.add(expr()); while (accept(","));
            expect(")");
        }
        if (out.size() < min || out.size() > max)
            throw new Error(fn.off(), fn.text() + "() takes " + (min == max ? "" + min : min + " or " + max) + " arguments, got " + out.size());
        return out;
    }

    private int constWidth(E e, int at, int min) throws Error {
        if (!e.constant) throw new Error(at, "width must be a constant");
        long w = e.numeric();
        if (w < min || w > 64) throw new Error(at, "width " + w + " must be between " + min + " and 64");
        return (int) w;
    }

    private E call(Tok fn) throws Error {
        String n = fn.text();
        int at = fn.off();
        switch (n) {
            case "zext", "sext" -> {
                List<E> a = args(2, 2, fn);
                E x = a.get(0);
                int w = constWidth(a.get(1), at, x.w);
                if (n.equals("zext")) return new E(x.ev, w, false, x.constant, x.k);
                Ev v = ext(new E(x.ev, x.w, true, false, 0), w);
                return x.constant ? constant(sx(x.k, x.w) & IsaSpec.mask(w), w, true) : new E(v, w, true, false, 0);
            }
            case "carry", "borrow", "vadd", "vsub" -> {
                List<E> a = args(2, 3, fn);
                int w = Math.max(a.get(0).w, a.get(1).w);
                Ev x = ext(a.get(0), w), y = ext(a.get(1), w);
                Ev cin = c -> 0;
                if (a.size() == 3) {
                    requireBit(a.get(2), at, n + "() carry input");
                    cin = a.get(2).ev;
                }
                Ev ci = cin;
                long m = IsaSpec.mask(w);
                int top = w - 1;
                Ev r = switch (n) {
                    case "carry" -> c -> {
                        long p = x.ev(c), q = y.ev(c), s = (p + q + ci.ev(c)) & m;
                        return (((p & q) | ((p | q) & ~s)) >>> top) & 1;
                    };
                    case "borrow" -> c -> {
                        long p = x.ev(c), q = y.ev(c), s = (p - q - ci.ev(c)) & m;
                        return (((~p & q) | ((~p | q) & s)) >>> top) & 1;
                    };
                    case "vadd" -> c -> {
                        long p = x.ev(c), q = y.ev(c), s = (p + q + ci.ev(c)) & m;
                        return (((p ^ s) & (q ^ s)) >>> top) & 1;
                    };
                    default -> c -> {
                        long p = x.ev(c), q = y.ev(c), s = (p - q - ci.ev(c)) & m;
                        return (((p ^ q) & (p ^ s)) >>> top) & 1;
                    };
                };
                return new E(r, 1, false, false, 0);
            }
            case "slt", "sle", "sgt", "sge" -> {
                List<E> a = args(2, 2, fn);
                int w = Math.max(a.get(0).w, a.get(1).w);
                Ev x = ext(a.get(0), w), y = ext(a.get(1), w);
                return switch (n) {
                    case "slt" -> bool(c -> sx(x.ev(c), w) < sx(y.ev(c), w));
                    case "sle" -> bool(c -> sx(x.ev(c), w) <= sx(y.ev(c), w));
                    case "sgt" -> bool(c -> sx(x.ev(c), w) > sx(y.ev(c), w));
                    default -> bool(c -> sx(x.ev(c), w) >= sx(y.ev(c), w));
                };
            }
            case "sra" -> {
                List<E> a = args(2, 2, fn);
                E x = a.get(0);
                int w = x.w;
                long m = IsaSpec.mask(w);
                Ev v = x.ev, s = a.get(1).ev;
                return new E(c -> {
                    long val = sx(v.ev(c), w), sh = s.ev(c);
                    return (Long.compareUnsigned(sh, w) >= 0 ? (val < 0 ? -1L : 0) : val >> sh) & m;
                }, w, x.signed, false, 0);
            }
            case "cat" -> {
                List<E> a = args(2, 2, fn);
                E hi = a.get(0), lo = a.get(1);
                int w = hi.w + lo.w;
                if (w > 64) throw new Error(at, "cat() result would be " + w + " bits (max 64)");
                Ev h = hi.ev, l = lo.ev;
                int sh = lo.w;
                return new E(c -> (h.ev(c) << sh) | l.ev(c), w, false, false, 0);
            }
            default -> throw new Error(at, "unknown function '" + n + "'");
        }
    }

    private E binary(String op, E a, E b, int at) throws Error {
        if (a.constant && b.constant) return fold(op, a, b, at);
        boolean shiftOp = op.equals("<<") || op.equals(">>");
        int w = shiftOp ? a.w : Math.max(a.w, b.w);
        long m = IsaSpec.mask(w);
        Ev x = ext(a, w), y = shiftOp ? b.ev : ext(b, w);
        boolean sg = shiftOp ? a.signed : a.signed && b.signed;
        Ev r = switch (op) {
            case "+" -> c -> (x.ev(c) + y.ev(c)) & m;
            case "-" -> c -> (x.ev(c) - y.ev(c)) & m;
            case "*" -> c -> (x.ev(c) * y.ev(c)) & m;
            case "/" -> c -> {
                long d = y.ev(c);
                return d == 0 ? m : Long.divideUnsigned(x.ev(c), d);
            };
            case "%" -> c -> {
                long n = x.ev(c), d = y.ev(c);
                return d == 0 ? n : Long.remainderUnsigned(n, d);
            };
            case "&" -> c -> x.ev(c) & y.ev(c);
            case "|" -> c -> x.ev(c) | y.ev(c);
            case "^" -> c -> x.ev(c) ^ y.ev(c);
            case "<<" -> c -> {
                long s = y.ev(c);
                return Long.compareUnsigned(s, w) >= 0 ? 0 : (x.ev(c) << s) & m;
            };
            case ">>" -> c -> {
                long s = y.ev(c);
                return Long.compareUnsigned(s, w) >= 0 ? 0 : x.ev(c) >>> s;
            };
            default -> null;
        };
        if (r != null) return new E(r, w, sg, false, 0);
        return switch (op) {
            case "==" -> bool(c -> x.ev(c) == y.ev(c));
            case "!=" -> bool(c -> x.ev(c) != y.ev(c));
            case "<" -> bool(c -> Long.compareUnsigned(x.ev(c), y.ev(c)) < 0);
            case "<=" -> bool(c -> Long.compareUnsigned(x.ev(c), y.ev(c)) <= 0);
            case ">" -> bool(c -> Long.compareUnsigned(x.ev(c), y.ev(c)) > 0);
            default -> bool(c -> Long.compareUnsigned(x.ev(c), y.ev(c)) >= 0);
        };
    }

    private static E fold(String op, E a, E b, int at) throws Error {
        long x = a.numeric(), y = b.numeric();
        long r = switch (op) {
            case "+" -> x + y;
            case "-" -> x - y;
            case "*" -> x * y;
            case "/", "%" -> {
                if (y == 0) throw new Error(at, "constant division by zero");
                yield op.equals("/") ? x / y : x % y;
            }
            case "&" -> x & y;
            case "|" -> x | y;
            case "^" -> x ^ y;
            case "<<" -> y < 0 || y > 63 ? 0 : x << y;
            case ">>" -> y < 0 || y > 63 ? (x < 0 ? -1 : 0) : x >> y;
            case "==" -> x == y ? 1 : 0;
            case "!=" -> x != y ? 1 : 0;
            case "<" -> x < y ? 1 : 0;
            case "<=" -> x <= y ? 1 : 0;
            case ">" -> x > y ? 1 : 0;
            default -> x >= y ? 1 : 0;
        };
        return literal(r);
    }

    private static void requireBit(E e, int at, String what) throws Error {
        if (e.w != 1) throw new Error(at, what + " must be 1 bit wide but is " + e.w + " bits (compare with != 0)");
    }

    /** Literal of minimal width: unsigned when non-negative, signed when negative. */
    private static E literal(long v) {
        if (v >= 0) return constant(v, Math.max(1, 64 - Long.numberOfLeadingZeros(v)), false);
        int w = 65 - Long.numberOfLeadingZeros(~v);
        return constant(v & IsaSpec.mask(w), w, true);
    }

    private static E constant(long k, int w, boolean signed) {
        return new E(c -> k, w, signed, true, k);
    }

    /** Sign-extends the low {@code w} bits of {@code v} to 64 bits. */
    static long sx(long v, int w) {
        int s = 64 - w;
        return (v << s) >> s;
    }

    /** Extends {@code e} to {@code w} bits by its signedness. */
    private static Ev ext(E e, int w) {
        if (e.w >= w || !e.signed) return e.ev;
        long m = IsaSpec.mask(w);
        int ew = e.w;
        if (e.constant) {
            long k = sx(e.k, ew) & m;
            return c -> k;
        }
        Ev v = e.ev;
        return c -> sx(v.ev(c), ew) & m;
    }
}
