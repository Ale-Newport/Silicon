package io.github.alenewport.silicon.cc;

import io.github.alenewport.silicon.cc.Ast.*;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Recursive-descent parser for SiliconC. On a syntax error it reports a diagnostic, skips to the
 * next statement or declaration boundary and continues, so several errors are reported per run.
 */
final class Parser {
    static final int MAX_DEPTH = 200;

    /** Internal unwinding signal after a syntax error has been reported. */
    private static final class ParseError extends RuntimeException {
        ParseError() { super(null, null, false, false); }
    }

    private static final Named HOLE = new Named(new Pos("", 0, 0), "<hole>", false, false);
    private static final Set<String> BASE_TYPES = Set.of("int", "uint", "char", "byte", "bool", "void");
    private static final Map<String, Integer> PREC = Map.ofEntries(
            Map.entry("||", 1), Map.entry("&&", 2), Map.entry("|", 3), Map.entry("^", 4), Map.entry("&", 5),
            Map.entry("==", 6), Map.entry("!=", 6), Map.entry("<", 7), Map.entry(">", 7), Map.entry("<=", 7),
            Map.entry(">=", 7), Map.entry("<<", 8), Map.entry(">>", 8), Map.entry("+", 9), Map.entry("-", 9),
            Map.entry("*", 10), Map.entry("/", 10), Map.entry("%", 10));
    private static final Set<String> ASSIGN_OPS = Set.of("=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=");

    private final List<Token> toks;
    private final Diagnostics diag;
    private final Set<String> typedefs;
    private int p, depth;

    private Parser(List<Token> toks, Diagnostics diag, Set<String> typedefs) {
        this.toks = toks;
        this.diag = diag;
        this.typedefs = typedefs;
    }

    /** Parses the given sources as one program (typedef names are shared across files in order). */
    static List<Decl> parse(List<Source> sources, Diagnostics diag) {
        List<Decl> out = new ArrayList<>();
        Set<String> typedefs = new HashSet<>();
        for (Source s : sources) new Parser(Lexer.lex(s, diag), diag, typedefs).unit(out);
        return out;
    }

    // ---- token helpers ----

    private Token cur() { return toks.get(p); }

    private Token peekTok(int k) { return toks.get(Math.min(p + k, toks.size() - 1)); }

    private Token next() {
        Token t = toks.get(p);
        if (p < toks.size() - 1) p++;
        return t;
    }

    private boolean at(String s) { return cur().is(s); }

    private boolean accept(String s) {
        if (!at(s)) return false;
        next();
        return true;
    }

    private Token expect(String s) {
        if (!at(s)) throw error(cur().pos(), "expected '" + s + "' but found " + cur().describe());
        return next();
    }

    private String expectIdent(String what) {
        if (cur().kind() != Token.Kind.IDENT) throw error(cur().pos(), "expected " + what + " but found " + cur().describe());
        return next().text();
    }

    private ParseError error(Pos pos, String msg) {
        diag.error(pos, msg);
        return new ParseError();
    }

    private void enter() {
        if (++depth > MAX_DEPTH) throw error(cur().pos(), "nesting too deep (limit " + MAX_DEPTH + ")");
    }

    private void leave() { depth--; }

    /** Skips to just after the next ';' or to the next '}' at the current nesting level. */
    private void synchronize(boolean topLevel) {
        int start = p, braces = 0;
        while (cur().kind() != Token.Kind.EOF) {
            if (at("{")) braces++;
            else if (at("}")) {
                if (braces == 0) {
                    if (topLevel || p == start) next();
                    return;
                }
                if (--braces == 0) { next(); return; }
            } else if (at(";") && braces == 0) { next(); return; }
            next();
        }
    }

    private boolean isTypeStart(Token t) {
        if (t.kind() == Token.Kind.KEYWORD) return BASE_TYPES.contains(t.text()) || t.text().equals("struct") || t.text().equals("const") || t.text().equals("volatile");
        return t.kind() == Token.Kind.IDENT && typedefs.contains(t.text());
    }

    // ---- declarations ----

    private void unit(List<Decl> out) {
        while (cur().kind() != Token.Kind.EOF) {
            depth = 0;
            try {
                topDecl(out);
            } catch (ParseError e) {
                synchronize(true);
            }
        }
    }

    private void topDecl(List<Decl> out) {
        Pos pos = cur().pos();
        if (at(";")) { next(); return; }
        if (at("struct") && peekTok(1).kind() == Token.Kind.IDENT && peekTok(2).is("{")) { out.add(structDecl()); return; }
        if (accept("typedef")) {
            TypeExpr base = declSpec();
            Declarator d = declarator(base, false);
            expect(";");
            typedefs.add(d.name);
            out.add(new TypedefDecl(d.pos, d.name, d.type));
            return;
        }
        if (accept("asm")) {
            out.add(new AsmDecl(pos, asmBody()));
            return;
        }
        boolean ext = accept("extern");
        if (!isTypeStart(cur())) throw error(cur().pos(), "expected a declaration but found " + cur().describe());
        TypeExpr base = declSpec();
        Declarator d = declarator(base, false);
        if (d.type instanceof FuncOf f) {
            if (at("{")) {
                if (ext) diag.error(pos, "'extern' function '" + d.name + "' cannot have a body");
                out.add(new FuncDecl(d.pos, f, d.name, block(), ext));
                return;
            }
            out.add(new FuncDecl(d.pos, f, d.name, null, ext));
        } else {
            out.add(new VarDecl(d.pos, d.type, d.name, accept("=") ? initializer() : null, ext));
        }
        while (accept(",")) {
            d = declarator(base, false);
            if (d.type instanceof FuncOf f) out.add(new FuncDecl(d.pos, f, d.name, null, ext));
            else out.add(new VarDecl(d.pos, d.type, d.name, accept("=") ? initializer() : null, ext));
        }
        expect(";");
    }

    private StructDecl structDecl() {
        Pos pos = expect("struct").pos();
        String name = expectIdent("struct name");
        expect("{");
        List<Field> fields = new ArrayList<>();
        while (!at("}") && cur().kind() != Token.Kind.EOF) {
            if (!isTypeStart(cur())) throw error(cur().pos(), "expected a field declaration but found " + cur().describe());
            TypeExpr base = declSpec();
            do {
                Declarator d = declarator(base, false);
                fields.add(new Field(d.pos, d.type, d.name));
            } while (accept(","));
            expect(";");
        }
        expect("}");
        expect(";");
        return new StructDecl(pos, name, fields);
    }

    private String asmBody() {
        expect("(");
        if (cur().kind() != Token.Kind.STRING) throw error(cur().pos(), "asm expects a string literal");
        StringBuilder sb = new StringBuilder();
        while (cur().kind() == Token.Kind.STRING) sb.append(next().text());
        expect(")");
        expect(";");
        return sb.toString();
    }

    /** Qualifiers and a base type: {@code const volatile int}, {@code struct S}, a typedef name. */
    private TypeExpr declSpec() {
        Pos pos = cur().pos();
        boolean c = false, v = false;
        String name = null;
        while (true) {
            Token t = cur();
            if (t.is("const")) { next(); c = true; }
            else if (t.is("volatile")) { next(); v = true; }
            else if (name == null && t.is("struct")) { next(); name = "struct " + expectIdent("struct name"); }
            else if (name == null && t.kind() == Token.Kind.KEYWORD && BASE_TYPES.contains(t.text())) { next(); name = t.text(); }
            else if (name == null && t.kind() == Token.Kind.IDENT && typedefs.contains(t.text())) { next(); name = t.text(); }
            else break;
        }
        if (name == null) throw error(cur().pos(), "expected a type but found " + cur().describe());
        return new Named(pos, name, c, v);
    }

    private record Declarator(Pos pos, String name, TypeExpr type) { }

    /** Parses a (possibly abstract) C declarator around {@code base}. */
    private Declarator declarator(TypeExpr base, boolean allowAbstract) {
        enter();
        try {
            while (at("*")) {
                Pos pos = next().pos();
                boolean c = false, v = false;
                while (true) {
                    if (accept("const")) c = true;
                    else if (accept("volatile")) v = true;
                    else break;
                }
                base = new PtrTo(pos, base, c, v);
            }
            Declarator inner = null;
            String name = null;
            Pos pos = cur().pos();
            if (at("(") && (peekTok(1).is("*") || peekTok(1).is("(") || peekTok(1).is("[")
                    || (peekTok(1).kind() == Token.Kind.IDENT && !typedefs.contains(peekTok(1).text())))) {
                next();
                inner = declarator(HOLE, allowAbstract);
                expect(")");
            } else if (cur().kind() == Token.Kind.IDENT) {
                name = next().text();
            } else if (!allowAbstract) {
                throw error(cur().pos(), "expected a name but found " + cur().describe());
            }
            List<Object> suffixes = new ArrayList<>();
            while (true) {
                if (at("[")) {
                    Pos sp = next().pos();
                    Expr len = at("]") ? null : expr();
                    expect("]");
                    suffixes.add(new ArrayOf(sp, HOLE, len));
                } else if (at("(")) {
                    Pos sp = next().pos();
                    suffixes.add(params(sp));
                } else break;
            }
            TypeExpr t = base;
            for (int k = suffixes.size() - 1; k >= 0; k--) {
                Object s = suffixes.get(k);
                t = s instanceof ArrayOf a ? new ArrayOf(a.pos(), t, a.len()) : substitute((FuncOf) s, t);
            }
            if (inner != null) return new Declarator(inner.pos, inner.name, substitute(inner.type, t));
            return new Declarator(pos, name, t);
        } finally {
            leave();
        }
    }

    private static TypeExpr substitute(TypeExpr in, TypeExpr with) {
        return switch (in) {
            case Named n -> n == HOLE ? with : n;
            case PtrTo pt -> new PtrTo(pt.pos(), substitute(pt.to(), with), pt.isConst(), pt.isVolatile());
            case ArrayOf a -> new ArrayOf(a.pos(), substitute(a.elem(), with), a.len());
            case FuncOf f -> new FuncOf(f.pos(), substitute(f.ret(), with), f.params(), f.variadic());
        };
    }

    private FuncOf params(Pos pos) {
        List<Param> ps = new ArrayList<>();
        boolean variadic = false;
        if (at("void") && peekTok(1).is(")")) next();
        else if (!at(")")) {
            do {
                if (accept("...")) { variadic = true; break; }
                Pos pp = cur().pos();
                if (!isTypeStart(cur())) throw error(pp, "expected a parameter type but found " + cur().describe());
                Declarator d = declarator(declSpec(), true);
                ps.add(new Param(pp, d.type, d.name));
            } while (accept(","));
        }
        expect(")");
        return new FuncOf(pos, HOLE, ps, variadic);
    }

    private TypeExpr typeName() {
        TypeExpr base = declSpec();
        Declarator d = declarator(base, true);
        if (d.name != null) diag.error(d.pos, "unexpected name '" + d.name + "' in type");
        return d.type;
    }

    private Init initializer() {
        enter();
        try {
            if (at("{")) {
                Pos pos = next().pos();
                List<Init> items = new ArrayList<>();
                while (!at("}")) {
                    items.add(initializer());
                    if (!accept(",")) break;
                }
                expect("}");
                return new ListInit(pos, items);
            }
            return new ExprInit(assign());
        } finally {
            leave();
        }
    }

    // ---- statements ----

    private Block block() {
        Pos pos = expect("{").pos();
        List<Stmt> stmts = new ArrayList<>();
        while (!at("}") && cur().kind() != Token.Kind.EOF) {
            int before = p, d = depth;
            try {
                statementInto(stmts);
            } catch (ParseError e) {
                depth = d;
                synchronize(false);
                if (p == before) next();
            }
        }
        expect("}");
        return new Block(pos, stmts);
    }

    /** Parses one statement; declarations may expand to several VarDecls. */
    private void statementInto(List<Stmt> out) {
        if (isTypeStart(cur()) && !(cur().kind() == Token.Kind.IDENT && peekTok(1).is(":"))) {
            localDecls(out);
            expect(";");
        } else out.add(statement());
    }

    private void localDecls(List<Stmt> out) {
        if (at("struct") && peekTok(2).is("{")) throw error(cur().pos(), "struct definitions are only allowed at top level");
        TypeExpr base = declSpec();
        do {
            Declarator d = declarator(base, false);
            if (d.type instanceof FuncOf) throw error(d.pos, "functions cannot be declared inside a function");
            out.add(new VarDecl(d.pos, d.type, d.name, accept("=") ? initializer() : null, false));
        } while (accept(","));
    }

    private Stmt statement() {
        enter();
        try {
            Token t = cur();
            Pos pos = t.pos();
            if (t.kind() == Token.Kind.KEYWORD) {
                switch (t.text()) {
                    case "if" -> {
                        next();
                        expect("(");
                        Expr c = expr();
                        expect(")");
                        Stmt then = substatement();
                        return new If(pos, c, then, accept("else") ? substatement() : null);
                    }
                    case "while" -> {
                        next();
                        expect("(");
                        Expr c = expr();
                        expect(")");
                        return new While(pos, c, substatement());
                    }
                    case "do" -> {
                        next();
                        Stmt body = substatement();
                        expect("while");
                        expect("(");
                        Expr c = expr();
                        expect(")");
                        expect(";");
                        return new DoWhile(pos, body, c);
                    }
                    case "for" -> {
                        next();
                        expect("(");
                        Stmt init = null;
                        if (isTypeStart(cur())) {
                            List<Stmt> ds = new ArrayList<>();
                            localDecls(ds);
                            init = new Block(pos, ds);
                        } else if (!at(";")) init = new ExprStmt(cur().pos(), expr());
                        expect(";");
                        Expr c = at(";") ? null : expr();
                        expect(";");
                        Expr step = at(")") ? null : expr();
                        expect(")");
                        return new For(pos, init, c, step, substatement());
                    }
                    case "break" -> { next(); expect(";"); return new Break(pos); }
                    case "continue" -> { next(); expect(";"); return new Continue(pos); }
                    case "return" -> {
                        next();
                        Expr v = at(";") ? null : expr();
                        expect(";");
                        return new Return(pos, v);
                    }
                    case "switch" -> {
                        next();
                        expect("(");
                        Expr v = expr();
                        expect(")");
                        if (!at("{")) throw error(cur().pos(), "expected '{' after switch (...)");
                        return new Switch(pos, v, block());
                    }
                    case "case" -> {
                        next();
                        Expr v = cond();
                        expect(":");
                        return new Case(pos, v);
                    }
                    case "default" -> {
                        next();
                        expect(":");
                        return new Case(pos, null);
                    }
                    case "asm" -> {
                        next();
                        accept("volatile");
                        return new Asm(pos, asmBody());
                    }
                    case "else" -> throw error(pos, "'else' without a matching 'if'");
                    default -> { }
                }
            }
            if (at("{")) return block();
            if (accept(";")) return new Empty(pos);
            Expr e = expr();
            expect(";");
            return new ExprStmt(pos, e);
        } finally {
            leave();
        }
    }

    /** The body of if/while/for: declarations are not allowed bare. */
    private Stmt substatement() {
        if (isTypeStart(cur())) throw error(cur().pos(), "a declaration is not allowed here; wrap it in { }");
        return statement();
    }

    // ---- expressions ----

    private Expr expr() {
        Expr e = assign();
        while (at(",")) {
            Pos pos = next().pos();
            e = new Binary(pos, ",", e, assign());
        }
        return e;
    }

    private Expr assign() {
        Expr l = cond();
        if (cur().kind() == Token.Kind.PUNCT && ASSIGN_OPS.contains(cur().text())) {
            Token op = next();
            enter();
            try {
                return new Assign(op.pos(), op.text(), l, assign());
            } finally {
                leave();
            }
        }
        return l;
    }

    private Expr cond() {
        Expr c = binary(1);
        if (!at("?")) return c;
        Pos pos = next().pos();
        enter();
        try {
            Expr a = expr();
            expect(":");
            return new Cond(pos, c, a, cond());
        } finally {
            leave();
        }
    }

    private Expr binary(int minPrec) {
        Expr l = unary();
        int chain = 0; // each operator nests the tree one level deeper
        try {
            while (true) {
                Token t = cur();
                Integer prec = t.kind() == Token.Kind.PUNCT ? PREC.get(t.text()) : null;
                if (prec == null || prec < minPrec) return l;
                next();
                chain++;
                enter();
                l = new Binary(t.pos(), t.text(), l, binary(prec + 1));
            }
        } finally {
            depth -= chain;
        }
    }

    private Expr unary() {
        enter();
        try {
            Token t = cur();
            Pos pos = t.pos();
            if (t.kind() == Token.Kind.PUNCT) {
                switch (t.text()) {
                    case "-", "+", "!", "~", "*", "&", "++", "--" -> {
                        next();
                        return new Unary(pos, t.text(), unary());
                    }
                    case "(" -> {
                        if (isTypeStart(peekTok(1))) {
                            next();
                            TypeExpr ty = typeName();
                            expect(")");
                            return new Cast(pos, ty, unary());
                        }
                    }
                    default -> { }
                }
            }
            if (t.is("sizeof")) {
                next();
                if (at("(") && isTypeStart(peekTok(1))) {
                    next();
                    TypeExpr ty = typeName();
                    expect(")");
                    return new SizeofType(pos, ty);
                }
                return new SizeofExpr(pos, unary());
            }
            return postfix(primary());
        } finally {
            leave();
        }
    }

    private Expr postfix(Expr e) {
        int chain = 0; // like binary operators, each postfix operator nests the tree one level deeper
        try {
            while (true) {
                Token t = cur();
                if (t.is("[")) {
                    next();
                    Expr i = expr();
                    expect("]");
                    e = new Index(t.pos(), e, i);
                } else if (t.is("(")) {
                    next();
                    List<Expr> args = new ArrayList<>();
                    if (!at(")")) {
                        do args.add(assign()); while (accept(","));
                    }
                    expect(")");
                    e = new Call(t.pos(), e, args);
                } else if (t.is(".") || t.is("->")) {
                    next();
                    e = new Member(t.pos(), e, expectIdent("field name"), t.is("->"));
                } else if (t.is("++") || t.is("--")) {
                    next();
                    e = new Postfix(t.pos(), t.text(), e);
                } else return e;
                chain++;
                enter();
            }
        } finally {
            depth -= chain;
        }
    }

    private Expr primary() {
        Token t = cur();
        Pos pos = t.pos();
        switch (t.kind()) {
            case INT -> {
                next();
                return new IntLit(pos, t.value(), t.unsigned() ? Type.UINT : Type.INT);
            }
            case CHAR -> {
                next();
                return new IntLit(pos, t.value(), Type.CHAR);
            }
            case STRING -> {
                StringBuilder sb = new StringBuilder();
                while (cur().kind() == Token.Kind.STRING) sb.append(next().text());
                return new StrLit(pos, sb.toString());
            }
            case IDENT -> {
                next();
                if (t.text().equals("va_start") && at("(") && peekTok(1).is(")")) {
                    next();
                    next();
                    return new VaStart(pos);
                }
                return new Ident(pos, t.text());
            }
            default -> { }
        }
        if (accept("true")) return new IntLit(pos, 1, Type.BOOL);
        if (accept("false")) return new IntLit(pos, 0, Type.BOOL);
        if (accept("null")) return new IntLit(pos, 0, Type.VOID_PTR);
        if (accept("(")) {
            Expr e = expr();
            expect(")");
            return e;
        }
        throw error(pos, "expected an expression but found " + t.describe());
    }
}
