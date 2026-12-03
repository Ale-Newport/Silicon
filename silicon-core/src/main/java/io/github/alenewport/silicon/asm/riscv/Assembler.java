package io.github.alenewport.silicon.asm.riscv;

import io.github.alenewport.silicon.asm.AsmException;
import io.github.alenewport.silicon.asm.Diagnostic;
import io.github.alenewport.silicon.asm.LineEntry;
import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Relocation;
import io.github.alenewport.silicon.asm.Section;
import io.github.alenewport.silicon.asm.Symbol;
import io.github.alenewport.silicon.asm.riscv.Isa.Fmt;
import io.github.alenewport.silicon.asm.riscv.Isa.Op;
import io.github.alenewport.silicon.asm.riscv.Lexer.Kind;
import io.github.alenewport.silicon.asm.riscv.Lexer.Token;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Two-pass assembler for a GNU-as compatible subset of RISC-V assembly (RV32/RV64 I, M, A, Zicsr,
 * Zifencei and privileged instructions). Pass 1 parses statements, lays out sections and defines
 * labels; pass 2 evaluates operands, encodes instructions and emits relocations for references that
 * cannot be resolved inside one section. See {@code docs/assembler.md} for the accepted syntax.
 *
 * <p>Every input is bounded (section size, statements expanded by {@code .rept}/macros, expression
 * depth), so malformed or hostile sources fail with diagnostics instead of exhausting resources.
 */
public final class Assembler {
    public static final int MAX_SECTION_SIZE = 64 << 20;
    public static final int MAX_SOURCE_CHARS = 64 << 20;
    private static final int MAX_STATEMENTS = 4_000_000, MAX_ERRORS = 100, MAX_MACRO_DEPTH = 64, MAX_EXPR_DEPTH = 200;
    private static final long MAX_ALIGN = 1 << 16, MAX_TOTAL_SIZE = 256L << 20; // the linker's image limit
    /** Assembly rounds that may still turn out-of-range branches into long branches. */
    private static final int MAX_RELAX_ROUNDS = 16;
    /** GNU as and LLVM accept an immediate as the last operand of these R-type mnemonics. */
    private static final Map<String, String> IMMEDIATE_FORMS = Map.ofEntries(Map.entry("add", "addi"), Map.entry("and", "andi"),
            Map.entry("or", "ori"), Map.entry("xor", "xori"), Map.entry("slt", "slti"), Map.entry("sltu", "sltiu"),
            Map.entry("sll", "slli"), Map.entry("srl", "srli"), Map.entry("sra", "srai"), Map.entry("addw", "addiw"),
            Map.entry("sllw", "slliw"), Map.entry("srlw", "srliw"), Map.entry("sraw", "sraiw"));
    private static final Pattern LINE_MARKER = Pattern.compile("#\\s*(?:line\\s+)?(\\d{1,9})(?:\\s+\"((?:[^\"\\\\]|\\\\.)*)\")?(\\s+\\d+)*\\s*");
    private static final Pattern FIRST_WORD = Pattern.compile("\\s*(?:[\\w.$]+\\s*:\\s*)*([\\w.$]+).*", Pattern.DOTALL);
    private static final char LOCAL_MARK = '\u0002';
    private static final Set<String> IGNORED = Set.of(".file", ".ident", ".attribute", ".addrsig", ".addrsig_sym",
            ".hidden", ".protected", ".internal", ".loc");

    private record Loc(String file, int line, int col) { }

    private record Line(String text, Loc loc) { }

    private record Deferred(Loc loc, Runnable work) { }

    private record SecOff(Sec sec, long off) { }

    private static final class Sec {
        final String name;
        final int flags;
        final boolean nobits;
        long align = 1, size;
        byte[] data = new byte[0];
        final List<PendingReloc> relocs = new ArrayList<>();
        final List<LineEntry> lines = new ArrayList<>();

        Sec(String name, int flags, boolean nobits) {
            this.name = name;
            this.flags = flags;
            this.nobits = nobits;
        }
    }

    private record PendingReloc(long offset, int type, Sym sym, long addend) { }

    private static final class Sym {
        final String name;
        Sec sec;
        long off, size;
        Long constant;
        Val alias;
        boolean resolving, referenced, inReloc;
        Loc ref;
        Symbol.Binding binding;
        Symbol.Type type = Symbol.Type.NOTYPE;

        Sym(String name) { this.name = name; }

        boolean isLocal() { return binding == null || binding == Symbol.Binding.LOCAL; }
    }

    /** A value: constant {@code c} plus an optional symbol minus an optional symbol. */
    private record Val(long c, Sym plus, Sym minus) {
        boolean abs() { return plus == null && minus == null; }
    }

    private sealed interface Expr permits Num, Ref, Unary, Binary { }

    private record Num(long v) implements Expr { }

    private record Ref(Sym sym, int col) implements Expr { }

    private record Unary(String op, Expr e, int col) implements Expr { }

    private record Binary(String op, Expr l, Expr r, int col) implements Expr { }

    /** An immediate operand, optionally wrapped in %hi/%lo/%pcrel_hi/%pcrel_lo. */
    private record Imm(String mod, Expr e, int col) { }

    private record Mem(Imm off, int reg) { }

    private record Macro(List<String> params, List<Line> body) { }

    private static final class Collect {
        final String kind;
        final Macro macro;
        final long count;
        final List<Line> body = new ArrayList<>();
        final Loc start;
        int nest;

        Collect(String kind, List<String> params, long count, Loc start) {
            this.kind = kind;
            this.macro = new Macro(params, body);
            this.count = count;
            this.start = start;
        }
    }

    @FunctionalInterface
    private interface Emit { void emit(Sec s, long at); }

    private final String fileName;
    private final int xlen;
    private final Map<String, Sec> sections = new LinkedHashMap<>();
    private final Map<String, Sym> syms = new LinkedHashMap<>();
    private final List<Sym> anonymous = new ArrayList<>();
    private final Map<String, Integer> numericCounts = new HashMap<>();
    private final Map<SecOff, Imm> pcrelHi = new HashMap<>();
    private final List<Deferred> pass2 = new ArrayList<>();
    private final List<Diagnostic> errors = new ArrayList<>();
    private final Map<String, Macro> macros = new HashMap<>();
    private final Deque<Sec> sectionStack = new ArrayDeque<>();
    /** Conditional branches (by emission order) assembled as an inverted branch over a {@code jal}. */
    private final Set<Integer> longBranches;
    /** Short branches found out of range in this round; non-empty means another round is needed. */
    private final Set<Integer> tooFar = new HashSet<>();
    private final boolean mayRelax;
    private Sec cur, prev;
    private Collect collecting;
    private int statements, depth, tempCount, macroCount, branches;
    private long emitted; // bytes of section contents, across all sections
    private Loc loc;

    private Assembler(String fileName, int xlen, Set<Integer> longBranches, boolean mayRelax) {
        if (xlen != 32 && xlen != 64) throw new IllegalArgumentException("xlen must be 32 or 64");
        this.fileName = fileName;
        this.xlen = xlen;
        this.longBranches = longBranches;
        this.mayRelax = mayRelax;
    }

    /**
     * Assembles {@code source} for RV32 ({@code xlen} 32) or RV64 ({@code xlen} 64).
     *
     * @throws AsmException with every diagnostic (file:line:col) if the source has errors
     */
    public static ObjectFile assemble(String fileName, String source, int xlen) {
        // Like LLVM, a conditional branch to a label of the same section that is out of range becomes
        // an inverted branch over "jal zero, target". Sizes are fixed in pass 1, so the source is
        // assembled again with those branches widened until none is out of range (bounded rounds).
        Set<Integer> longBranches = new HashSet<>();
        for (int round = 1; ; round++) {
            Assembler a = new Assembler(fileName, xlen, longBranches, round < MAX_RELAX_ROUNDS);
            ObjectFile obj = a.run(source);
            if (obj != null) return obj;
            longBranches.addAll(a.tooFar);
        }
    }

    // ---------------------------------------------------------------- driver

    private ObjectFile run(String src) {
        if (src.length() > MAX_SOURCE_CHARS) throw new AsmException(List.of(new Diagnostic(fileName, 1, 0, "source too large")));
        cur = section(".text", null, null);
        String file = fileName;
        int line = 0;
        boolean inComment = false;
        for (String raw : src.split("\n", -1)) {
            line++;
            if (!inComment) {
                Matcher m = LINE_MARKER.matcher(raw);
                if (m.matches()) {
                    if (m.group(2) != null) file = m.group(2).replaceAll("\\\\(.)", "$1");
                    line = Integer.parseInt(m.group(1)) - 1;
                    continue;
                }
            }
            StringBuilder b = new StringBuilder();
            int start = 0;
            char quote = 0;
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                boolean pairNext = i + 1 < raw.length();
                if (inComment) {
                    if (c == '*' && pairNext && raw.charAt(i + 1) == '/') {
                        inComment = false;
                        b.append(' ');
                        i++;
                    }
                    b.append(' ');
                    continue;
                }
                if (quote != 0) {
                    b.append(c);
                    if (c == '\\' && pairNext) b.append(raw.charAt(++i));
                    else if (c == quote) quote = 0;
                    continue;
                }
                if (c == '#') break;
                if (c == '/' && pairNext && raw.charAt(i + 1) == '*') {
                    inComment = true;
                    b.append("  ");
                    i++;
                    continue;
                }
                if (c == ';') {
                    statement(b.toString(), new Loc(file, line, start + 1));
                    b.setLength(0);
                    start = i + 1;
                    continue;
                }
                if (c == '"' || c == '\'') quote = c;
                b.append(c);
            }
            statement(b.toString(), new Loc(file, line, start + 1));
            if (errors.size() >= MAX_ERRORS) break;
        }
        if (collecting != null)
            error(collecting.start, 0, "missing " + (collecting.kind.equals(".macro") ? ".endm" : ".endr") + " for " + collecting.kind);
        for (Deferred d : pass2) {
            if (errors.size() >= MAX_ERRORS) break;
            loc = d.loc;
            try {
                d.work.run();
            } catch (AsmError e) {
                error(d.loc, e.col, e.getMessage());
            }
        }
        if (!tooFar.isEmpty()) return null;
        ObjectFile obj = build();
        if (!errors.isEmpty()) throw new AsmException(errors);
        return obj;
    }

    /** An error found while building the symbol table; skipped if the same problem was already reported. */
    private void buildError(String message) {
        if (errors.stream().noneMatch(d -> d.message().equals(message))) errors.add(new Diagnostic(fileName, 0, 0, message));
    }

    private void error(Loc at, int col, String message) {
        if (errors.size() < MAX_ERRORS) errors.add(new Diagnostic(at.file, at.line, col > 0 ? col : at.col, message));
    }

    private void statement(String text, Loc at) {
        if (text.isBlank()) return;
        loc = at;
        try {
            if (++statements > MAX_STATEMENTS) {
                error(at, 0, "too many statements after .rept/macro expansion (limit " + MAX_STATEMENTS + ")");
                throw new AsmException(errors);
            }
            if (collecting != null) {
                collect(text, at);
                return;
            }
            List<Token> t = Lexer.lex(text, at.col);
            int i = 0;
            while (i + 1 < t.size() && t.get(i + 1).is(":")
                    && (t.get(i).kind() == Kind.IDENT || t.get(i).kind() == Kind.NUM && t.get(i).text().matches("[0-9]+"))) {
                label(t.get(i));
                i += 2;
            }
            if (i == t.size()) return;
            Token head = t.get(i);
            List<Token> rest = t.subList(i + 1, t.size());
            if (head.kind() != Kind.IDENT) throw err(head, "expected an instruction or directive, got '" + head.text() + "'");
            if (!rest.isEmpty() && rest.getFirst().is("=")) assign(head, rest.subList(1, rest.size()));
            else if (macros.containsKey(head.text())) expand(head, text, at);
            else if (head.text().startsWith(".")) directive(head, rest);
            else instruction(head, rest);
        } catch (AsmError e) {
            error(at, e.col, e.getMessage());
        }
    }

    // ---------------------------------------------------------------- macros and .rept

    private void collect(String text, Loc at) {
        Matcher m = FIRST_WORD.matcher(text);
        String first = m.matches() ? m.group(1) : "";
        if (first.equals(".rept") || first.equals(".macro")) {
            collecting.nest++;
        } else if (first.equals(".endr") || first.equals(".endm")) {
            if (collecting.nest-- == 0) {
                String expected = collecting.kind.equals(".macro") ? ".endm" : ".endr";
                if (!first.equals(expected)) throw new AsmError(0, first + " without matching " + (first.equals(".endm") ? ".macro" : ".rept"));
                Collect c = collecting;
                collecting = null;
                if (c.kind.equals(".rept")) {
                    for (long k = 0; k < c.count; k++) replay(c.body, Map.of());
                }
                return;
            }
        }
        collecting.body.add(new Line(text, at));
    }

    private void replay(List<Line> body, Map<String, String> args) {
        if (++depth > MAX_MACRO_DEPTH) {
            depth--;
            throw new AsmError(0, "macro or .rept nesting too deep");
        }
        try {
            String unique = Integer.toString(macroCount++);
            for (Line l : body) {
                String text = l.text;
                if (!args.isEmpty() || text.contains("\\@")) {
                    StringBuilder b = new StringBuilder();
                    for (int i = 0; i < text.length(); i++) {
                        char c = text.charAt(i);
                        if (c == '\\' && i + 1 < text.length()) {
                            if (text.charAt(i + 1) == '@') {
                                b.append(unique);
                                i++;
                                continue;
                            }
                            int j = i + 1;
                            while (j < text.length() && Lexer.identPart(text.charAt(j))) j++;
                            String name = text.substring(i + 1, j);
                            if (args.containsKey(name)) {
                                b.append(args.get(name));
                                if (j < text.length() && text.startsWith("\\()", j)) j += 3;
                                i = j - 1;
                                continue;
                            }
                        }
                        b.append(c);
                    }
                    text = b.toString();
                }
                statement(text, l.loc);
                if (errors.size() >= MAX_ERRORS) return;
            }
        } finally {
            depth--;
        }
    }

    private void expand(Token head, String text, Loc at) {
        Macro m = macros.get(head.text());
        String argText = text.substring(head.col() - at.col + head.text().length());
        List<String> args = new ArrayList<>();
        if (!argText.isBlank()) {
            int d = 0, start = 0;
            char quote = 0;
            for (int i = 0; i < argText.length(); i++) {
                char c = argText.charAt(i);
                if (quote != 0) { if (c == quote) quote = 0; continue; }
                if (c == '"') quote = c;
                else if (c == '(') d++;
                else if (c == ')') d--;
                else if (c == ',' && d == 0) {
                    args.add(argText.substring(start, i).strip());
                    start = i + 1;
                }
            }
            args.add(argText.substring(start).strip());
        }
        if (args.size() > m.params.size()) throw err(head, "macro '" + head.text() + "' takes " + m.params.size() + " arguments, got " + args.size());
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < m.params.size(); i++) map.put(m.params.get(i), i < args.size() ? args.get(i) : "");
        Loc saved = loc;
        replay(m.body, map);
        loc = saved;
    }

    // ---------------------------------------------------------------- symbols and expressions

    private Sym sym(String name) { return syms.computeIfAbsent(name, Sym::new); }

    private static String display(String name) {
        int k = name.indexOf(LOCAL_MARK);
        return k < 0 ? name : "local label " + name.substring(2, k);
    }

    private void label(Token t) {
        String name = t.text();
        if (t.kind() == Kind.NUM) name = ".L" + t.text() + LOCAL_MARK + numericCounts.merge(t.text(), 1, Integer::sum);
        Sym s = sym(name);
        if (s.sec != null || s.constant != null || s.alias != null) throw err(t, "symbol '" + display(name) + "' is already defined");
        s.sec = cur;
        s.off = cur.size;
    }

    private Sym localRef(Token t) {
        String n = t.text().substring(0, t.text().length() - 1);
        int defined = numericCounts.getOrDefault(n, 0);
        boolean back = t.text().endsWith("b");
        if (back && defined == 0) throw err(t, "no previous definition of local label " + n);
        Sym s = sym(".L" + n + LOCAL_MARK + (back ? defined : defined + 1));
        if (s.ref == null) s.ref = new Loc(loc.file, loc.line, t.col());
        return s;
    }

    private Sym anonymousLabel(Sec s, long off, String prefix) {
        Sym a = new Sym(".L" + prefix + tempCount++);
        a.sec = s;
        a.off = off;
        anonymous.add(a);
        return a;
    }

    private static final class Cursor {
        final List<Token> t;
        int i;

        Cursor(List<Token> t) { this.t = t; }

        boolean done() { return i >= t.size(); }

        Token peek() { return t.get(i); }
    }

    private Expr parse(List<Token> t) {
        if (t.isEmpty()) throw new AsmError(0, "expected an expression");
        Cursor c = new Cursor(t);
        Expr e = binary(c, 0, 0);
        if (!c.done()) throw err(c.peek(), "unexpected '" + c.peek().text() + "' in expression");
        return e;
    }

    private static int precedence(Token t) {
        if (t.kind() != Kind.PUNCT) return -1;
        return switch (t.text()) {
            case "+", "-" -> 1;
            case "|", "&", "^" -> 2;
            case "*", "/", "%", "<<", ">>" -> 3;
            default -> -1;
        };
    }

    private Expr binary(Cursor c, int min, int depth) {
        if (depth > MAX_EXPR_DEPTH) throw new AsmError(0, "expression nested too deeply");
        Expr l = unary(c, depth + 1);
        while (!c.done()) {
            Token op = c.peek();
            int p = precedence(op);
            if (p < min) break;
            c.i++;
            if (++depth > MAX_EXPR_DEPTH) throw new AsmError(0, "expression nested too deeply"); // each operator nests the tree
            l = new Binary(op.text(), l, binary(c, p + 1, depth + 1), op.col());
        }
        return l;
    }

    private Expr unary(Cursor c, int depth) {
        if (depth > MAX_EXPR_DEPTH) throw new AsmError(0, "expression nested too deeply");
        if (c.done()) {
            Token last = c.t.get(c.t.size() - 1);
            throw new AsmError(last.col() + last.text().length(), "expected an expression");
        }
        Token t = c.t.get(c.i++);
        switch (t.kind()) {
            case NUM: return new Num(t.value());
            case LOCALREF: return new Ref(localRef(t), t.col());
            case IDENT:
                if (t.text().equals(".")) return new Ref(anonymousLabel(cur, cur.size, "dot"), t.col());
                Sym s = sym(t.text());
                return s.constant != null ? new Num(s.constant) : new Ref(s, t.col());
            case PUNCT:
                if (t.is("-") || t.is("~") || t.is("+")) return new Unary(t.text(), unary(c, depth + 1), t.col());
                if (t.is("(")) {
                    Expr e = binary(c, 0, depth + 1);
                    if (c.done() || !c.peek().is(")")) throw new AsmError(t.col(), "missing ')'");
                    c.i++;
                    return e;
                }
                break;
            default:
                break;
        }
        throw err(t, "unexpected '" + t.text() + "' in expression");
    }

    private Val eval(Expr e) {
        return switch (e) {
            case Num n -> new Val(n.v, null, null);
            case Ref r -> resolve(r.sym, r.col);
            case Unary u -> {
                Val v = eval(u.e);
                if (u.op.equals("+")) yield v;
                if (u.op.equals("-")) yield new Val(-v.c, v.minus, v.plus);
                if (!v.abs()) throw new AsmError(u.col, "'~' needs a constant operand");
                yield new Val(~v.c, null, null);
            }
            case Binary b -> {
                Val l = eval(b.l), r = eval(b.r);
                if (b.op.equals("+")) yield add(l, r, b.col);
                if (b.op.equals("-")) yield add(l, new Val(-r.c, r.minus, r.plus), b.col);
                if (!l.abs() || !r.abs()) throw new AsmError(b.col, "operator '" + b.op + "' needs constant operands");
                long x = l.c, y = r.c;
                yield new Val(switch (b.op) {
                    case "*" -> x * y;
                    case "/", "%" -> {
                        if (y == 0) throw new AsmError(b.col, "division by zero");
                        yield b.op.equals("/") ? x / y : x % y;
                    }
                    case "<<", ">>" -> {
                        if (y < 0 || y > 63) throw new AsmError(b.col, "shift count " + y + " out of range [0, 63]");
                        yield b.op.equals("<<") ? x << y : x >>> y;
                    }
                    case "&" -> x & y;
                    case "|" -> x | y;
                    default -> x ^ y;
                }, null, null);
            }
        };
    }

    private Val resolve(Sym s, int col) {
        s.referenced = true;
        if (s.constant != null) return new Val(s.constant, null, null);
        if (s.alias == null) return new Val(0, s, null);
        if (s.resolving) throw new AsmError(col, "circular definition of '" + s.name + "'");
        s.resolving = true;
        try {
            Val a = s.alias, v = new Val(a.c, null, null);
            if (a.plus != null) v = add(v, resolve(a.plus, col), col);
            if (a.minus != null) {
                Val m = resolve(a.minus, col);
                v = add(v, new Val(-m.c, m.minus, m.plus), col);
            }
            return v;
        } finally {
            s.resolving = false;
        }
    }

    private static Val add(Val a, Val b, int col) {
        if (a.plus != null && b.plus != null || a.minus != null && b.minus != null)
            throw new AsmError(col, "expression is too complex to relocate (more than one symbol per sign)");
        Sym plus = a.plus != null ? a.plus : b.plus, minus = a.minus != null ? a.minus : b.minus;
        long c = a.c + b.c;
        if (plus != null && plus == minus) return new Val(c, null, null);
        if (plus != null && minus != null && plus.sec != null && plus.sec == minus.sec) return new Val(c + plus.off - minus.off, null, null);
        return new Val(c, plus, minus);
    }

    /** Evaluates now (pass 1); symbols must already be defined. */
    private long constant(Expr e, int col) {
        Val v = eval(e);
        if (!v.abs()) throw new AsmError(col, "expected a constant expression (symbols must be defined before this use)");
        return v.c;
    }

    private long constant(List<Token> t) { return constant(parse(t), t.getFirst().col()); }

    private void assign(Token name, List<Token> value) {
        if (name.text().equals(".")) throw err(name, "assigning to '.' is not supported");
        Sym s = sym(name.text());
        if (s.sec != null) throw err(name, "symbol '" + name.text() + "' is already defined as a label");
        Val v = eval(parse(value));
        s.constant = v.abs() ? v.c : null;
        s.alias = v.abs() ? null : v;
    }

    // ---------------------------------------------------------------- operands

    private static AsmError err(Token t, String message) { return new AsmError(t.col(), message); }

    private static List<List<Token>> operands(List<Token> t) {
        List<List<Token>> out = new ArrayList<>();
        if (t.isEmpty()) return out;
        int depth = 0, start = 0;
        for (int i = 0; i <= t.size(); i++) {
            if (i < t.size()) {
                Token x = t.get(i);
                if (x.is("(")) depth++;
                else if (x.is(")")) depth--;
                if (!x.is(",") || depth != 0) continue;
            }
            if (start == i) throw new AsmError(i < t.size() ? t.get(i).col() : t.get(i - 1).col(), "missing operand");
            out.add(t.subList(start, i));
            start = i + 1;
        }
        return out;
    }

    private static String text(List<Token> o) {
        StringBuilder b = new StringBuilder();
        for (Token t : o) b.append(t.kind() == Kind.STR ? '"' + t.text() + '"' : t.text());
        return b.toString();
    }

    private static boolean isReg(List<Token> o) {
        return o.size() == 1 && o.getFirst().kind() == Kind.IDENT && Isa.register(o.getFirst().text()) >= 0;
    }

    private static int reg(List<Token> o) {
        if (!isReg(o)) throw err(o.getFirst(), "expected a register, got '" + text(o) + "'");
        return Isa.register(o.getFirst().text());
    }

    private Imm imm(List<Token> o) {
        Token f = o.getFirst();
        if (isReg(o)) throw err(f, "expected an immediate or symbol, got register '" + f.text() + "'");
        if (f.is("%")) {
            if (o.size() < 4 || o.get(1).kind() != Kind.IDENT || !o.get(2).is("(") || !o.getLast().is(")"))
                throw err(f, "malformed relocation modifier, expected %name(expression)");
            String mod = o.get(1).text();
            if (!Set.of("hi", "lo", "pcrel_hi", "pcrel_lo").contains(mod)) throw err(o.get(1), "unsupported relocation modifier %" + mod);
            return new Imm(mod, parse(o.subList(3, o.size() - 1)), f.col());
        }
        return new Imm(null, parse(o), f.col());
    }

    /** Parses {@code [offset](reg)}; returns null if the operand has another shape. */
    private Mem mem(List<Token> o) {
        if (!o.getLast().is(")")) return null;
        int d = 0, j = o.size() - 1;
        for (; j >= 0; j--) {
            if (o.get(j).is(")")) d++;
            else if (o.get(j).is("(") && --d == 0) break;
        }
        if (j < 0 || !isReg(o.subList(j + 1, o.size() - 1))) return null;
        int r = reg(o.subList(j + 1, o.size() - 1));
        return new Mem(j == 0 ? new Imm(null, new Num(0), o.getFirst().col()) : imm(o.subList(0, j)), r);
    }

    private Mem memRequired(List<Token> o) {
        Mem m = mem(o);
        if (m == null) throw err(o.getFirst(), "expected offset(register), got '" + text(o) + "'");
        return m;
    }

    private static void count(List<List<Token>> o, int n, Token head) {
        if (o.size() != n) throw err(head, "'" + head.text() + "' expects " + n + " operand" + (n == 1 ? "" : "s") + ", got " + o.size());
    }

    private int csr(List<Token> o) {
        if (o.size() == 1 && o.getFirst().kind() == Kind.IDENT) {
            int n = Isa.csr(o.getFirst().text());
            if (n >= 0) return n;
            Sym s = syms.get(o.getFirst().text());
            if (s == null || s.constant == null) throw err(o.getFirst(), "unknown CSR '" + o.getFirst().text() + "'");
        }
        long v = constant(o);
        if (v < 0 || v > 0xFFF) throw err(o.getFirst(), "CSR number " + v + " out of range [0, 4095]");
        return (int) v;
    }

    // ---------------------------------------------------------------- emission

    /** Grows the current section by {@code n} bytes; {@code what} names the content, null for padding. */
    private long reserve(long n, String what) {
        Sec s = cur;
        if (s.nobits && n > 0) throw new AsmError(0, "cannot emit " + (what == null ? "data" : what) + " into NOBITS section " + s.name);
        long at = s.size;
        if (at + n > MAX_SECTION_SIZE) throw new AsmError(0, "section " + s.name + " exceeds " + MAX_SECTION_SIZE + " bytes");
        if ((emitted += n) > MAX_TOTAL_SIZE) throw new AsmError(0, "sections together exceed " + MAX_TOTAL_SIZE + " bytes");
        if (at + n > s.data.length) s.data = Arrays.copyOf(s.data, (int) Math.min(MAX_SECTION_SIZE, Math.max(at + n, s.data.length * 2L + 64)));
        s.size = at + n;
        if (n > 0 && what != null) s.lines.add(new LineEntry(at, (int) n, loc.file, loc.line));
        return at;
    }

    private static void put(Sec s, long at, int size, long v) {
        for (int i = 0; i < size; i++) s.data[(int) at + i] = (byte) (v >>> 8 * i);
    }

    private void word(int w) { put(cur, reserve(4, "instructions"), 4, w); }

    /** Reserves {@code n} instructions now and encodes them in pass 2. */
    private long code(int n, Emit e) {
        Sec s = cur;
        long at = reserve(4L * n, "instructions");
        Loc l = loc;
        pass2.add(new Deferred(l, () -> e.emit(s, at)));
        return at;
    }

    private static void reloc(Sec s, long at, int type, Sym sym, long addend) {
        sym.inReloc = true;
        s.relocs.add(new PendingReloc(at, type, sym, addend));
    }

    private Op op(String name, Token head) {
        Op op = Isa.op(name);
        if (op.rv64Only() && xlen == 32) throw err(head, "'" + head.text() + "' requires RV64");
        return op;
    }

    private static int enc(Op op, int rd, int rs1, int rs2) { return op.match() | rd << 7 | rs1 << 15 | rs2 << 20; }

    private long checkedConst(Imm im, long lo, long hi, String what) {
        if (im.mod != null) throw new AsmError(im.col, "%" + im.mod + " is not allowed here");
        Val v = eval(im.e);
        if (!v.abs()) throw new AsmError(im.col, what + " must be a constant");
        if (v.c < lo || v.c > hi) throw new AsmError(im.col, what + " " + v.c + " out of range [" + lo + ", " + hi + "]");
        return v.c;
    }

    /** Offset from {@code at} to the target when it is a local label in the same section, else null. */
    private Long localDelta(Imm im, Sec s, long at) {
        Val v = eval(im.e);
        if (v.abs() || v.minus != null || v.plus == null) throw new AsmError(im.col, "expected a symbol" + (v.abs() ? ", got a constant" : ""));
        return v.plus.sec == s && v.plus.isLocal() ? v.plus.off + v.c - at : null;
    }

    private Sym target(Imm im) {
        Val v = eval(im.e);
        return v.plus;
    }

    private long addend(Imm im) { return eval(im.e).c; }

    /** 12-bit I/S immediate: constant, %lo(sym) or %pcrel_lo(label). */
    private int imm12(Imm im, Sec s, long at, boolean store) {
        if (im.mod == null) return (int) checkedConst(im, -2048, 2047, "immediate");
        switch (im.mod) {
            case "lo" -> {
                Val v = eval(im.e);
                if (v.abs()) return Isa.lo12(v.c);
                if (v.minus != null || v.plus == null) throw new AsmError(im.col, "%lo needs a symbol plus a constant");
                reloc(s, at, store ? Relocs.LO12_S : Relocs.LO12_I, v.plus, v.c);
                return 0;
            }
            case "pcrel_lo" -> {
                Val v = eval(im.e);
                if (v.plus == null || v.minus != null || v.c != 0)
                    throw new AsmError(im.col, "%pcrel_lo needs the label of an auipc that uses %pcrel_hi");
                Sym label = v.plus;
                if (label.sec == s) {
                    Imm hi = pcrelHi.get(new SecOff(s, label.off));
                    if (hi == null) throw new AsmError(im.col, "%pcrel_lo label does not point to an auipc with %pcrel_hi");
                    Long d = localDelta(hi, s, label.off);
                    if (d != null) return Isa.lo12(d);
                }
                reloc(s, at, store ? Relocs.PCREL_LO12_S : Relocs.PCREL_LO12_I, label, 0);
                return 0;
            }
            default -> throw new AsmError(im.col, "%" + im.mod + " is not allowed here");
        }
    }

    /** PC-relative branch/jump offset, or 0 with a relocation for non-local targets. */
    private int pcrel(Imm im, Sec s, long at, int type, int bits) {
        if (im.mod != null) throw new AsmError(im.col, "%" + im.mod + " is not allowed here");
        Val v = eval(im.e);
        long off;
        if (v.abs()) off = v.c;
        else if (v.minus != null || v.plus == null) throw new AsmError(im.col, "invalid branch target");
        else if (v.plus.sec == s && v.plus.isLocal()) off = v.plus.off + v.c - at;
        else {
            reloc(s, at, type, v.plus, v.c);
            return 0;
        }
        if (!Isa.fitsSigned(off, bits) || (off & 1) != 0)
            throw new AsmError(im.col, "branch target out of range (offset " + off + " must be even and fit in " + bits + " signed bits)");
        return (int) off;
    }

    private void branch(Op op, int rs1, int rs2, Imm target) {
        int index = branches++, base = enc(op, 0, rs1, rs2);
        if (longBranches.contains(index)) {
            int inverted = base ^ 1 << 12, jal = enc(Isa.op("jal"), 0, 0, 0); // beq<->bne, blt<->bge, bltu<->bgeu
            code(2, (s, at) -> {
                put(s, at, 4, Isa.withImmB(inverted, 8));
                put(s, at + 4, 4, Isa.withImmJ(jal, pcrel(target, s, at + 4, Relocs.JAL, 21)));
            });
            return;
        }
        code(1, (s, at) -> {
            if (mayRelax && target.mod == null) {
                Val v = eval(target.e);
                if (v.minus == null && v.plus != null && v.plus.sec == s && v.plus.isLocal() && !Isa.fitsSigned(v.plus.off + v.c - at, 13)) {
                    tooFar.add(index);
                    return;
                }
            }
            put(s, at, 4, Isa.withImmB(base, pcrel(target, s, at, Relocs.BRANCH, 13)));
        });
    }

    private void jal(int rd, Imm target) {
        int base = enc(Isa.op("jal"), rd, 0, 0);
        code(1, (s, at) -> put(s, at, 4, Isa.withImmJ(base, pcrel(target, s, at, Relocs.JAL, 21))));
    }

    private void jalr(int rd, int rs1, Imm off) {
        int base = enc(Isa.op("jalr"), rd, rs1, 0);
        code(1, (s, at) -> put(s, at, 4, Isa.withImmI(base, imm12(off, s, at, false))));
    }

    private void memory(Op op, int r, Mem m, boolean store) {
        int base = store ? enc(op, 0, m.reg, r) : enc(op, r, m.reg, 0);
        code(1, (s, at) -> {
            int imm = imm12(m.off, s, at, store);
            put(s, at, 4, store ? Isa.withImmS(base, imm) : Isa.withImmI(base, imm));
        });
    }

    /** auipc tmp, %pcrel_hi(target) followed by an I- or S-type instruction using %pcrel_lo. */
    private void pcrelPair(int tmp, Imm target, int second, boolean store) {
        if (target.mod != null) throw new AsmError(target.col, "%" + target.mod + " is not allowed here");
        int auipc = enc(Isa.op("auipc"), tmp, 0, 0);
        code(2, (s, at) -> {
            Long d = localDelta(target, s, at);
            int hi = 0, lo = 0;
            if (d != null) {
                hi = Isa.hi20(d);
                lo = Isa.lo12(d);
            } else {
                reloc(s, at, Relocs.PCREL_HI20, target(target), addend(target));
                reloc(s, at + 4, store ? Relocs.PCREL_LO12_S : Relocs.PCREL_LO12_I, anonymousLabel(s, at, "pcrel_hi"), 0);
            }
            put(s, at, 4, Isa.withImmU(auipc, hi));
            put(s, at + 4, 4, store ? Isa.withImmS(second, lo) : Isa.withImmI(second, lo));
        });
    }

    private void call(Imm target, int link, int tmp) {
        if (target.mod != null) throw new AsmError(target.col, "%" + target.mod + " is not allowed here");
        int auipc = enc(Isa.op("auipc"), tmp, 0, 0), jalr = enc(Isa.op("jalr"), link, tmp, 0);
        code(2, (s, at) -> {
            Long d = localDelta(target, s, at);
            int hi = 0, lo = 0;
            if (d != null) {
                hi = Isa.hi20(d);
                lo = Isa.lo12(d);
            } else {
                reloc(s, at, Relocs.CALL_PLT, target(target), addend(target));
            }
            put(s, at, 4, Isa.withImmU(auipc, hi));
            put(s, at + 4, 4, Isa.withImmI(jalr, lo));
        });
    }

    // ---------------------------------------------------------------- instructions

    private void instruction(Token head, List<Token> rest) {
        String mn = head.text().toLowerCase(Locale.ROOT);
        List<List<Token>> o = operands(rest);
        if (pseudo(mn, o, head)) return;
        Op op = Isa.op(mn);
        int aqrl = 0;
        if (op == null) {
            for (String suffix : new String[] {".aqrl", ".aq", ".rl"}) {
                if (!mn.endsWith(suffix)) continue;
                Op base = Isa.op(mn.substring(0, mn.length() - suffix.length()));
                if (base != null && (base.fmt() == Fmt.AMO || base.fmt() == Fmt.LR)) {
                    op = base;
                    aqrl = suffix.equals(".aqrl") ? 3 : suffix.equals(".aq") ? 2 : 1;
                }
                break;
            }
        }
        if (op == null) throw err(head, "unknown instruction '" + head.text() + "'");
        op = op(op.name(), head);
        Op fop = op;
        switch (op.fmt()) {
            case R -> {
                count(o, 3, head);
                String immForm = IMMEDIATE_FORMS.get(op.name());
                List<Token> last = o.get(2);
                // A lone name is only an immediate if it is an already known symbol; otherwise it is
                // most likely a misspelt register, which gets the clearer diagnostic.
                boolean unknownName = last.size() == 1 && last.getFirst().kind() == Kind.IDENT && !syms.containsKey(last.getFirst().text());
                if (immForm != null && !isReg(last) && !unknownName) {
                    instruction(new Token(Kind.IDENT, immForm, 0, head.col()), rest);
                    return;
                }
                word(enc(op, reg(o.get(0)), reg(o.get(1)), reg(o.get(2))));
            }
            case I -> {
                count(o, 3, head);
                int base = enc(op, reg(o.get(0)), reg(o.get(1)), 0);
                Imm im = imm(o.get(2));
                code(1, (s, at) -> put(s, at, 4, Isa.withImmI(base, imm12(im, s, at, false))));
            }
            case SHIFT, SHIFTW -> {
                count(o, 3, head);
                int base = enc(op, reg(o.get(0)), reg(o.get(1)), 0);
                Imm im = imm(o.get(2));
                int max = op.fmt() == Fmt.SHIFT && xlen == 64 ? 63 : 31;
                code(1, (s, at) -> put(s, at, 4, base | (int) checkedConst(im, 0, max, "shift amount") << 20));
            }
            case LOAD -> {
                count(o, 2, head);
                int rd = reg(o.get(0));
                Mem m = mem(o.get(1));
                if (m != null) memory(op, rd, m, false);
                else pcrelPair(rd, imm(o.get(1)), enc(op, rd, rd, 0), false);
            }
            case STORE -> {
                if (o.size() != 3) count(o, 2, head);
                int rs2 = reg(o.get(0));
                if (o.size() == 3) {
                    int tmp = reg(o.get(2));
                    pcrelPair(tmp, imm(o.get(1)), enc(op, 0, tmp, rs2), true);
                } else memory(op, rs2, memRequired(o.get(1)), true);
            }
            case BRANCH -> {
                count(o, 3, head);
                branch(op, reg(o.get(0)), reg(o.get(1)), imm(o.get(2)));
            }
            case U -> {
                count(o, 2, head);
                int rd = reg(o.get(0));
                Imm im = imm(o.get(1));
                long at = code(1, (s, a) -> put(s, a, 4, Isa.withImmU(enc(fop, rd, 0, 0), upper(fop, im, s, a))));
                if ("pcrel_hi".equals(im.mod)) pcrelHi.put(new SecOff(cur, at), im);
            }
            case JAL -> {
                if (o.size() == 1) jal(1, imm(o.get(0)));
                else {
                    count(o, 2, head);
                    jal(reg(o.get(0)), imm(o.get(1)));
                }
            }
            case JALR -> {
                if (o.size() == 1) {
                    Mem m = mem(o.get(0));
                    if (m != null) jalr(1, m.reg, m.off);
                    else jalr(1, reg(o.get(0)), zero(head));
                } else if (o.size() == 2) {
                    Mem m = mem(o.get(1));
                    if (m != null) jalr(reg(o.get(0)), m.reg, m.off);
                    else jalr(reg(o.get(0)), reg(o.get(1)), zero(head));
                } else {
                    count(o, 3, head);
                    jalr(reg(o.get(0)), reg(o.get(1)), imm(o.get(2)));
                }
            }
            case AMO -> {
                count(o, 3, head);
                word(enc(op, reg(o.get(0)), amoAddress(o.get(2)), reg(o.get(1))) | aqrl << 25);
            }
            case LR -> {
                count(o, 2, head);
                word(enc(op, reg(o.get(0)), amoAddress(o.get(1)), 0) | aqrl << 25);
            }
            case CSR, CSRI -> {
                count(o, 3, head);
                csrOp(op, reg(o.get(0)), csr(o.get(1)), o.get(2));
            }
            case FENCE -> {
                if (o.isEmpty()) word(op.match() | 0xFF << 20);
                else {
                    count(o, 2, head);
                    word(op.match() | fenceSet(o.get(0)) << 24 | fenceSet(o.get(1)) << 20);
                }
            }
            case NONE -> {
                count(o, 0, head);
                word(op.match());
            }
            case SFENCE -> {
                if (o.size() > 2) count(o, 2, head);
                word(enc(op, 0, o.isEmpty() ? 0 : reg(o.get(0)), o.size() < 2 ? 0 : reg(o.get(1))));
            }
        }
    }

    private static Imm zero(Token at) { return new Imm(null, new Num(0), at.col()); }

    private int upper(Op op, Imm im, Sec s, long at) {
        if (im.mod == null) return (int) checkedConst(im, 0, 0xFFFFF, "immediate");
        if (op.name().equals("lui") && im.mod.equals("hi")) {
            Val v = eval(im.e);
            if (v.abs()) return Isa.hi20(v.c);
            if (v.minus != null || v.plus == null) throw new AsmError(im.col, "%hi needs a symbol plus a constant");
            reloc(s, at, Relocs.HI20, v.plus, v.c);
            return 0;
        }
        if (op.name().equals("auipc") && im.mod.equals("pcrel_hi")) {
            Long d = localDelta(im, s, at);
            if (d != null) return Isa.hi20(d);
            reloc(s, at, Relocs.PCREL_HI20, target(im), addend(im));
            return 0;
        }
        throw new AsmError(im.col, "%" + im.mod + " is not allowed with " + op.name());
    }

    private int amoAddress(List<Token> o) {
        Mem m = memRequired(o);
        if (!(m.off.e instanceof Num n) || n.v != 0) throw err(o.getFirst(), "atomic memory operand must be (register) or 0(register)");
        return m.reg;
    }

    private void csrOp(Op op, int rd, int csr, List<Token> src) {
        if (op.fmt() == Fmt.CSR && isReg(src)) {
            word(enc(op, rd, reg(src), 0) | csr << 20);
            return;
        }
        Op iop = op.fmt() == Fmt.CSRI ? op : Isa.op(op.name() + "i");
        Imm im = imm(src);
        code(1, (s, at) -> put(s, at, 4, enc(iop, rd, (int) checkedConst(im, 0, 31, "CSR immediate"), 0) | csr << 20));
    }

    private static int fenceSet(List<Token> o) {
        Token t = o.getFirst();
        if (o.size() == 1 && t.kind() == Kind.NUM && t.value() == 0) return 0;
        if (o.size() != 1 || t.kind() != Kind.IDENT) throw err(t, "expected a fence set such as iorw");
        int bits = 0;
        for (char c : t.text().toCharArray()) {
            int b = "wroi".indexOf(c);
            if (b < 0 || (bits & 1 << b) != 0) throw err(t, "invalid fence set '" + t.text() + "' (use letters i, o, r, w)");
            bits |= 1 << b;
        }
        return bits;
    }

    private boolean pseudo(String mn, List<List<Token>> o, Token head) {
        switch (mn) {
            case "nop" -> {
                count(o, 0, head);
                word(enc(Isa.op("addi"), 0, 0, 0));
            }
            case "li" -> {
                count(o, 2, head);
                int rd = reg(o.get(0));
                Imm im = imm(o.get(1));
                if (im.mod != null) throw new AsmError(im.col, "%" + im.mod + " is not allowed with li");
                long v = constant(im.e, im.col);
                if (xlen == 32) {
                    if (v < Integer.MIN_VALUE || v > 0xFFFFFFFFL) throw new AsmError(im.col, "li immediate " + v + " does not fit in 32 bits");
                    v = (int) v;
                }
                boolean first = true;
                for (Li.Step st : Li.sequence(v, xlen == 64)) {
                    Op op = Isa.op(st.op());
                    if (op.fmt() == Fmt.U) word(Isa.withImmU(enc(op, rd, 0, 0), (int) st.imm()));
                    else word(Isa.withImmI(enc(op, rd, first ? 0 : rd, 0), (int) st.imm()));
                    first = false;
                }
            }
            case "la", "lla" -> {
                count(o, 2, head);
                int rd = reg(o.get(0));
                pcrelPair(rd, imm(o.get(1)), enc(Isa.op("addi"), rd, rd, 0), false);
            }
            case "mv", "not", "sext.w", "seqz" -> {
                count(o, 2, head);
                String base = switch (mn) { case "mv" -> "addi"; case "not" -> "xori"; case "sext.w" -> "addiw"; default -> "sltiu"; };
                int imm = switch (mn) { case "not" -> -1; case "seqz" -> 1; default -> 0; };
                word(Isa.withImmI(enc(op(base, head), reg(o.get(0)), reg(o.get(1)), 0), imm));
            }
            case "neg", "negw", "snez", "sltz", "sgtz" -> {
                count(o, 2, head);
                int rd = reg(o.get(0)), rs = reg(o.get(1));
                word(switch (mn) {
                    case "neg" -> enc(Isa.op("sub"), rd, 0, rs);
                    case "negw" -> enc(op("subw", head), rd, 0, rs);
                    case "snez" -> enc(Isa.op("sltu"), rd, 0, rs);
                    case "sltz" -> enc(Isa.op("slt"), rd, rs, 0);
                    default -> enc(Isa.op("slt"), rd, 0, rs);
                });
            }
            case "beqz", "bnez", "blez", "bgez", "bltz", "bgtz" -> {
                count(o, 2, head);
                int rs = reg(o.get(0));
                Imm t = imm(o.get(1));
                switch (mn) {
                    case "beqz" -> branch(Isa.op("beq"), rs, 0, t);
                    case "bnez" -> branch(Isa.op("bne"), rs, 0, t);
                    case "blez" -> branch(Isa.op("bge"), 0, rs, t);
                    case "bgez" -> branch(Isa.op("bge"), rs, 0, t);
                    case "bltz" -> branch(Isa.op("blt"), rs, 0, t);
                    default -> branch(Isa.op("blt"), 0, rs, t);
                }
            }
            case "bgt", "ble", "bgtu", "bleu" -> {
                count(o, 3, head);
                String base = switch (mn) { case "bgt" -> "blt"; case "ble" -> "bge"; case "bgtu" -> "bltu"; default -> "bgeu"; };
                branch(Isa.op(base), reg(o.get(1)), reg(o.get(0)), imm(o.get(2)));
            }
            case "j" -> {
                count(o, 1, head);
                jal(0, imm(o.get(0)));
            }
            case "jr" -> {
                if (o.size() == 2) jalr(0, reg(o.get(0)), imm(o.get(1)));
                else {
                    count(o, 1, head);
                    Mem m = mem(o.get(0));
                    if (m != null) jalr(0, m.reg, m.off);
                    else jalr(0, reg(o.get(0)), zero(head));
                }
            }
            case "ret" -> {
                count(o, 0, head);
                jalr(0, 1, zero(head));
            }
            case "call", "tail" -> {
                count(o, 1, head);
                if (mn.equals("call")) call(imm(o.get(0)), 1, 1);
                else call(imm(o.get(0)), 0, 6);
            }
            case "csrr" -> {
                count(o, 2, head);
                word(enc(Isa.op("csrrs"), reg(o.get(0)), 0, 0) | csr(o.get(1)) << 20);
            }
            case "csrw", "csrs", "csrc", "csrwi", "csrsi", "csrci" -> {
                count(o, 2, head);
                csrOp(Isa.op("csrr" + mn.substring(3)), 0, csr(o.get(0)), o.get(1));
            }
            case "rdcycle", "rdtime", "rdinstret", "rdcycleh", "rdtimeh", "rdinstreth" -> {
                count(o, 1, head);
                word(enc(Isa.op("csrrs"), reg(o.get(0)), 0, 0) | Isa.csr(mn.substring(2)) << 20);
            }
            case "unimp" -> {
                count(o, 0, head);
                word(0xC0001073);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- directives

    private Sec section(String name, String flags, String type) {
        Sec s = sections.get(name);
        if (s != null) return s;
        String n = name;
        if (n.startsWith(".tdata") || n.startsWith(".tbss")) throw new AsmError(0, "thread-local sections are not supported");
        boolean bssName = n.equals(".bss") || n.startsWith(".bss.") || n.startsWith(".sbss");
        int f = 0;
        if (flags == null) {
            if (n.equals(".text") || n.startsWith(".text.")) f = Section.ALLOC | Section.EXEC;
            else if (n.equals(".rodata") || n.startsWith(".rodata.") || n.startsWith(".srodata")) f = Section.ALLOC;
            else if (bssName || n.equals(".data") || n.startsWith(".data.") || n.startsWith(".sdata")
                    || n.startsWith(".init_array") || n.startsWith(".fini_array") || n.startsWith(".preinit_array")) f = Section.ALLOC | Section.WRITE;
        } else {
            for (char c : flags.toCharArray()) {
                switch (c) {
                    case 'a' -> f |= Section.ALLOC;
                    case 'w' -> f |= Section.WRITE;
                    case 'x' -> f |= Section.EXEC;
                    case 'M', 'S' -> { }
                    case 'G' -> throw new AsmError(0, "section groups are not supported");
                    case 'T' -> throw new AsmError(0, "thread-local sections are not supported");
                    default -> throw new AsmError(0, "unknown section flag '" + c + "'");
                }
            }
        }
        boolean nobits = type != null ? type.equals("nobits") : bssName;
        if (type != null && !Set.of("progbits", "nobits", "note", "init_array", "fini_array", "preinit_array").contains(type))
            throw new AsmError(0, "unsupported section type @" + type);
        s = new Sec(name, f, nobits);
        if ((f & Section.EXEC) != 0) s.align = 4; // instructions are 4-byte aligned, as LLVM does without C
        sections.put(name, s);
        return s;
    }

    private void switchTo(Sec s) {
        if (s != cur) prev = cur;
        cur = s;
    }

    private Sec sectionArgs(List<List<Token>> a, Token head) {
        if (a.isEmpty()) throw err(head, head.text() + " needs a section name");
        List<Token> nameTok = a.getFirst();
        String name = nameTok.size() == 1 && nameTok.getFirst().kind() == Kind.STR ? nameTok.getFirst().text() : text(nameTok);
        String flags = null, type = null;
        if (a.size() > 1) {
            if (a.get(1).size() != 1 || a.get(1).getFirst().kind() != Kind.STR) throw err(a.get(1).getFirst(), "expected a flags string");
            flags = a.get(1).getFirst().text();
        }
        if (a.size() > 2) {
            List<Token> t = a.get(2);
            if (t.size() != 2 || !(t.get(0).is("@") || t.get(0).is("%")) || t.get(1).kind() != Kind.IDENT)
                throw err(t.getFirst(), "expected a section type such as @progbits");
            type = t.get(1).text();
        }
        return section(name, flags, type);
    }

    private void directive(Token head, List<Token> rest) {
        String d = head.text().toLowerCase(Locale.ROOT);
        if (IGNORED.contains(d) || d.startsWith(".cfi_")) return;
        if (d.equals(".macro")) {
            if (rest.isEmpty() || rest.getFirst().kind() != Kind.IDENT) throw err(head, ".macro needs a name");
            List<String> params = new ArrayList<>();
            for (Token t : rest.subList(1, rest.size())) {
                if (t.is(",")) continue;
                if (t.kind() != Kind.IDENT) throw err(t, "unsupported macro parameter syntax '" + t.text() + "'");
                params.add(t.text());
            }
            collecting = new Collect(".macro", params, 0, loc);
            macros.put(rest.getFirst().text(), collecting.macro);
            return;
        }
        if (d.equals(".rept")) {
            collecting = new Collect(".rept", List.of(), 0, loc); // collect the body even if the count is bad
            if (rest.isEmpty()) throw err(head, ".rept needs a count");
            long n = constant(rest);
            if (n < 0 || n > MAX_STATEMENTS) throw err(head, ".rept count " + n + " out of range");
            collecting = new Collect(".rept", List.of(), n, loc);
            return;
        }
        if (d.equals(".endm") || d.equals(".endr")) throw err(head, d + " without matching " + (d.equals(".endm") ? ".macro" : ".rept"));
        List<List<Token>> a = operands(rest);
        switch (d) {
            case ".text", ".data", ".rodata", ".bss" -> switchTo(section(d, null, null));
            case ".section" -> switchTo(sectionArgs(a, head));
            case ".pushsection" -> {
                sectionStack.push(cur);
                switchTo(sectionArgs(a, head));
            }
            case ".popsection" -> {
                if (sectionStack.isEmpty()) throw err(head, ".popsection without .pushsection");
                switchTo(sectionStack.pop());
            }
            case ".previous" -> {
                if (prev != null) switchTo(prev);
            }
            case ".globl", ".global", ".local", ".weak" -> {
                Symbol.Binding b = d.equals(".local") ? Symbol.Binding.LOCAL : d.equals(".weak") ? Symbol.Binding.WEAK : Symbol.Binding.GLOBAL;
                for (List<Token> t : a) {
                    if (t.size() != 1 || t.getFirst().kind() != Kind.IDENT) throw err(t.getFirst(), "expected a symbol name");
                    sym(t.getFirst().text()).binding = b;
                }
            }
            case ".type" -> {
                if (a.size() != 2 || a.get(0).size() != 1 || a.get(0).getFirst().kind() != Kind.IDENT) throw err(head, "expected .type symbol, @function|@object");
                String t = text(a.get(1)).replaceFirst("^[@%]", "").replace("\"", "");
                sym(a.get(0).getFirst().text()).type = switch (t) {
                    case "function", "STT_FUNC" -> Symbol.Type.FUNC;
                    case "object", "STT_OBJECT" -> Symbol.Type.OBJECT;
                    case "notype", "STT_NOTYPE" -> Symbol.Type.NOTYPE;
                    default -> throw err(a.get(1).getFirst(), "unsupported symbol type '" + t + "'");
                };
            }
            case ".size" -> {
                if (a.size() != 2 || a.get(0).size() != 1 || a.get(0).getFirst().kind() != Kind.IDENT) throw err(head, "expected .size symbol, expression");
                Sym s = sym(a.get(0).getFirst().text());
                Expr e = parse(a.get(1));
                int col = a.get(1).getFirst().col();
                pass2.add(new Deferred(loc, () -> s.size = constant(e, col)));
            }
            case ".equ", ".set" -> {
                if (a.size() != 2 || a.get(0).size() != 1 || a.get(0).getFirst().kind() != Kind.IDENT) throw err(head, "expected " + d + " symbol, expression");
                assign(a.get(0).getFirst(), a.get(1));
            }
            case ".option" -> {
                String opt = text(rest);
                switch (opt) {
                    case "rvc", "norvc", "push", "pop", "relax", "norelax", "nopic" -> { }
                    default -> throw err(head, "unsupported .option " + opt);
                }
            }
            case ".align", ".p2align", ".balign" -> {
                if (a.isEmpty() || a.size() > 3) throw err(head, d + " expects 1 to 3 operands");
                long n = constant(a.get(0));
                if (d.equals(".balign")) {
                    if (n < 1 || n > MAX_ALIGN || Long.bitCount(n) != 1) throw err(head, ".balign needs a power of two up to " + MAX_ALIGN);
                } else {
                    if (n < 0 || n > 16) throw err(head, d + " exponent must be in [0, 16]");
                    n = 1L << n;
                }
                Long fill = a.size() > 1 ? constant(a.get(1)) : null;
                long max = a.size() > 2 ? constant(a.get(2)) : Long.MAX_VALUE;
                align(n, fill, max);
            }
            case ".byte" -> data(1, a, head);
            case ".half", ".short", ".2byte" -> data(2, a, head);
            case ".word", ".long", ".4byte" -> data(4, a, head);
            case ".dword", ".quad", ".8byte" -> data(8, a, head);
            case ".ascii", ".asciz", ".string" -> {
                if (a.isEmpty()) throw err(head, d + " needs a string");
                for (List<Token> t : a) {
                    if (t.size() != 1 || t.getFirst().kind() != Kind.STR) throw err(t.getFirst(), "expected a string");
                    byte[] b = t.getFirst().text().getBytes(StandardCharsets.ISO_8859_1);
                    int extra = d.equals(".ascii") ? 0 : 1;
                    long at = reserve(b.length + extra, "data");
                    System.arraycopy(b, 0, cur.data, (int) at, b.length);
                }
            }
            case ".zero", ".space", ".skip" -> {
                if (a.isEmpty() || a.size() > 2 || d.equals(".zero") && a.size() != 1) throw err(head, "expected " + d + " size" + (d.equals(".zero") ? "" : "[, fill]"));
                long n = constant(a.get(0));
                long fill = a.size() > 1 ? constant(a.get(1)) : 0;
                fill(n, 1, fill, head);
            }
            case ".fill" -> {
                if (a.isEmpty() || a.size() > 3) throw err(head, "expected .fill repeat[, size[, value]]");
                long n = constant(a.get(0));
                long size = a.size() > 1 ? constant(a.get(1)) : 1;
                long value = a.size() > 2 ? constant(a.get(2)) : 0;
                if (size < 0 || size > 8) throw err(head, ".fill size must be in [0, 8]");
                fill(n, (int) size, value, head);
            }
            default -> throw err(head, "unknown directive '" + head.text() + "'");
        }
    }

    private void fill(long n, int size, long value, Token head) {
        if (n < 0 || n * size > MAX_SECTION_SIZE) throw err(head, "size " + n + " out of range");
        if (cur.nobits && value == 0) {
            if (cur.size + n * size > MAX_SECTION_SIZE) throw err(head, "section " + cur.name + " exceeds " + MAX_SECTION_SIZE + " bytes");
            cur.size += n * size;
            return;
        }
        long at = reserve(n * size, "data");
        for (long i = 0; i < n; i++) put(cur, at + i * size, size, value);
    }

    private void align(long bytes, Long fill, long max) {
        Sec s = cur;
        s.align = Math.max(s.align, bytes);
        long pad = -s.size & bytes - 1;
        if (pad == 0 || pad > max) return;
        if (s.nobits) {
            s.size += pad;
            return;
        }
        long at = reserve(pad, null);
        if (fill == null && (s.flags & Section.EXEC) != 0) {
            long zeros = pad % 4;
            for (long i = zeros; i < pad; i += 4) put(s, at + i, 4, enc(Isa.op("addi"), 0, 0, 0));
        } else if (fill != null) {
            for (long i = 0; i < pad; i++) put(s, at + i, 1, fill);
        }
    }

    private void data(int size, List<List<Token>> a, Token head) {
        if (a.isEmpty()) throw err(head, head.text() + " needs at least one value");
        List<Expr> exprs = new ArrayList<>();
        for (List<Token> t : a) exprs.add(parse(t));
        Sec s = cur;
        if (s.nobits) {
            // As in GNU as and LLVM, zeros may be "stored" in .bss; anything else is an error.
            long n = (long) size * exprs.size();
            if (s.size + n > MAX_SECTION_SIZE) throw err(head, "section " + s.name + " exceeds " + MAX_SECTION_SIZE + " bytes");
            s.size += n;
            for (int k = 0; k < exprs.size(); k++) {
                Expr e = exprs.get(k);
                int col = a.get(k).getFirst().col();
                pass2.add(new Deferred(loc, () -> {
                    Val v = eval(e);
                    if (!v.abs() || v.c != 0) throw new AsmError(col, "cannot store a non-zero value in NOBITS section " + s.name);
                }));
            }
            return;
        }
        long at = reserve((long) size * exprs.size(), "data");
        for (int k = 0; k < exprs.size(); k++) {
            Expr e = exprs.get(k);
            long off = at + (long) k * size;
            int col = a.get(k).getFirst().col();
            pass2.add(new Deferred(loc, () -> value(s, off, size, e, col)));
        }
    }

    private void value(Sec s, long off, int size, Expr e, int col) {
        Val v = eval(e);
        if (v.abs()) {
            if (size < 8 && (v.c < -(1L << 8 * size - 1) || v.c >= 1L << 8 * size))
                throw new AsmError(col, "value " + v.c + " does not fit in " + size + " byte" + (size == 1 ? "" : "s"));
            put(s, off, size, v.c);
            return;
        }
        if (v.plus == null) throw new AsmError(col, "cannot negate a symbol");
        if (v.minus == null) {
            if (size != 4 && size != 8) throw new AsmError(col, "a symbol reference needs .word or .dword");
            reloc(s, off, size == 4 ? Relocs.R32 : Relocs.R64, v.plus, v.c);
            return;
        }
        int k = Integer.numberOfTrailingZeros(size);
        reloc(s, off, Relocs.ADD8 + k, v.plus, v.c);
        reloc(s, off, Relocs.SUB8 + k, v.minus, 0);
    }

    // ---------------------------------------------------------------- output

    private ObjectFile build() {
        List<Sec> secs = new ArrayList<>(sections.values());
        Map<Sec, Integer> secIndex = new HashMap<>();
        for (int i = 0; i < secs.size(); i++) secIndex.put(secs.get(i), i);
        List<Sym> all = new ArrayList<>(syms.values());
        all.addAll(anonymous);
        List<Symbol> locals = new ArrayList<>(), globals = new ArrayList<>();
        Map<Sym, Integer> symIndex = new HashMap<>();
        List<Sym> localSyms = new ArrayList<>(), globalSyms = new ArrayList<>();
        for (Sym s : all) {
            boolean global = !s.isLocal();
            Symbol out;
            Symbol.Binding binding = global ? s.binding : Symbol.Binding.LOCAL;
            if (s.sec == null && s.constant == null && s.alias == null) {
                if (!s.referenced && !global) continue;
                if (s.name.indexOf(LOCAL_MARK) >= 0) {
                        Loc at = s.ref != null ? s.ref : new Loc(fileName, 0, 0);
                    errors.add(new Diagnostic(at.file, at.line, at.col, "undefined " + display(s.name)));
                    continue;
                }
                if (s.binding == Symbol.Binding.LOCAL) {
                    buildError("undefined local symbol '" + s.name + "'");
                    continue;
                }
                out = new Symbol(s.name, Symbol.UNDEFINED, 0, 0, global ? s.binding : Symbol.Binding.GLOBAL, s.type);
            } else if (s.name.startsWith(".L") && !global && !s.inReloc) {
                continue;
            } else if (s.sec != null) {
                out = new Symbol(s.name, secIndex.get(s.sec), s.off, s.size, binding, s.type);
            } else if (s.constant != null) {
                out = new Symbol(s.name, Symbol.ABSOLUTE, s.constant, s.size, binding, s.type);
            } else {
                Val v;
                try {
                    v = resolve(s, 0);
                } catch (AsmError e) {
                    buildError(e.getMessage());
                    continue;
                }
                if (v.abs()) out = new Symbol(s.name, Symbol.ABSOLUTE, v.c, s.size, binding, s.type);
                else if (v.minus == null && v.plus.sec != null) out = new Symbol(s.name, secIndex.get(v.plus.sec), v.plus.off + v.c, s.size, binding, s.type);
                else if (global) {
                    buildError("cannot export '" + s.name + "': its value is not a constant or an address in this file");
                    continue;
                } else continue;
            }
            if (out.name().indexOf(LOCAL_MARK) >= 0)
                out = new Symbol(out.name().replace(LOCAL_MARK, '$'), out.section(), out.value(), out.size(), out.binding(), out.type());
            (out.binding() == Symbol.Binding.LOCAL ? locals : globals).add(out);
            (out.binding() == Symbol.Binding.LOCAL ? localSyms : globalSyms).add(s);
        }
        List<Symbol> symbols = new ArrayList<>(locals);
        symbols.addAll(globals);
        for (int i = 0; i < localSyms.size(); i++) symIndex.put(localSyms.get(i), i);
        for (int i = 0; i < globalSyms.size(); i++) symIndex.put(globalSyms.get(i), locals.size() + i);
        List<Section> out = new ArrayList<>();
        for (Sec s : secs) {
            List<Relocation> rel = new ArrayList<>();
            for (PendingReloc r : s.relocs) {
                Integer idx = symIndex.get(r.sym);
                if (idx != null) rel.add(new Relocation(r.offset, r.type, idx, r.addend));
            }
            byte[] bytes = s.nobits ? new byte[0] : Arrays.copyOf(s.data, (int) s.size);
            out.add(new Section(s.name, s.flags, s.nobits, s.align, bytes, s.size, rel, s.lines));
        }
        return new ObjectFile(fileName, xlen, 0, out, symbols);
    }
}
