package io.github.alenewport.silicon.isa;

import io.github.alenewport.silicon.isa.IsaSpec.Field;
import io.github.alenewport.silicon.isa.IsaSpec.FieldKind;
import io.github.alenewport.silicon.isa.IsaSpec.Instruction;
import io.github.alenewport.silicon.isa.Lexer.Kind;
import io.github.alenewport.silicon.isa.Lexer.Tok;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Two-pass assembler driven entirely by an {@link IsaSpec}: instruction syntaxes come from each
 * instruction's template, encodings from its format. See docs/isa-designer.md for the language.
 */
public final class Assembler {
    /** Outcome: the program (null on errors) and diagnostics with line/column. */
    public record Result(Program program, List<Diagnostic> diagnostics) {
        public boolean ok() { return program != null; }
    }

    private static final int MAX_ERRORS = 100, MAX_DEPTH = 200, MAX_EVAL_DEPTH = 5 * MAX_DEPTH;
    /** Bounds the work of one evaluation: .equ bodies are re-evaluated at each use, so a chain can double per line. */
    private static final int MAX_EVAL_STEPS = 1 << 20;

    /** Assembler expression tree. */
    private sealed interface X permits Num, Sym, Here, Un, Bin { }

    private record Num(long v) implements X { }

    private record Sym(String name, int col) implements X { }

    private record Here() implements X { }

    private record Un(String op, X a) implements X { }

    private record Bin(String op, X a, X b, int col) implements X { }

    /** Undefined symbol or bad arithmetic during evaluation. */
    private static final class EvalError extends Exception {
        private static final long serialVersionUID = 1L;
        final int col;

        EvalError(int col, String msg) {
            super(msg, null, false, false); // rethrown once per .equ level, so no stack traces
            this.col = col;
        }
    }

    /** An expression nested deeper than {@link #MAX_DEPTH}; reported for the whole line. */
    private static final class TooDeep extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int col;

        TooDeep(int col) {
            this.col = col;
        }
    }

    private record Operand(Field field, X expr, long reg, int col) { }

    private record Data(X expr, String text, int col) { }

    private record Stmt(int line, long addr, Instruction ins, List<Operand> ops, List<Data> data, int itemCells, int itemBits) { }

    private record Equ(X expr, int line, int col) { }

    private final IsaSpec spec;
    private final List<Diagnostic> diags = new ArrayList<>();
    private final Map<String, Long> labels = new LinkedHashMap<>();
    private final Map<String, Equ> equs = new LinkedHashMap<>();
    private final Map<String, Integer> definedAt = new HashMap<>();
    private final Set<String> evaluating = new HashSet<>();
    private final List<Stmt> stmts = new ArrayList<>();
    private int errors, evalDepth, evalSteps;
    private long here, placed;

    private Assembler(IsaSpec spec) { this.spec = spec; }

    public static Result assemble(IsaSpec spec, String source) {
        Assembler a = new Assembler(spec);
        Program p = a.run(source);
        return new Result(a.errors > 0 ? null : p, List.copyOf(a.diags));
    }

    /** Assembles or throws {@link IsaException}. */
    public static Program assembleOrThrow(IsaSpec spec, String source) {
        Result r = assemble(spec, source);
        if (!r.ok()) throw new IsaException(r.diagnostics());
        return r.program();
    }

    private void error(int line, int col, String msg) {
        if (errors++ < MAX_ERRORS) diags.add(Diagnostic.error(line, col, msg));
    }

    private Program run(String source) {
        String[] lines = source.split("\r?\n", -1);
        long loc = 0;
        for (int i = 0; i < lines.length && errors < MAX_ERRORS; i++) {
            try {
                loc = pass1(i + 1, lines[i], loc);
            } catch (TooDeep e) {
                error(i + 1, e.col, "expression nested too deeply (limit " + MAX_DEPTH + ")");
            }
        }
        long[] image = new long[(int) spec.memoryCells];
        boolean[] defined = new boolean[image.length];
        List<Program.Entry> map = new ArrayList<>();
        for (Stmt s : stmts) {
            if (errors >= MAX_ERRORS) break;
            long[] cells = pass2(s);
            if (cells == null) continue;
            for (int k = 0; k < cells.length; k++) {
                int a = (int) (s.addr + k);
                if (defined[a]) { error(s.line, 1, "address 0x" + Long.toHexString(a) + " is already used by line " + lineOf(map, a)); break; }
                defined[a] = true;
                image[a] = cells[k];
            }
            if (cells.length > 0) map.add(new Program.Entry(s.addr, cells.length, s.line, s.ins != null));
        }
        Map<String, Long> symbols = new LinkedHashMap<>(labels);
        for (String n : equs.keySet()) {
            try {
                symbols.put(n, symbol(n, 1));
            } catch (EvalError e) {
                Equ q = equs.get(n);
                error(q.line, e.col, e.getMessage());
            }
        }
        return new Program(spec, image, defined, symbols, map);
    }

    private static int lineOf(List<Program.Entry> map, long a) {
        for (Program.Entry e : map) if (a >= e.address() && a < e.address() + e.cells()) return e.line();
        return -1;
    }

    // ---- pass 1: parse, choose instruction forms, assign addresses

    private long pass1(int line, String text, long loc) {
        List<Tok> toks;
        try {
            toks = Lexer.lex(text, true);
        } catch (Lexer.Error e) {
            error(line, e.off + 1, e.getMessage());
            return loc;
        }
        int p = 0;
        if (toks.size() > 2 && toks.get(0).kind() == Kind.IDENT && toks.get(1).is(":")) {
            Tok l = toks.get(0);
            if (defineSymbol(l, line)) labels.put(l.text(), loc);
            p = 2;
        }
        Tok head = toks.get(p);
        if (head.kind() == Kind.EOF) return loc;
        if (head.kind() != Kind.IDENT) {
            error(line, head.off() + 1, "expected a label, instruction or directive but found " + head);
            return loc;
        }
        if (toks.get(p + 1).is("=") ) {
            equ(line, head, toks, p + 2);
            return loc;
        }
        List<Tok> rest = toks.subList(p + 1, toks.size() - 1);
        here = loc;
        String name = head.text().toLowerCase(Locale.ROOT);
        switch (name) {
            case ".org" -> {
                X x = expectExpr(line, rest, head);
                if (x == null) return loc;
                try {
                    long v = eval(x);
                    if (v < 0 || v >= spec.memoryCells) error(line, head.off() + 1, ".org 0x" + Long.toHexString(v) + " is outside memory");
                    else return v;
                } catch (EvalError e) {
                    error(line, e.col, e.getMessage() + " (.org needs symbols defined earlier)");
                }
                return loc;
            }
            case ".equ" -> {
                if (rest.isEmpty() || rest.get(0).kind() != Kind.IDENT) { error(line, head.off() + 1, ".equ needs a name and a value"); return loc; }
                int vp = rest.size() > 1 && rest.get(1).is(",") ? 2 : 1;
                List<Tok> all = new ArrayList<>(rest);
                all.add(toks.get(toks.size() - 1));
                equ(line, rest.get(0), all, vp);
                return loc;
            }
            case ".byte", ".word" -> {
                boolean word = name.equals(".word");
                int bits = word ? spec.wordSize : spec.cellBits;
                int cells = word ? Math.max(1, (spec.wordSize + spec.cellBits - 1) / spec.cellBits) : 1;
                List<Data> items = dataItems(line, rest, head, !word);
                if (items == null) return loc;
                int count = 0;
                for (Data d : items) count += d.text != null ? d.text.length() : 1;
                return place(new Stmt(line, loc, null, List.of(), items, cells, bits), (long) count * cells, head);
            }
            case ".space" -> {
                X x = expectExpr(line, rest, head);
                if (x == null) return loc;
                try {
                    long n = eval(x);
                    if (n < 0 || n > spec.memoryCells) { error(line, head.off() + 1, ".space size " + n + " is out of range"); return loc; }
                    List<Data> zeros = new ArrayList<>();
                    for (long i = 0; i < n; i++) zeros.add(new Data(new Num(0), null, head.off() + 1));
                    return place(new Stmt(line, loc, null, List.of(), zeros, 1, spec.cellBits), n, head);
                } catch (EvalError e) {
                    error(line, e.col, e.getMessage() + " (.space needs symbols defined earlier)");
                    return loc;
                }
            }
            default -> { }
        }
        if (name.startsWith(".")) {
            error(line, head.off() + 1, "unknown directive '" + head.text() + "' (have .org .equ .byte .word .space)");
            return loc;
        }
        return instruction(line, head, rest, loc);
    }

    private long place(Stmt s, long cells, Tok at) {
        if (s.addr + cells > spec.memoryCells) {
            error(s.line, at.off() + 1, "code or data runs past the end of memory (" + spec.memoryCells + " cells)");
            return s.addr;
        }
        // More cells than memory must overlap somewhere; stop before .org loops pile up unbounded data.
        if ((placed += cells) > spec.memoryCells) {
            error(s.line, at.off() + 1, "code and data take more than the " + spec.memoryCells + " cells of memory, so some overlap");
            return s.addr;
        }
        stmts.add(s);
        return s.addr + cells;
    }

    private boolean defineSymbol(Tok t, int line) {
        String n = t.text();
        if (n.startsWith(".") || !n.matches("[A-Za-z_.][A-Za-z0-9_.]*")) { error(line, t.off() + 1, "bad symbol name '" + n + "'"); return false; }
        if (spec.registerIndex(n) >= 0) { error(line, t.off() + 1, "'" + n + "' is a register name and cannot be a symbol"); return false; }
        Integer prev = definedAt.putIfAbsent(n, line);
        if (prev != null) { error(line, t.off() + 1, "symbol '" + n + "' is already defined on line " + prev); return false; }
        return true;
    }

    private void equ(int line, Tok name, List<Tok> toks, int from) {
        List<Tok> body = toks.subList(from, toks.size() - 1);
        X x = expectExpr(line, body, name);
        if (x != null && defineSymbol(name, line)) equs.put(name.text(), new Equ(x, line, name.off() + 1));
    }

    private X expectExpr(int line, List<Tok> toks, Tok after) {
        if (toks.isEmpty()) { error(line, after.end() + 1, "expected an expression after " + after); return null; }
        int[] fail = {toks.get(0).off()};
        X x = parseExpr(toks, 0, toks.size(), fail);
        if (x == null) error(line, fail[0] + 1, "bad expression");
        return x;
    }

    private List<Data> dataItems(int line, List<Tok> toks, Tok head, boolean allowStrings) {
        List<Data> out = new ArrayList<>();
        if (toks.isEmpty()) { error(line, head.end() + 1, head.text() + " needs at least one value"); return null; }
        int start = 0;
        for (int i = 0; i <= toks.size(); i++) {
            if (i < toks.size() && !toks.get(i).is(",")) continue;
            if (i == start) { error(line, (i < toks.size() ? toks.get(i).off() : head.end()) + 1, "missing value"); return null; }
            Tok first = toks.get(start);
            if (i - start == 1 && first.kind() == Kind.STR) {
                if (!allowStrings) { error(line, first.off() + 1, "strings are only allowed in .byte"); return null; }
                out.add(new Data(null, first.text(), first.off() + 1));
            } else {
                int[] fail = {first.off()};
                X x = parseExpr(toks, start, i, fail);
                if (x == null) { error(line, fail[0] + 1, "bad expression"); return null; }
                out.add(new Data(x, null, first.off() + 1));
            }
            start = i + 1;
        }
        return out;
    }

    private long instruction(int line, Tok head, List<Tok> operands, long loc) {
        List<Instruction> cands = new ArrayList<>();
        for (Instruction i : spec.instructions) if (i.mnemonic.equalsIgnoreCase(head.text())) cands.add(i);
        if (cands.isEmpty()) { error(line, head.off() + 1, "unknown instruction '" + head.text() + "'"); return loc; }
        for (Instruction ins : cands) {
            List<Operand> ops = new ArrayList<>();
            if (match(ins, 0, operands, 0, ops))
                return place(new Stmt(line, loc, ins, ops, List.of(), 0, 0), ins.cells(spec.cellBits), head);
        }
        StringBuilder sb = new StringBuilder();
        for (Instruction i : cands) sb.append(sb.isEmpty() ? "" : " | ").append(i);
        int col = (operands.isEmpty() ? head.end() : operands.get(0).off()) + 1;
        error(line, col, "invalid operands for " + head.text() + "; expected " + sb);
        return loc;
    }

    /** Matches operand tokens against the syntax template from positions (pi, ti). */
    private boolean match(Instruction ins, int pi, List<Tok> toks, int ti, List<Operand> ops) {
        List<Tok> pat = ins.syntaxTokens;
        if (pat.get(pi).kind() == Kind.EOF) return ti == toks.size();
        Tok pt = pat.get(pi);
        Field f = pt.kind() == Kind.IDENT ? ins.format.field(pt.text()) : null;
        if (f == null) {
            if (ti >= toks.size()) return false;
            Tok t = toks.get(ti);
            boolean same = pt.kind() == Kind.IDENT ? t.kind() == Kind.IDENT && t.text().equalsIgnoreCase(pt.text()) : t.kind() == Kind.OP && t.text().equals(pt.text());
            return same && match(ins, pi + 1, toks, ti + 1, ops);
        }
        if (f.kind() == FieldKind.REGISTER) {
            if (ti >= toks.size() || toks.get(ti).kind() != Kind.IDENT) return false;
            int r = spec.registerIndex(toks.get(ti).text());
            if (r < 0) return false;
            ops.add(new Operand(f, null, r, toks.get(ti).off() + 1));
            if (match(ins, pi + 1, toks, ti + 1, ops)) return true;
            ops.remove(ops.size() - 1);
            return false;
        }
        for (int end = toks.size(); end > ti; end--) {
            X x = parseExpr(toks, ti, end, new int[1]);
            if (x == null) continue;
            ops.add(new Operand(f, x, 0, toks.get(ti).off() + 1));
            if (match(ins, pi + 1, toks, end, ops)) return true;
            ops.remove(ops.size() - 1);
        }
        return false;
    }

    // ---- pass 2: evaluate and encode

    private long[] pass2(Stmt s) {
        here = s.addr;
        try {
            if (s.ins != null) return encode(s);
            List<Long> vals = new ArrayList<>();
            for (Data d : s.data) {
                if (d.text != null) {
                    for (char c : d.text.toCharArray()) vals.add(checkData(c, s.itemBits, d.col));
                } else vals.add(checkData(eval(d.expr), s.itemBits, d.col));
            }
            long[] out = new long[vals.size() * s.itemCells];
            for (int i = 0; i < vals.size(); i++) {
                long st = spec.toStream(vals.get(i), s.itemCells * spec.cellBits);
                for (int k = 0; k < s.itemCells; k++) out[i * s.itemCells + k] = (st >>> (k * spec.cellBits)) & IsaSpec.mask(spec.cellBits);
            }
            return out;
        } catch (EvalError e) {
            error(s.line, e.col, e.getMessage());
            return null;
        }
    }

    private long checkData(long v, int bits, int col) throws EvalError {
        if (!fits(v, bits, true, true)) throw new EvalError(col, "value " + v + " does not fit in " + bits + " bits");
        return v & IsaSpec.mask(bits);
    }

    /** True if v is representable in w bits as unsigned (when allowed) or signed (when allowed). */
    static boolean fits(long v, int w, boolean unsigned, boolean signed) {
        if (w >= 64) return true;
        boolean u = v >= 0 && (w == 63 || v < (1L << w));
        boolean s = v >= -(1L << (w - 1)) && v < (1L << (w - 1));
        return (unsigned && u) || (signed && s);
    }

    private long[] encode(Stmt s) throws EvalError {
        Instruction ins = s.ins;
        int len = ins.format.length(), cells = len / spec.cellBits;
        long word = ins.match, next = (s.addr + cells) & IsaSpec.mask(spec.addressWidth);
        for (Operand o : s.ops) {
            Field f = o.field;
            long v = o.expr == null ? o.reg : eval(o.expr);
            switch (f.kind()) {
                case UIMM, OPCODE, REGISTER -> {
                    if (!fits(v, f.width(), true, false)) throw new EvalError(o.col, "value " + v + " does not fit the " + f.width() + "-bit unsigned field '" + f.name() + "'");
                }
                case SIMM -> {
                    if (!fits(v, f.width(), false, true)) throw new EvalError(o.col, "value " + v + " does not fit the " + f.width() + "-bit signed field '" + f.name() + "'");
                }
                case IMM -> {
                    if (!fits(v, f.width(), true, true)) throw new EvalError(o.col, "value " + v + " does not fit the " + f.width() + "-bit field '" + f.name() + "'");
                }
                case PCREL -> {
                    long diff = Rtl.sx((v - next) & IsaSpec.mask(spec.addressWidth), spec.addressWidth);
                    if (diff % f.scale() != 0)
                        throw new EvalError(o.col, "branch target 0x" + Long.toHexString(v) + " is not a multiple of " + f.scale() + " from 0x" + Long.toHexString(next));
                    v = diff / f.scale();
                    if (!fits(v, f.width(), false, true))
                        throw new EvalError(o.col, "branch target 0x" + Long.toHexString(o.expr == null ? 0 : eval(o.expr)) + " is out of range (offset " + v + " needs more than " + f.width() + " bits)");
                }
            }
            word |= (v & IsaSpec.mask(f.width())) << f.lo();
        }
        long st = spec.toStream(word, len);
        long[] out = new long[cells];
        for (int k = 0; k < cells; k++) out[k] = (st >>> (k * spec.cellBits)) & IsaSpec.mask(spec.cellBits);
        return out;
    }

    /**
     * Evaluates {@code x}. Every .equ it refers to adds that constant's own depth, so the total is bounded
     * here, and so is the number of steps of one top-level evaluation.
     */
    private long eval(X x) throws EvalError {
        if (evalDepth == MAX_EVAL_DEPTH) throw new EvalError(1, "expression nested too deeply through .equ constants");
        if (evalDepth == 0) evalSteps = 0;
        if (++evalSteps > MAX_EVAL_STEPS) throw new EvalError(1, "expression takes too many steps to evaluate through .equ constants");
        evalDepth++;
        try {
            return evaluate(x);
        } finally {
            evalDepth--;
        }
    }

    private long evaluate(X x) throws EvalError {
        return switch (x) {
            case Num n -> n.v;
            case Here _ -> here;
            case Sym s -> symbol(s.name, s.col);
            case Un u -> {
                long a = eval(u.a);
                yield switch (u.op) { case "-" -> -a; case "~" -> ~a; default -> a; };
            }
            case Bin b -> {
                long a = eval(b.a), c = eval(b.b);
                yield switch (b.op) {
                    case "+" -> a + c;
                    case "-" -> a - c;
                    case "*" -> a * c;
                    case "/", "%" -> {
                        if (c == 0) throw new EvalError(b.col, "division by zero");
                        yield b.op.equals("/") ? a / c : a % c;
                    }
                    case "&" -> a & c;
                    case "|" -> a | c;
                    case "^" -> a ^ c;
                    case "<<" -> c < 0 || c > 63 ? 0 : a << c;
                    default -> c < 0 || c > 63 ? (a < 0 ? -1 : 0) : a >> c;
                };
            }
        };
    }

    private long symbol(String name, int col) throws EvalError {
        Long l = labels.get(name);
        if (l != null) return l;
        Equ q = equs.get(name);
        if (q == null) throw new EvalError(col, "undefined symbol '" + name + "'");
        if (!evaluating.add(name)) throw new EvalError(col, "symbol '" + name + "' is defined in terms of itself");
        long saved = here;
        try {
            return eval(q.expr);
        } catch (EvalError e) {
            // Report at the use site; the message names the constant whose definition failed.
            throw new EvalError(col, e.getMessage().startsWith("in .equ") ? e.getMessage() : "in .equ " + name + " (line " + q.line + "): " + e.getMessage());
        } finally {
            evaluating.remove(name);
            here = saved;
        }
    }

    // ---- expression parser over tokens [from, to); returns null unless it consumes exactly that range

    private X parseExpr(List<Tok> toks, int from, int to, int[] fail) {
        int[] p = {from};
        X x = level(toks, p, to, 0, 0, fail);
        if (x == null) return null;
        if (p[0] != to) { fail[0] = toks.get(p[0]).off(); return null; }
        return x;
    }

    private static final List<List<String>> LEVELS = List.of(List.of("|"), List.of("^"), List.of("&"), List.of("<<", ">>"),
            List.of("+", "-"), List.of("*", "/", "%"));

    /** {@code depth} counts brackets, unary operators and chained operators, which all nest the tree. */
    private X level(List<Tok> toks, int[] p, int to, int lv, int depth, int[] fail) {
        if (lv == LEVELS.size()) return unary(toks, p, to, depth, fail);
        X a = level(toks, p, to, lv + 1, depth, fail);
        while (a != null && p[0] < to && toks.get(p[0]).kind() == Kind.OP && LEVELS.get(lv).contains(toks.get(p[0]).text())) {
            Tok op = toks.get(p[0]++);
            X b = level(toks, p, to, lv + 1, ++depth, fail);
            if (b == null) return null;
            a = new Bin(op.text(), a, b, op.off() + 1);
        }
        return a;
    }

    private X unary(List<Tok> toks, int[] p, int to, int depth, int[] fail) {
        if (p[0] >= to) { fail[0] = p[0] < toks.size() ? toks.get(p[0]).off() : 0; return null; }
        Tok t = toks.get(p[0]);
        if (depth > MAX_DEPTH) throw new TooDeep(t.off() + 1);
        if (t.is("-") || t.is("~") || t.is("+")) {
            p[0]++;
            X a = unary(toks, p, to, depth + 1, fail);
            return a == null ? null : new Un(t.text(), a);
        }
        p[0]++;
        if (t.kind() == Kind.NUM) return new Num(t.value());
        if (t.is("$")) return new Here();
        if (t.kind() == Kind.IDENT && !t.text().startsWith(".") && spec.registerIndex(t.text()) < 0) return new Sym(t.text(), t.off() + 1);
        if (t.is("(")) {
            X a = level(toks, p, to, 0, depth + 1, fail);
            if (a == null) return null;
            if (p[0] < to && toks.get(p[0]).is(")")) { p[0]++; return a; }
            fail[0] = p[0] < toks.size() ? toks.get(p[0]).off() : t.off();
            return null;
        }
        fail[0] = t.off();
        return null;
    }
}
