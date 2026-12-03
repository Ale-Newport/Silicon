package io.github.alenewport.silicon.cc;

import io.github.alenewport.silicon.cc.Ast.*;
import io.github.alenewport.silicon.cc.ir.Ir;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Semantic analysis: resolves names and types, checks expressions, statements and initializers,
 * and annotates the AST for {@link Lower}. Reports every error it finds and keeps going.
 */
final class Sema {
    static final int MAX_OBJECT_SIZE = 16 << 20;

    sealed interface Sym permits Var, Func { String name(); Type type(); }

    /** A variable: global, local or parameter. */
    static final class Var implements Sym {
        final String name;
        Type type;
        final Pos pos;
        final boolean global, param;
        boolean isExtern, defined, addressTaken, used;
        Init init;
        Integer constValue;  // compile-time value of a const scalar with a constant initializer

        Var(String name, Type type, Pos pos, boolean global, boolean param) {
            this.name = name; this.type = type; this.pos = pos; this.global = global; this.param = param;
        }

        @Override public String name() { return name; }
        @Override public Type type() { return type; }

        /** True when the variable lives in memory rather than in a virtual register. */
        boolean inMemory() { return global || addressTaken || type.isVolatile || !type.isScalar(); }
    }

    static final class Func implements Sym {
        final String name;
        final Type type;
        final Pos pos;
        FuncDecl def;
        final List<Var> params = new ArrayList<>();

        Func(String name, Type type, Pos pos) { this.name = name; this.type = type; this.pos = pos; }

        @Override public String name() { return name; }
        @Override public Type type() { return type; }
    }

    /** The checked program handed to lowering. */
    record Program(List<Var> globals, List<Func> functions, List<String> asm, Map<VarDecl, Var> locals) { }

    /** An address constant: {@code &sym + offset} or {@code "string" + offset}. */
    record AddrConst(Sym sym, StrLit str, int offset) {
        AddrConst plus(int k) { return new AddrConst(sym, str, offset + k); }
    }

    private final Diagnostics diag;
    private final Map<String, Type.Struct> structs = new HashMap<>();
    private final Map<String, Type> typedefs = new HashMap<>();
    private final Map<String, Sym> globals = new LinkedHashMap<>();
    private final List<Var> globalVars = new ArrayList<>();
    private final List<Func> funcs = new ArrayList<>();
    private final List<String> asm = new ArrayList<>();
    private final Map<VarDecl, Var> locals = new IdentityHashMap<>();
    private final Deque<Map<String, Var>> scopes = new ArrayDeque<>();
    private final List<Var> fnLocals = new ArrayList<>();
    private Func fn;
    private int loops, switches;

    private Sema(Diagnostics diag) { this.diag = diag; }

    static Program analyze(List<Decl> decls, Diagnostics diag) {
        Sema s = new Sema(diag);
        for (Decl d : decls) s.declare(d);
        for (Decl d : decls) s.define(d);
        return new Program(s.globalVars, s.funcs, s.asm, s.locals);
    }

    // ---- types ----

    Type resolve(TypeExpr te) {
        return switch (te) {
            case Named n -> {
                Type t = switch (n.name()) {
                    case "int" -> Type.INT;
                    case "uint" -> Type.UINT;
                    case "char", "byte" -> Type.CHAR;
                    case "bool" -> Type.BOOL;
                    case "void" -> Type.VOID;
                    default -> {
                        if (n.name().startsWith("struct ")) {
                            String tag = n.name().substring(7);
                            yield Type.struct(structs.computeIfAbsent(tag, Type.Struct::new));
                        }
                        Type td = typedefs.get(n.name());
                        if (td == null) {
                            diag.error(n.pos(), "unknown type '" + n.name() + "'");
                            yield Type.INT;
                        }
                        yield td;
                    }
                };
                yield t.qualified(t.isConst || n.isConst(), t.isVolatile || n.isVolatile());
            }
            case PtrTo p -> Type.ptr(resolve(p.to())).qualified(p.isConst(), p.isVolatile());
            case ArrayOf a -> {
                Type elem = resolve(a.elem());
                if (!elem.isComplete()) {
                    diag.error(a.pos(), "array element type '" + elem + "' is incomplete");
                    elem = Type.INT;
                }
                int len = -1;
                if (a.len() != null) {
                    Type lt = rv(a.len());
                    Integer v = lt.isInteger() ? constEval(a.len()) : null;
                    if (v == null) diag.error(a.len().pos, "array length must be an integer constant expression");
                    else if (v <= 0 || (long) v * elem.size() > MAX_OBJECT_SIZE) diag.error(a.len().pos, "invalid array length " + v);
                    else len = v;
                    if (len < 0) len = 1;
                }
                yield Type.array(elem, len);
            }
            case FuncOf f -> {
                Type ret = resolve(f.ret());
                if (ret.isArray() || ret.isFunc() || ret.isStruct()) {
                    diag.error(f.pos(), "functions cannot return " + ret + (ret.isStruct() ? "; return a pointer instead" : ""));
                    ret = Type.INT;
                }
                List<Type> ps = new ArrayList<>();
                for (Param p : f.params()) ps.add(paramType(p));
                yield Type.func(ret.unqualified(), ps, f.variadic());
            }
        };
    }

    private Type paramType(Param p) {
        Type t = resolve(p.type());
        if (t.isArray()) return Type.ptr(t.base);
        if (t.isFunc()) return Type.ptr(t);
        if (t.isStruct()) {
            diag.error(p.pos(), "structs cannot be passed by value; pass a pointer instead");
            return Type.INT;
        }
        if (t.isVoid()) {
            diag.error(p.pos(), "parameter cannot have type void");
            return Type.INT;
        }
        return t;
    }

    static Type decay(Type t) {
        if (t.isArray()) return Type.ptr(t.base);
        if (t.isFunc()) return Type.ptr(t);
        return t.unqualified();
    }

    private static Type promote(Type t) { return t.kind == Type.Kind.UINT ? Type.UINT : Type.INT; }

    private static Type usual(Type a, Type b) { return a.kind == Type.Kind.UINT || b.kind == Type.Kind.UINT ? Type.UINT : Type.INT; }

    /** Maps a binary operator to an IR op, using unsigned variants when {@code opType} is unsigned. */
    static Ir.Op binOp(String op, Type opType) {
        boolean u = opType.isUnsigned();
        return switch (op) {
            case "+" -> Ir.Op.ADD;
            case "-" -> Ir.Op.SUB;
            case "*" -> Ir.Op.MUL;
            case "/" -> u ? Ir.Op.DIVU : Ir.Op.DIV;
            case "%" -> u ? Ir.Op.REMU : Ir.Op.REM;
            case "&" -> Ir.Op.AND;
            case "|" -> Ir.Op.OR;
            case "^" -> Ir.Op.XOR;
            case "<<" -> Ir.Op.SHL;
            case ">>" -> u ? Ir.Op.SHR : Ir.Op.SAR;
            case "==" -> Ir.Op.EQ;
            case "!=" -> Ir.Op.NE;
            case "<" -> u ? Ir.Op.LTU : Ir.Op.LT;
            case "<=" -> u ? Ir.Op.LEU : Ir.Op.LE;
            case ">" -> u ? Ir.Op.GTU : Ir.Op.GT;
            case ">=" -> u ? Ir.Op.GEU : Ir.Op.GE;
            default -> throw new IllegalArgumentException(op);
        };
    }

    /** Narrows a 32-bit value to the representation of {@code t} (char: 0..255, bool: 0/1). */
    static int narrow(int v, Type t) {
        return switch (t.kind) {
            case CHAR -> v & 0xFF;
            case BOOL -> v != 0 ? 1 : 0;
            default -> v;
        };
    }

    // ---- declarations ----

    private void declare(Decl d) {
        switch (d) {
            case StructDecl s -> {
                Type.Struct st = structs.computeIfAbsent(s.name(), Type.Struct::new);
                if (st.complete) {
                    diag.error(s.pos(), "redefinition of struct " + s.name() + " (first defined at " + st.definedAt + ")");
                    return;
                }
                List<String> names = new ArrayList<>();
                List<Type> types = new ArrayList<>();
                for (Field f : s.fields()) {
                    Type t = resolve(f.type());
                    if (!t.isComplete()) {
                        diag.error(f.pos(), "field '" + f.name() + "' has incomplete type '" + t + "'");
                        t = Type.INT;
                    }
                    if (names.contains(f.name())) diag.error(f.pos(), "duplicate field '" + f.name() + "'");
                    names.add(f.name());
                    types.add(t);
                }
                if (names.isEmpty()) diag.error(s.pos(), "struct " + s.name() + " has no fields");
                st.define(names, types, s.pos());
                if (st.size > MAX_OBJECT_SIZE) diag.error(s.pos(), "struct " + s.name() + " is too large");
            }
            case TypedefDecl t -> {
                if (typedefs.containsKey(t.name()) || globals.containsKey(t.name())) diag.error(t.pos(), "redefinition of '" + t.name() + "'");
                else typedefs.put(t.name(), resolve(t.type()));
            }
            case AsmDecl a -> asm.add(a.text());
            case FuncDecl f -> declareFunc(f);
            case VarDecl v -> declareGlobal(v);
        }
    }

    /** Global symbol names that would be read as register names by an assembler. */
    private static boolean isRegisterName(String n) {
        return n.matches("x([0-9]|[12][0-9]|3[01])|zero|ra|sp|gp|tp|fp|t[0-6]|s([0-9]|1[01])|a[0-7]");
    }

    private void checkSymbolName(String name, Pos pos) {
        if (isRegisterName(name)) diag.error(pos, "'" + name + "' is a RISC-V register name and cannot be used as a global symbol");
    }

    private void declareFunc(FuncDecl f) {
        checkSymbolName(f.name(), f.pos());
        Type t = resolve(f.type());
        Sym prev = globals.get(f.name());
        Func fs;
        if (prev instanceof Func pf) {
            if (!Type.same(pf.type, t)) diag.error(f.pos(), "conflicting types for '" + f.name() + "': " + t + " vs " + pf.type + " at " + pf.pos);
            if (f.body() != null && pf.def != null) {
                diag.error(f.pos(), "redefinition of function '" + f.name() + "' (first defined at " + pf.def.pos() + ")");
                return;
            }
            fs = pf;
        } else {
            if (prev != null || typedefs.containsKey(f.name())) {
                diag.error(f.pos(), "'" + f.name() + "' redeclared as a different kind of symbol");
                return;
            }
            fs = new Func(f.name(), t, f.pos());
            globals.put(f.name(), fs);
        }
        if (f.body() != null) {
            fs.def = f;
            funcs.add(fs);
        }
    }

    private void declareGlobal(VarDecl v) {
        checkSymbolName(v.name(), v.pos());
        Type t = resolve(v.type());
        Sym prev = globals.get(v.name());
        if (typedefs.containsKey(v.name()) || prev instanceof Func) {
            diag.error(v.pos(), "'" + v.name() + "' redeclared as a different kind of symbol");
            return;
        }
        Var var = (Var) prev;
        boolean defining = !v.isExtern();
        if (v.isExtern() && v.init() != null) diag.error(v.pos(), "'extern' variable '" + v.name() + "' cannot have an initializer");
        if (var != null) {
            if (!Type.same(var.type, t) && !(var.type.isArray() && t.isArray() && Type.same(var.type.base, t.base) && (var.type.len < 0 || t.len < 0)))
                diag.error(v.pos(), "conflicting types for '" + v.name() + "': " + t + " vs " + var.type);
            if (defining && var.defined) {
                diag.error(v.pos(), "redefinition of '" + v.name() + "' (first defined at " + var.pos + ")");
                return;
            }
            if (defining) var.type = t;
        } else {
            var = new Var(v.name(), t, v.pos(), true, false);
            globals.put(v.name(), var);
            globalVars.add(var);
        }
        if (!defining) {
            var.isExtern = !var.defined;
            return;
        }
        var.defined = true;
        var.isExtern = false;
        var.init = v.init();
        if (t.isVoid() || t.isFunc()) diag.error(v.pos(), "variable '" + v.name() + "' cannot have type " + t);
        // const scalars are evaluated early so later declarations can use them as constants
        if (t.isConst && t.isScalar() && v.init() instanceof ExprInit ei) {
            checkInit(var, t, v.init(), true);
            initChecked.add(var);
            if (t.isInteger()) {
                Integer c = constEval(ei.expr());
                if (c != null) var.constValue = narrow(c, t);
            }
        }
    }

    private final Set<Var> initChecked = new HashSet<>();

    private void define(Decl d) {
        if (d instanceof VarDecl v && globals.get(v.name()) instanceof Var var && var.init == v.init() && var.defined && !initChecked.contains(var)) {
            initChecked.add(var);
            if (v.init() != null) var.type = checkInit(var, var.type, v.init(), true);
            if (!var.type.isComplete() && !var.type.isVoid() && !var.type.isFunc()) {
                diag.error(v.pos(), "variable '" + v.name() + "' has incomplete type '" + var.type + "'");
                var.type = Type.INT;
            }
        } else if (d instanceof FuncDecl f && f.body() != null && globals.get(f.name()) instanceof Func fs && fs.def == f) {
            body(fs);
        }
    }

    // ---- initializers ----

    /** Checks an initializer for type {@code t}; returns the type with an inferred array length. */
    private Type checkInit(Var v, Type t, Init init, boolean global) {
        if (t.isArray()) {
            if (init instanceof ExprInit ei && ei.expr() instanceof StrLit s && t.base.kind == Type.Kind.CHAR) {
                s.type = Type.array(Type.CHAR, s.bytes.length() + 1);
                int n = s.bytes.length() + 1;
                if (t.len < 0) return Type.array(t.base, n);
                if (s.bytes.length() > t.len) diag.error(init.pos(), "string literal too long for array of " + t.len);
                return t;
            }
            if (init instanceof ListInit li) {
                int n = li.items().size();
                if (t.len >= 0 && n > t.len) diag.error(li.pos(), "too many initializers for " + t);
                for (Init item : li.items()) checkInit(v, t.base, item, global);
                return t.len < 0 ? Type.array(t.base, Math.max(n, 1)) : t;
            }
            diag.error(init.pos(), "array '" + v.name + "' must be initialized with a brace list" + (t.base.kind == Type.Kind.CHAR ? " or a string literal" : ""));
            return t.len < 0 ? Type.array(t.base, 1) : t;
        }
        if (t.isStruct()) {
            if (init instanceof ListInit li) {
                List<Type.Struct.Field> fs = t.struct.fields;
                if (li.items().size() > fs.size()) diag.error(li.pos(), "too many initializers for " + t);
                for (int k = 0; k < Math.min(fs.size(), li.items().size()); k++) checkInit(v, fs.get(k).type(), li.items().get(k), global);
                return t;
            }
            Expr e = ((ExprInit) init).expr();
            Type et = rv(e);
            if (global) diag.error(init.pos(), "global struct '" + v.name + "' must be initialized with a brace list");
            else convertCheck(t, e, et, "in initializer");
            return t;
        }
        if (init instanceof ListInit li) {
            diag.error(li.pos(), "scalar '" + v.name + "' cannot be initialized with a brace list");
            return t;
        }
        Expr e = ((ExprInit) init).expr();
        Type et = rv(e);
        convertCheck(t, e, et, "in initializer");
        if (global && constEval(e) == null && addrConst(e) == null)
            diag.error(e.pos, "initializer for global '" + v.name + "' is not a constant");
        return t;
    }

    /** Recognizes link-time address constants for global initializers. */
    static AddrConst addrConst(Expr e) {
        return switch (e) {
            case StrLit s -> new AddrConst(null, s, 0);
            case Cast c when c.type.isPointer() && !c.e.type.isInteger() -> addrConst(c.e);
            case Ident id when (id.sym instanceof Func) || (id.sym instanceof Var v && v.global && v.type.isArray()) -> new AddrConst(id.sym, null, 0);
            case Unary u when u.op.equals("&") -> lvalueConst(u.e);
            case Binary b when (b.op.equals("+") || b.op.equals("-")) && b.opType != null && b.opType.isPointer() && b.l.type != null && !b.l.type.isInteger() -> {
                AddrConst a = addrConst(b.l);
                Integer k = constEval(b.r);
                Type elem = decay(b.l.type).base;
                yield a == null || k == null || !b.r.type.isInteger() ? null : a.plus((b.op.equals("+") ? k : -k) * elemSize(elem));
            }
            default -> null;
        };
    }

    private static AddrConst lvalueConst(Expr e) {
        return switch (e) {
            case Ident id when id.sym instanceof Func || (id.sym instanceof Var v && v.global) -> new AddrConst(id.sym, null, 0);
            case StrLit s -> new AddrConst(null, s, 0);
            case Index ix -> {
                Integer k = constEval(ix.i);
                AddrConst a = ix.a.type.isArray() ? lvalueConst(ix.a) : addrConst(ix.a);
                yield a == null || k == null ? null : a.plus(k * ix.type.size());
            }
            case Member m -> {
                AddrConst a = m.arrow ? addrConst(m.e) : lvalueConst(m.e);
                yield a == null || m.field == null ? null : a.plus(m.field.offset());
            }
            default -> null;
        };
    }

    static int elemSize(Type elem) { return elem.isVoid() || elem.isFunc() ? 1 : elem.size(); }

    // ---- function bodies ----

    private void body(Func f) {
        fn = f;
        fnLocals.clear();
        loops = switches = 0;
        scopes.push(new HashMap<>());
        List<Param> ps = f.def.type().params();
        for (int k = 0; k < ps.size(); k++) {
            Param p = ps.get(k);
            Var v = new Var(p.name() == null ? "" : p.name(), f.type.params.get(k), p.pos(), false, true);
            f.params.add(v);
            if (p.name() == null) diag.error(p.pos(), "parameter " + (k + 1) + " of '" + f.name + "' needs a name");
            else if (scopes.peek().putIfAbsent(p.name(), v) != null) diag.error(p.pos(), "duplicate parameter '" + p.name() + "'");
        }
        for (Stmt s : f.def.body().stmts()) stmt(s);
        scopes.pop();
        if (!f.type.base.isVoid() && completes(f.def.body()))
            diag.error(f.def.body().pos(), "control can reach the end of non-void function '" + f.name + "' without a return");
        for (Var v : fnLocals) if (!v.used) diag.warn(v.pos, "unused variable '" + v.name + "'");
        fn = null;
    }

    private void declareLocal(VarDecl d) {
        if (d.isExtern()) diag.error(d.pos(), "'extern' is not allowed inside a function");
        Type t = resolve(d.type());
        Var v = new Var(d.name(), t, d.pos(), false, false);
        locals.put(d, v);
        if (t.isVoid() || t.isFunc()) {
            diag.error(d.pos(), "variable '" + d.name() + "' cannot have type " + t);
            v.type = Type.INT;
        } else if (d.init() != null) {
            v.type = checkInit(v, t, d.init(), false);
            v.init = d.init();
        }
        if (!v.type.isComplete()) {
            diag.error(d.pos(), "variable '" + d.name() + "' has incomplete type '" + v.type + "'" + (v.type.isArray() ? "; give a length or an initializer" : ""));
            v.type = Type.INT;
        }
        Var prev = scopes.peek().put(d.name(), v);
        if (prev != null) diag.error(d.pos(), "redeclaration of '" + d.name() + "' (previous declaration at " + prev.pos + ")");
        fnLocals.add(v);
    }

    private void stmt(Stmt s) {
        switch (s) {
            case VarDecl d -> declareLocal(d);
            case Block b -> {
                scopes.push(new HashMap<>());
                for (Stmt x : b.stmts()) stmt(x);
                scopes.pop();
            }
            case ExprStmt e -> rv(e.expr());
            case If i -> {
                cond(i.cond());
                stmt(i.then());
                if (i.otherwise() != null) stmt(i.otherwise());
            }
            case While w -> {
                cond(w.cond());
                loop(w.body());
            }
            case DoWhile w -> {
                loop(w.body());
                cond(w.cond());
            }
            case For f -> {
                scopes.push(new HashMap<>());
                if (f.init() instanceof Block b) for (Stmt x : b.stmts()) stmt(x);
                else if (f.init() != null) stmt(f.init());
                if (f.cond() != null) cond(f.cond());
                if (f.step() != null) rv(f.step());
                loop(f.body());
                scopes.pop();
            }
            case Break b -> { if (loops == 0 && switches == 0) diag.error(b.pos(), "'break' outside a loop or switch"); }
            case Continue c -> { if (loops == 0) diag.error(c.pos(), "'continue' outside a loop"); }
            case Return r -> {
                Type ret = fn.type.base;
                if (r.value() == null) {
                    if (!ret.isVoid()) diag.error(r.pos(), "non-void function '" + fn.name + "' must return a value");
                } else {
                    Type t = rv(r.value());
                    if (ret.isVoid()) diag.error(r.pos(), "void function '" + fn.name + "' cannot return a value");
                    else convertCheck(ret, r.value(), t, "in return");
                }
            }
            case Switch sw -> switchStmt(sw);
            case Case c -> diag.error(c.pos(), (c.value == null ? "'default'" : "'case'") + " label must appear directly inside a switch body");
            case Asm _ -> { }
            case Empty _ -> { }
        }
    }

    private void loop(Stmt body) {
        loops++;
        stmt(body);
        loops--;
    }

    private void switchStmt(Switch sw) {
        Type t = rv(sw.value());
        if (!t.isInteger()) diag.error(sw.value().pos, "switch value must be an integer, not " + t);
        Type pt = promote(t);
        Set<Integer> seen = new HashSet<>();
        boolean dflt = false;
        switches++;
        int savedLoops = loops;
        scopes.push(new HashMap<>());
        for (Stmt x : sw.body().stmts()) {
            if (x instanceof Case c) {
                if (c.value == null) {
                    if (dflt) diag.error(c.pos(), "multiple 'default' labels in one switch");
                    dflt = true;
                    continue;
                }
                Type ct = rv(c.value);
                Integer v = ct.isInteger() ? constEval(c.value) : null;
                if (v == null) diag.error(c.value.pos, "case label must be an integer constant expression");
                else {
                    c.constant = narrow(v, pt);
                    if (!seen.add(c.constant)) diag.error(c.pos(), "duplicate case value " + (pt.isUnsigned() ? Integer.toUnsignedString(v) : v));
                }
            } else stmt(x);
        }
        scopes.pop();
        loops = savedLoops;
        switches--;
    }

    private void cond(Expr e) {
        Type t = rv(e);
        if (!t.isScalar()) diag.error(e.pos, "condition must be a scalar (integer or pointer), not " + t);
    }

    // ---- reachability ----

    /** True if execution can fall off the end of {@code s}. */
    static boolean completes(Stmt s) {
        return switch (s) {
            case Return _ -> false;
            case Break _ -> false;
            case Continue _ -> false;
            case Block b -> {
                for (Stmt x : b.stmts()) if (!completes(x)) yield false;
                yield true;
            }
            case If i -> i.otherwise() == null || completes(i.then()) || completes(i.otherwise());
            case While w -> !isTrue(w.cond()) || breaks(w.body());
            case DoWhile w -> !isTrue(w.cond()) || breaks(w.body());
            case For f -> (f.cond() != null && !isTrue(f.cond())) || breaks(f.body());
            case Switch sw -> {
                boolean dflt = false;
                for (Stmt x : sw.body().stmts()) if (x instanceof Case c && c.value == null) dflt = true;
                yield !dflt || breaks(sw.body()) || completes(sw.body());
            }
            default -> true;
        };
    }

    private static boolean isTrue(Expr c) {
        Integer v = c.type != null ? constEval(c) : null;
        return v != null && v != 0;
    }

    /** True if {@code s} contains a break that leaves the enclosing loop or switch. */
    private static boolean breaks(Stmt s) {
        return switch (s) {
            case Break _ -> true;
            case Block b -> b.stmts().stream().anyMatch(Sema::breaks);
            case If i -> breaks(i.then()) || (i.otherwise() != null && breaks(i.otherwise()));
            default -> false;  // nested loops and switches own their breaks
        };
    }

    // ---- expressions ----

    /** Checks {@code e} and returns its rvalue type (arrays and functions decayed, qualifiers dropped). */
    private Type rv(Expr e) {
        expr(e);
        return decay(e.type);
    }

    private void fail(Expr e, String msg) {
        diag.error(e.pos, msg);
        e.type = Type.INT;
    }

    static boolean isLvalue(Expr e) {
        return switch (e) {
            case Ident id -> id.sym instanceof Var;
            case Unary u -> u.op.equals("*");
            case Index _ -> true;
            case Member m -> m.arrow || isLvalue(m.e);
            case StrLit _ -> true;
            default -> false;
        };
    }

    private boolean checkModifiable(Expr e, String what) {
        if (!isLvalue(e) || e instanceof StrLit) { diag.error(e.pos, "cannot " + what + ": expression is not assignable"); return false; }
        if (e.type.isArray()) { diag.error(e.pos, "cannot " + what + ": arrays are not assignable"); return false; }
        if (e.type.isConst) { diag.error(e.pos, "cannot " + what + ": target is const"); return false; }
        return true;
    }

    private static boolean isNullConst(Expr e, Type t) {
        if (!t.isInteger() && !(t.isPointer() && t.base.isVoid())) return false;
        Integer v = constEval(e);
        return v != null && v == 0;
    }

    /** Reports an error unless a value of type {@code from} converts implicitly to {@code to}. */
    private void convertCheck(Type to, Expr e, Type from, String ctx) {
        to = to.unqualified();
        if (to.isInteger() && from.isInteger()) return;
        if (to.kind == Type.Kind.BOOL && from.isPointer()) return;
        if (to.isPointer() && from.isPointer()) {
            Type tb = to.base, fb = from.base;
            if (Type.same(tb, fb) || tb.isVoid() || fb.isVoid()) {
                if ((fb.isConst && !tb.isConst) || (fb.isVolatile && !tb.isVolatile))
                    diag.warn(e.pos, "conversion from " + from + " to " + to + " discards qualifiers " + ctx);
                return;
            }
            diag.error(e.pos, "incompatible pointer types " + ctx + ": cannot convert " + from + " to " + to + " without a cast");
            return;
        }
        if (to.isPointer() && isNullConst(e, from)) return;
        if (to.isStruct() && from.isStruct() && to.struct == from.struct) return;
        if (to.isPointer() && from.isInteger()) diag.error(e.pos, "integer to pointer conversion " + ctx + " requires an explicit cast");
        else if (to.isInteger() && from.isPointer()) diag.error(e.pos, "pointer to integer conversion " + ctx + " requires an explicit cast");
        else diag.error(e.pos, "cannot convert " + from + " to " + to + " " + ctx);
    }

    private Sym lookup(String name) {
        for (Map<String, Var> sc : scopes) {
            Var v = sc.get(name);
            if (v != null) return v;
        }
        return globals.get(name);
    }

    private void expr(Expr e) {
        switch (e) {
            case IntLit _ -> { }
            case StrLit s -> s.type = Type.array(Type.CHAR, s.bytes.length() + 1);
            case Ident id -> {
                Sym s = lookup(id.name);
                if (s == null) { fail(id, "undeclared identifier '" + id.name + "'"); return; }
                id.sym = s;
                id.type = s.type();
                if (s instanceof Var v) v.used = true;
            }
            case VaStart v -> {
                if (fn == null || !fn.type.variadic) diag.error(v.pos, "va_start() used outside a variadic function");
                v.type = Type.ptr(Type.UINT);
            }
            case SizeofType s -> {
                Type t = resolve(s.of);
                s.resolved = t;
                if (!t.isComplete()) diag.error(s.pos, "sizeof applied to incomplete type '" + t + "'");
                s.type = Type.UINT;
            }
            case SizeofExpr s -> {
                expr(s.e);
                if (!s.e.type.isComplete()) diag.error(s.pos, "sizeof applied to incomplete type '" + s.e.type + "'");
                s.type = Type.UINT;
            }
            case Cast c -> {
                Type to = resolve(c.to);
                Type from = rv(c.e);
                c.type = to.unqualified();
                if (to.isVoid()) return;
                if (!to.isScalar()) fail(c, "cannot cast to " + to + "; casts must produce a scalar type or void");
                else if (!from.isScalar()) fail(c, "cannot cast " + from + " to " + to);
            }
            case Unary u -> unary(u);
            case Postfix p -> {
                expr(p.e);
                if (checkModifiable(p.e, "apply " + p.op) && !decay(p.e.type).isScalar()) diag.error(p.pos, "operand of " + p.op + " must be a scalar");
                else if (p.e.type.isPointer()) checkPointerArith(p, p.e.type);
                p.type = decay(p.e.type);
            }
            case Binary b -> binary(b);
            case Assign a -> assign(a);
            case Cond c -> {
                cond(c.c);
                Type ta = rv(c.a), tb = rv(c.b);
                if (ta.isInteger() && tb.isInteger()) c.type = usual(ta, tb);
                else if (ta.isVoid() && tb.isVoid()) c.type = Type.VOID;
                else if (ta.isPointer() && tb.isPointer() && (Type.same(ta.base, tb.base) || ta.base.isVoid() || tb.base.isVoid()))
                    c.type = ta.base.isVoid() ? tb : ta;
                else if (ta.isPointer() && isNullConst(c.b, tb)) c.type = ta;
                else if (tb.isPointer() && isNullConst(c.a, ta)) c.type = tb;
                else fail(c, "incompatible operand types for ?: (" + ta + " and " + tb + ")");
            }
            case Call c -> call(c);
            case Index ix -> {
                Type ta = rv(ix.a), ti = rv(ix.i);
                if (ta.isInteger() && ti.isPointer()) {
                    Expr t = ix.a; ix.a = ix.i; ix.i = t;
                    Type tt = ta; ta = ti; ti = tt;
                }
                if (!ta.isPointer() || !ti.isInteger()) { fail(ix, "subscript needs a pointer or array and an integer index"); return; }
                if (!ta.base.isComplete()) { fail(ix, "cannot index a pointer to incomplete type '" + ta.base + "'"); return; }
                ix.type = ta.base;
            }
            case Member m -> {
                Type st;
                if (m.arrow) {
                    Type pt = rv(m.e);
                    if (!pt.isPointer() || !pt.base.isStruct()) { fail(m, "'->' needs a pointer to a struct, not " + pt); return; }
                    st = pt.base;
                } else {
                    expr(m.e);
                    st = m.e.type;
                    if (!st.isStruct()) { fail(m, "'.' needs a struct, not " + st + (st.isPointer() ? "; use '->'" : "")); return; }
                }
                if (!st.struct.complete) { fail(m, "struct " + st.struct.name + " is incomplete"); return; }
                m.field = st.struct.field(m.name);
                if (m.field == null) { fail(m, "struct " + st.struct.name + " has no field '" + m.name + "'"); return; }
                Type ft = m.field.type();
                m.type = ft.qualified(ft.isConst || st.isConst, ft.isVolatile || st.isVolatile);
            }
        }
    }

    private void checkPointerArith(Expr at, Type ptr) {
        if (ptr.base.isStruct() && !ptr.base.isComplete()) diag.error(at.pos, "arithmetic on a pointer to incomplete type '" + ptr.base + "'");
    }

    private void unary(Unary u) {
        switch (u.op) {
            case "&" -> {
                expr(u.e);
                if (u.e instanceof Ident id && id.sym instanceof Func) { u.type = Type.ptr(u.e.type); return; }
                if (!isLvalue(u.e)) { fail(u, "cannot take the address of this expression"); return; }
                if (u.e instanceof Ident id && id.sym instanceof Var v) v.addressTaken = true;
                u.type = Type.ptr(u.e.type);
            }
            case "*" -> {
                Type t = rv(u.e);
                if (!t.isPointer()) { fail(u, "cannot dereference " + t); return; }
                if (t.base.isVoid()) { fail(u, "cannot dereference a void pointer; cast it first"); return; }
                u.type = t.base;
            }
            case "++", "--" -> {
                expr(u.e);
                if (checkModifiable(u.e, "apply " + u.op) && !decay(u.e.type).isScalar()) diag.error(u.pos, "operand of " + u.op + " must be a scalar");
                else if (u.e.type.isPointer()) checkPointerArith(u, u.e.type);
                u.type = decay(u.e.type);
            }
            case "!" -> {
                Type t = rv(u.e);
                if (!t.isScalar()) { fail(u, "operand of ! must be a scalar, not " + t); return; }
                u.type = Type.INT;
            }
            default -> {  // - + ~
                Type t = rv(u.e);
                if (!t.isInteger()) { fail(u, "operand of unary " + u.op + " must be an integer, not " + t); return; }
                u.type = promote(t);
            }
        }
    }

    private void binary(Binary b) {
        Type l = rv(b.l), r = rv(b.r);
        switch (b.op) {
            case "," -> b.type = r;
            case "&&", "||" -> {
                if (!l.isScalar() || !r.isScalar()) { fail(b, "operands of " + b.op + " must be scalars"); return; }
                b.type = Type.INT;
            }
            case "+" -> {
                if (l.isInteger() && r.isInteger()) b.type = b.opType = usual(l, r);
                else if (l.isPointer() && r.isInteger()) { checkPointerArith(b, l); b.type = b.opType = l; }
                else if (l.isInteger() && r.isPointer()) { checkPointerArith(b, r); b.type = b.opType = r; }
                else fail(b, "invalid operands to + (" + l + " and " + r + ")");
            }
            case "-" -> {
                if (l.isInteger() && r.isInteger()) b.type = b.opType = usual(l, r);
                else if (l.isPointer() && r.isInteger()) { checkPointerArith(b, l); b.type = b.opType = l; }
                else if (l.isPointer() && r.isPointer()) {
                    if (!Type.same(l.base, r.base)) { fail(b, "cannot subtract pointers of different types (" + l + " and " + r + ")"); return; }
                    checkPointerArith(b, l);
                    b.opType = l;
                    b.type = Type.INT;
                } else fail(b, "invalid operands to - (" + l + " and " + r + ")");
            }
            case "*", "/", "%", "&", "|", "^" -> {
                if (!l.isInteger() || !r.isInteger()) { fail(b, "operands of " + b.op + " must be integers (" + l + " and " + r + ")"); return; }
                b.type = b.opType = usual(l, r);
            }
            case "<<", ">>" -> {
                if (!l.isInteger() || !r.isInteger()) { fail(b, "operands of " + b.op + " must be integers (" + l + " and " + r + ")"); return; }
                b.type = b.opType = promote(l);
            }
            default -> {  // comparisons
                b.type = Type.INT;
                if (l.isInteger() && r.isInteger()) b.opType = usual(l, r);
                else if (l.isPointer() && r.isPointer()) {
                    if (!Type.same(l.base, r.base) && !l.base.isVoid() && !r.base.isVoid())
                        diag.error(b.pos, "comparison of distinct pointer types (" + l + " and " + r + ")");
                    b.opType = l;
                } else if (l.isPointer() && isNullConst(b.r, r)) b.opType = l;
                else if (r.isPointer() && isNullConst(b.l, l)) b.opType = r;
                else fail(b, "invalid operands to " + b.op + " (" + l + " and " + r + ")");
            }
        }
    }

    private void assign(Assign a) {
        expr(a.l);
        Type r = rv(a.r);
        Type lt = a.l.type;
        a.type = decay(lt);
        if (!checkModifiable(a.l, "assign")) return;
        if (a.op.equals("=")) {
            if (lt.isFunc()) diag.error(a.pos, "cannot assign to a function");
            else convertCheck(lt, a.r, r, "in assignment");
            return;
        }
        String op = a.op.substring(0, a.op.length() - 1);
        Type l = decay(lt);
        if (l.isPointer() && (op.equals("+") || op.equals("-")) && r.isInteger()) {
            checkPointerArith(a, l);
            a.opType = l;
        } else if (l.isInteger() && r.isInteger()) {
            a.opType = op.equals("<<") || op.equals(">>") ? promote(l) : usual(l, r);
        } else diag.error(a.pos, "invalid operands to " + a.op + " (" + l + " and " + r + ")");
    }

    private void call(Call c) {
        Type ft;
        if (c.fn instanceof Ident id && lookup(id.name) instanceof Func) {
            expr(id);
            ft = id.type;
        } else {
            Type t = rv(c.fn);
            if (!t.isFuncPtr()) {
                for (Expr a : c.args) rv(a);
                fail(c, "called object of type " + t + " is not a function or function pointer");
                return;
            }
            ft = t.base;
        }
        String name = c.fn instanceof Ident id ? "'" + id.name + "'" : "function pointer";
        int n = ft.params.size();
        if (c.args.size() < n || (c.args.size() > n && !ft.variadic))
            diag.error(c.pos, "wrong number of arguments to " + name + ": expected " + (ft.variadic ? "at least " : "") + n + ", got " + c.args.size());
        for (int k = 0; k < c.args.size(); k++) {
            Expr arg = c.args.get(k);
            Type at = rv(arg);
            if (k < n) convertCheck(ft.params.get(k), arg, at, "for argument " + (k + 1) + " of " + name);
            else if (!at.isScalar()) diag.error(arg.pos, "variadic argument " + (k + 1) + " must be a scalar, not " + at);
        }
        c.type = ft.base;
    }

    // ---- constant evaluation ----

    /** Evaluates an integer constant expression of a checked tree, or returns null. */
    static Integer constEval(Expr e) {
        return switch (e) {
            case IntLit l -> (int) l.value;
            case Ident id -> id.sym instanceof Var v ? v.constValue : null;
            case SizeofType s -> s.resolved == null ? null : s.resolved.size();
            case SizeofExpr s -> s.e.type == null ? null : s.e.type.size();
            case Cast c -> {
                if (c.e.type == null || !c.e.type.isInteger() || !c.type.isScalar()) yield null;
                Integer v = constEval(c.e);
                yield v == null ? null : narrow(v, c.type);
            }
            case Unary u -> {
                if (!u.op.equals("-") && !u.op.equals("~") && !u.op.equals("!") && !u.op.equals("+")) yield null;
                Integer v = constEval(u.e);
                if (v == null) yield null;
                yield switch (u.op) {
                    case "-" -> -v;
                    case "~" -> ~v;
                    case "!" -> v == 0 ? 1 : 0;
                    default -> v;
                };
            }
            case Binary b -> {
                Integer l = constEval(b.l);
                if (l == null) yield null;
                if (b.op.equals("&&") && l == 0) yield 0;
                if (b.op.equals("||") && l != 0) yield 1;
                Integer r = constEval(b.r);
                if (r == null || b.op.equals(",")) yield null;
                if (b.op.equals("&&") || b.op.equals("||")) yield r != 0 ? 1 : 0;
                if (b.opType == null || !b.opType.isInteger()) yield null;
                yield binOp(b.op, b.opType).eval(l, r);
            }
            case Cond c -> {
                Integer v = constEval(c.c);
                if (v == null || c.type == null || !c.type.isInteger()) yield null;
                yield constEval(v != 0 ? c.a : c.b);
            }
            default -> null;
        };
    }
}
