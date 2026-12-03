package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.hdl.Ast.*;
import io.github.alenewport.silicon.hdl.Lexer.Kind;
import io.github.alenewport.silicon.hdl.Lexer.Token;
import io.github.alenewport.silicon.logic.Value;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Recursive-descent parser for the Verilog subset described in docs/hdl.md. */
final class Parser {
    /** Bound on expression and statement nesting, so hostile input cannot overflow the stack. */
    static final int MAX_NESTING = 200;

    static final Set<String> GATES = Set.of("and", "or", "nand", "nor", "xor", "xnor", "not", "buf", "bufif0", "bufif1");
    static final Set<String> KEYWORDS = Set.of("module", "endmodule", "macromodule", "input", "output", "inout", "wire", "reg",
            "integer", "signed", "parameter", "localparam", "assign", "always", "initial", "begin", "end", "if", "else", "case",
            "casez", "casex", "endcase", "default", "for", "while", "repeat", "forever", "posedge", "negedge", "or", "and", "nand",
            "nor", "xor", "xnor", "not", "buf", "bufif0", "bufif1", "notif0", "notif1", "wait", "generate", "endgenerate",
            "genvar", "function", "endfunction", "task", "endtask", "fork", "join", "tri", "wand", "wor", "supply0", "supply1",
            "real", "realtime", "time", "event", "disable", "force", "release", "deassign", "specify", "endspecify",
            "primitive", "endprimitive", "table", "endtable", "defparam");

    private static final Map<String, Integer> PREC = Map.ofEntries(
            Map.entry("||", 1), Map.entry("&&", 2), Map.entry("|", 3), Map.entry("^", 4), Map.entry("^~", 4), Map.entry("~^", 4),
            Map.entry("&", 5), Map.entry("==", 6), Map.entry("!=", 6), Map.entry("===", 6), Map.entry("!==", 6),
            Map.entry("<", 7), Map.entry("<=", 7), Map.entry(">", 7), Map.entry(">=", 7),
            Map.entry("<<", 8), Map.entry(">>", 8), Map.entry("<<<", 8), Map.entry(">>>", 8),
            Map.entry("+", 9), Map.entry("-", 9), Map.entry("*", 10), Map.entry("/", 10), Map.entry("%", 10));
    private static final Set<String> UNARY = Set.of("+", "-", "!", "~", "&", "~&", "|", "~|", "^", "~^", "^~");

    private final String file;
    private final List<Token> toks;
    private int p;
    private int depth;

    private Parser(String file, List<Token> toks) {
        this.file = file;
        this.toks = toks;
    }

    /** Parses a source file into its modules, keyed by name in source order. */
    static Map<String, ModuleDecl> parse(String file, String source) {
        Parser ps = new Parser(file, Lexer.lex(file, source));
        Map<String, ModuleDecl> mods = new LinkedHashMap<>();
        while (ps.peek().kind() != Kind.EOF) {
            ModuleDecl m = ps.module();
            if (mods.putIfAbsent(m.name(), m) != null) throw ps.err(m.pos(), "duplicate module '" + m.name() + "'");
        }
        return mods;
    }

    // ---- token helpers ----

    private Token peek() { return toks.get(p); }

    private Token next() {
        Token t = toks.get(p);
        if (t.kind() != Kind.EOF) p++;
        return t;
    }

    private boolean is(String s) { return peek().is(s); }

    private boolean accept(String s) {
        if (!is(s)) return false;
        p++;
        return true;
    }

    private Token expect(String s) {
        if (!is(s)) throw err(peek(), "expected '" + s + "' but found " + describe(peek()));
        return next();
    }

    private static String describe(Token t) {
        return switch (t.kind()) {
            case EOF -> "end of file";
            case STR -> "a string";
            default -> "'" + t.text() + "'";
        };
    }

    private static Pos pos(Token t) { return new Pos(t.line(), t.col()); }

    HdlException err(Token t, String msg) { return new HdlException(file, t.line(), t.col(), msg); }

    HdlException err(Pos at, String msg) { return new HdlException(file, at.line(), at.col(), msg); }

    private String ident(String what) {
        Token t = peek();
        if (t.kind() != Kind.ID || KEYWORDS.contains(t.text())) throw err(t, "expected " + what + " but found " + describe(t));
        p++;
        return t.text();
    }

    private void enter(Token at) {
        if (++depth > MAX_NESTING) throw err(at, "nesting deeper than " + MAX_NESTING + " levels");
    }

    // ---- modules ----

    private ModuleDecl module() {
        Token start = peek();
        if (!accept("module")) throw err(start, "expected 'module' but found " + describe(start));
        String name = ident("module name");
        List<Decl> headerParams = new ArrayList<>();
        if (accept("#")) {
            expect("(");
            Decl type = null;
            do {
                if (accept("parameter") || type == null) type = paramType(peek(), "parameter");
                headerParams.add(paramAssign(type));
            } while (accept(","));
            expect(")");
        }
        List<String> ports = new ArrayList<>();
        List<Item> items = new ArrayList<>();
        boolean ansi = false;
        if (accept("(")) {
            if (!is(")")) {
                if (isDirection()) {
                    ansi = true;
                    ansiPorts(ports, items);
                } else do ports.add(ident("port name")); while (accept(","));
            }
            expect(")");
        }
        expect(";");
        while (!accept("endmodule")) {
            if (peek().kind() == Kind.EOF) throw err(start, "module '" + name + "' has no matching 'endmodule'");
            moduleItem(items, ansi);
        }
        return new ModuleDecl(pos(start), name, List.copyOf(ports), List.copyOf(headerParams), List.copyOf(items));
    }

    private boolean isDirection() { return is("input") || is("output") || is("inout"); }

    private void ansiPorts(List<String> ports, List<Item> items) {
        String dir = null;
        boolean reg = false, signed = false;
        Expr[] range = null;
        do {
            if (isDirection()) {
                dir = next().text();
                reg = accept("reg");
                if (!reg) accept("wire");
                signed = accept("signed");
                range = is("[") ? range() : null;
            }
            Token n = peek();
            String name = ident("port name");
            Expr init = null;
            if (reg && accept("=")) init = expr();
            ports.add(name);
            items.add(new Decl(pos(n), dir, reg, signed, range == null ? null : range[0], range == null ? null : range[1], name, init));
        } while (accept(","));
    }

    private Expr[] range() {
        expect("[");
        Expr msb = expr();
        expect(":");
        Expr lsb = expr();
        expect("]");
        return new Expr[]{msb, lsb};
    }

    private void moduleItem(List<Item> items, boolean ansi) {
        Token t = peek();
        if (t.kind() != Kind.ID) throw err(t, "unexpected " + describe(t) + " in module body");
        String k = t.text();
        switch (k) {
            case "input", "output", "inout" -> {
                if (ansi) throw err(t, "port '" + k + "' declarations belong in the module header of an ANSI-style module");
                next();
                boolean reg = accept("reg");
                if (!reg) accept("wire");
                signals(items, k, reg, false);
            }
            case "wire", "reg" -> {
                next();
                signals(items, k, k.equals("reg"), true);
            }
            case "integer" -> {
                next();
                do {
                    Token n = peek();
                    String name = ident("variable name");
                    Expr init = accept("=") ? expr() : null;
                    items.add(new Decl(pos(n), "integer", true, true, num(t, 31), num(t, 0), name, init));
                } while (accept(","));
                expect(";");
            }
            case "parameter", "localparam" -> {
                next();
                Decl type = paramType(t, k);
                do items.add(paramAssign(type)); while (accept(","));
                expect(";");
            }
            case "assign" -> {
                next();
                Expr delay = optDelay();
                do {
                    Token at = peek();
                    Expr lhs = lvalue();
                    expect("=");
                    items.add(new ContAssign(pos(at), delay, lhs, expr()));
                } while (accept(","));
                expect(";");
            }
            case "always", "initial" -> {
                next();
                items.add(new Proc(pos(t), k.equals("initial"), stmt()));
            }
            case "generate", "genvar" -> throw err(t, "generate blocks are not supported (see docs/hdl.md)");
            case "function", "task" -> throw err(t, k + " declarations are not supported (see docs/hdl.md)");
            default -> {
                if (GATES.contains(k)) gates(items);
                else if (KEYWORDS.contains(k)) throw err(t, "'" + k + "' is not supported in a module body (see docs/hdl.md)");
                else instances(items);
            }
        }
    }

    private static Num num(Token at, long v) { return new Num(pos(at), Value.of(32, v), true); }

    private void signals(List<Item> items, String kind, boolean reg, boolean allowInit) {
        boolean signed = accept("signed");
        Expr[] range = is("[") ? range() : null;
        do {
            Token n = peek();
            String name = ident("signal name");
            if (is("[")) throw err(peek(), "arrays (memories) are not supported");
            Expr init = null;
            if (allowInit && accept("=")) init = expr();
            items.add(new Decl(pos(n), kind, reg, signed, range == null ? null : range[0], range == null ? null : range[1], name, init));
        } while (accept(","));
        expect(";");
    }

    /** Parses the optional type of a parameter list; returns a template Decl carrying it. */
    private Decl paramType(Token at, String kind) {
        if (accept("integer")) return new Decl(pos(at), kind, false, true, num(at, 31), num(at, 0), null, null);
        boolean signed = accept("signed");
        Expr[] r = is("[") ? range() : null;
        return new Decl(pos(at), kind, false, signed, r == null ? null : r[0], r == null ? null : r[1], null, null);
    }

    private Decl paramAssign(Decl type) {
        Token n = peek();
        String name = ident("parameter name");
        expect("=");
        return new Decl(pos(n), type.kind(), false, type.signed(), type.msb(), type.lsb(), name, expr());
    }

    private Expr optDelay() {
        if (!accept("#")) return null;
        if (accept("(")) {
            Expr e = expr();
            if (is(",")) throw err(peek(), "rise/fall/turn-off delay lists are not supported");
            expect(")");
            return e;
        }
        Token t = peek();
        if (t.kind() == Kind.NUM) return primary();
        return new Id(pos(t), ident("delay value"));
    }

    private void gates(List<Item> items) {
        Token t = next();
        if (is("(") && toks.get(p + 1).kind() == Kind.ID && toks.get(p + 1).text().matches("(strong|weak|pull|supply|highz)[01]"))
            throw err(peek(), "drive strengths are not supported");
        Expr delay = optDelay();
        do {
            Token at = peek();
            String name = at.kind() == Kind.ID ? ident("gate instance name") : null;
            if (is("[")) throw err(peek(), "instance arrays are not supported");
            expect("(");
            List<Expr> terms = new ArrayList<>();
            do terms.add(expr()); while (accept(","));
            expect(")");
            items.add(new GateInst(pos(at), t.text(), delay, name, List.copyOf(terms)));
        } while (accept(","));
        expect(";");
    }

    private void instances(List<Item> items) {
        Token t = next();
        List<Conn> params = List.of();
        if (accept("#")) {
            if (accept("(")) {
                params = conns();
                expect(")");
            } else {
                Token v = peek();
                params = List.of(new Conn(pos(v), null, primary()));
            }
        }
        do {
            Token at = peek();
            String name = ident("instance name");
            if (is("[")) throw err(peek(), "instance arrays are not supported");
            expect("(");
            List<Conn> ports = is(")") ? List.of() : conns();
            expect(")");
            items.add(new ModInst(pos(at), t.text(), params, name, ports));
        } while (accept(","));
        expect(";");
    }

    private List<Conn> conns() {
        List<Conn> out = new ArrayList<>();
        boolean named = false, positional = false;
        do {
            Token t = peek();
            if (accept(".")) {
                named = true;
                String name = ident("port name");
                expect("(");
                Expr e = is(")") ? null : expr();
                expect(")");
                out.add(new Conn(pos(t), name, e));
            } else {
                positional = true;
                out.add(new Conn(pos(t), null, is(",") || is(")") ? null : expr()));
            }
            if (named && positional) throw err(t, "cannot mix connections by name and by position");
        } while (accept(","));
        return List.copyOf(out);
    }

    // ---- statements ----

    private Stmt stmtOrNull() {
        Token t = peek();
        if (accept(";")) return new Null(pos(t));
        return stmt();
    }

    private Stmt stmt() {
        Token t = peek();
        enter(t);
        try {
            return stmt0(t);
        } finally {
            depth--;
        }
    }

    private Stmt stmt0(Token t) {
        Pos at = pos(t);
        if (t.kind() == Kind.SYS) {
            next();
            List<Expr> args = new ArrayList<>();
            if (accept("(")) {
                if (!is(")")) do args.add(expr()); while (accept(","));
                expect(")");
            }
            expect(";");
            return new SysTask(at, t.text(), List.copyOf(args));
        }
        if (accept(";")) return new Null(at);
        if (is("#")) {
            Expr d = optDelay();
            return new Delay(at, d, stmtOrNull());
        }
        if (accept("@")) return eventCtl(at);
        if (t.kind() == Kind.ID) {
            switch (t.text()) {
                case "begin" -> {
                    next();
                    if (accept(":")) ident("block name");
                    List<Stmt> body = new ArrayList<>();
                    while (!accept("end")) {
                        if (peek().kind() == Kind.EOF) throw err(t, "'begin' has no matching 'end'");
                        body.add(stmt());
                    }
                    return new Block(at, List.copyOf(body));
                }
                case "if" -> {
                    next();
                    Expr c = paren();
                    Stmt then = stmtOrNull();
                    Stmt otherwise = accept("else") ? stmtOrNull() : null;
                    return new If(at, c, then, otherwise);
                }
                case "case", "casez", "casex" -> {
                    next();
                    return caseStmt(at, t.text());
                }
                case "for" -> {
                    next();
                    expect("(");
                    Assign init = assign(true);
                    expect(";");
                    Expr cond = expr();
                    expect(";");
                    Assign step = assign(true);
                    expect(")");
                    return new For(at, init, cond, step, stmt());
                }
                case "while" -> {
                    next();
                    Expr c = paren();
                    return new While(at, c, stmt());
                }
                case "repeat" -> {
                    next();
                    Expr c = paren();
                    return new Repeat(at, c, stmt());
                }
                case "forever" -> {
                    next();
                    return new Forever(at, stmt());
                }
                case "wait" -> {
                    next();
                    Expr c = paren();
                    return new Wait(at, c, stmtOrNull());
                }
                default -> {
                    if (KEYWORDS.contains(t.text())) throw err(t, "'" + t.text() + "' is not supported in a statement (see docs/hdl.md)");
                }
            }
        }
        if (t.kind() == Kind.ID || is("{")) {
            Assign a = assign(false);
            expect(";");
            return a;
        }
        throw err(t, "expected a statement but found " + describe(t));
    }

    private Expr paren() {
        expect("(");
        Expr e = expr();
        expect(")");
        return e;
    }

    private Assign assign(boolean blockingOnly) {
        Token t = peek();
        Expr lhs = lvalue();
        boolean blocking;
        if (accept("=")) blocking = true;
        else if (!blockingOnly && accept("<=")) blocking = false;
        else throw err(peek(), "expected '=' " + (blockingOnly ? "" : "or '<=' ") + "but found " + describe(peek()));
        if (is("#") || is("@")) throw err(peek(), "intra-assignment timing controls are not supported");
        return new Assign(pos(t), lhs, expr(), blocking);
    }

    private Stmt eventCtl(Pos at) {
        List<Event> events = new ArrayList<>();
        if (!accept("*")) {
            if (accept("(")) {
                if (accept("*")) expect(")");
                else {
                    do {
                        String edge = accept("posedge") ? "posedge" : accept("negedge") ? "negedge" : null;
                        events.add(new Event(edge, expr()));
                    } while (accept("or") || accept(","));
                    expect(")");
                }
            } else {
                Token n = peek();
                events.add(new Event(null, new Id(pos(n), ident("event name"))));
            }
        }
        return new EventCtl(at, List.copyOf(events), stmtOrNull());
    }

    private Stmt caseStmt(Pos at, String kind) {
        Expr e = paren();
        List<CaseItem> items = new ArrayList<>();
        boolean sawDefault = false;
        while (!accept("endcase")) {
            Token t = peek();
            if (t.kind() == Kind.EOF) throw err(at, "'" + kind + "' has no matching 'endcase'");
            List<Expr> labels = new ArrayList<>();
            if (accept("default")) {
                if (sawDefault) throw err(t, "duplicate default arm");
                sawDefault = true;
                accept(":");
            } else {
                do labels.add(expr()); while (accept(","));
                expect(":");
            }
            items.add(new CaseItem(pos(t), List.copyOf(labels), stmtOrNull()));
        }
        return new Case(at, kind, e, List.copyOf(items));
    }

    private Expr lvalue() {
        Token t = peek();
        if (accept("{")) {
            enter(t);
            List<Expr> items = new ArrayList<>();
            do items.add(lvalue()); while (accept(","));
            expect("}");
            depth--;
            return new Concat(pos(t), List.copyOf(items));
        }
        return select(new Id(pos(t), ident("assignment target")));
    }

    // ---- expressions ----

    Expr expr() {
        Token t = peek();
        enter(t);
        try {
            Expr c = binary(1);
            if (!accept("?")) return c;
            Expr a = expr();
            expect(":");
            return new Cond(pos(t), c, a, expr());
        } finally {
            depth--;
        }
    }

    private Expr binary(int minPrec) {
        Expr left = unary();
        int ops = 0;   // a chain a+b+c... nests left-deep, so each operator counts as a level
        try {
            while (true) {
                Token op = peek();
                if (op.kind() != Kind.OP) return left;
                if (op.text().equals("**")) throw err(op, "operator ** is not supported");
                Integer prec = PREC.get(op.text());
                if (prec == null || prec < minPrec) return left;
                next();
                enter(op);
                ops++;
                left = new Binary(pos(op), op.text(), left, binary(prec + 1));
            }
        } finally {
            depth -= ops;
        }
    }

    private Expr unary() {
        Token t = peek();
        if (t.kind() == Kind.OP && UNARY.contains(t.text())) {
            next();
            enter(t);
            try {
                return new Unary(pos(t), t.text(), unary());
            } finally {
                depth--;
            }
        }
        return primary();
    }

    private Expr primary() {
        Token t = next();
        Pos at = pos(t);
        switch (t.kind()) {
            case NUM -> { return new Num(at, t.value(), t.signed()); }
            case STR -> { return new Str(at, t.text()); }
            case SYS -> {
                List<Expr> args = new ArrayList<>();
                if (accept("(")) {
                    if (!is(")")) do args.add(expr()); while (accept(","));
                    expect(")");
                }
                return new SysCall(at, t.text(), List.copyOf(args));
            }
            case ID -> {
                if (KEYWORDS.contains(t.text())) throw err(t, "expected an expression but found '" + t.text() + "'");
                return select(new Id(at, t.text()));
            }
            case EOF -> throw err(t, "expected an expression but found end of file");
            default -> { }
        }
        if (t.is("(")) {
            Expr e = expr();
            expect(")");
            return e;
        }
        if (t.is("{")) {
            Expr first = expr();
            if (accept("{")) {
                List<Expr> items = new ArrayList<>();
                do items.add(expr()); while (accept(","));
                expect("}");
                expect("}");
                return new Repl(at, first, new Concat(at, List.copyOf(items)));
            }
            List<Expr> items = new ArrayList<>(List.of(first));
            while (accept(",")) items.add(expr());
            expect("}");
            return new Concat(at, List.copyOf(items));
        }
        throw err(t, "expected an expression but found " + describe(t));
    }

    private Expr select(Id id) {
        Token t = peek();
        if (!accept("[")) return id;
        Expr a = expr();
        if (is("+:") || is("-:")) throw err(peek(), "indexed part-selects (+: and -:) are not supported");
        if (accept(":")) {
            Expr b = expr();
            expect("]");
            if (is("[")) throw err(peek(), "multi-dimensional selects are not supported");
            return new Range(pos(t), id, a, b);
        }
        expect("]");
        if (is("[")) throw err(peek(), "multi-dimensional selects are not supported");
        return new Index(pos(t), id, a);
    }
}
