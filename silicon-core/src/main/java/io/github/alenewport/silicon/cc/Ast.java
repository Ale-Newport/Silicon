package io.github.alenewport.silicon.cc;

import java.util.List;

/**
 * SiliconC abstract syntax tree. Expressions are annotated in place by {@link Sema} (types, symbols,
 * operation types); Sema never rewrites the tree, so implicit conversions are applied by {@link Lower}.
 */
final class Ast {
    private Ast() { }

    // ---- syntactic types (resolved to Type by Sema) ----

    sealed interface TypeExpr permits Named, PtrTo, ArrayOf, FuncOf { Pos pos(); }

    /** A base type: keyword ("int", ...), {@code struct Tag} (name "struct Tag") or a typedef name. */
    record Named(Pos pos, String name, boolean isConst, boolean isVolatile) implements TypeExpr { }

    record PtrTo(Pos pos, TypeExpr to, boolean isConst, boolean isVolatile) implements TypeExpr { }

    /** {@code len} is null for {@code T[]}. */
    record ArrayOf(Pos pos, TypeExpr elem, Expr len) implements TypeExpr { }

    record FuncOf(Pos pos, TypeExpr ret, List<Param> params, boolean variadic) implements TypeExpr { }

    /** A parameter; name may be null in prototypes and abstract types. */
    record Param(Pos pos, TypeExpr type, String name) { }

    // ---- top-level declarations ----

    sealed interface Decl permits StructDecl, TypedefDecl, VarDecl, FuncDecl, AsmDecl { Pos pos(); }

    record Field(Pos pos, TypeExpr type, String name) { }

    record StructDecl(Pos pos, String name, List<Field> fields) implements Decl { }

    record TypedefDecl(Pos pos, String name, TypeExpr type) implements Decl { }

    /** A global or local variable; {@code init} may be null. */
    record VarDecl(Pos pos, TypeExpr type, String name, Init init, boolean isExtern) implements Decl, Stmt { }

    /** A function prototype (body null) or definition. */
    record FuncDecl(Pos pos, FuncOf type, String name, Block body, boolean isExtern) implements Decl { }

    /** Top-level {@code asm("...");} copied verbatim into the text section. */
    record AsmDecl(Pos pos, String text) implements Decl { }

    // ---- initializers ----

    sealed interface Init permits ExprInit, ListInit { Pos pos(); }

    record ExprInit(Expr expr) implements Init { @Override public Pos pos() { return expr.pos; } }

    record ListInit(Pos pos, List<Init> items) implements Init { }

    // ---- statements ----

    sealed interface Stmt permits VarDecl, Block, ExprStmt, If, While, DoWhile, For, Break, Continue, Return,
            Switch, Case, Asm, Empty { Pos pos(); }

    record Block(Pos pos, List<Stmt> stmts) implements Stmt { }

    record ExprStmt(Pos pos, Expr expr) implements Stmt { }

    record If(Pos pos, Expr cond, Stmt then, Stmt otherwise) implements Stmt { }

    record While(Pos pos, Expr cond, Stmt body) implements Stmt { }

    record DoWhile(Pos pos, Stmt body, Expr cond) implements Stmt { }

    /** {@code init} is a VarDecl block, an ExprStmt or null; cond/step may be null. */
    record For(Pos pos, Stmt init, Expr cond, Expr step, Stmt body) implements Stmt { }

    record Break(Pos pos) implements Stmt { }

    record Continue(Pos pos) implements Stmt { }

    record Return(Pos pos, Expr value) implements Stmt { }

    record Switch(Pos pos, Expr value, Block body) implements Stmt { }

    /** A {@code case value:} label ({@code value} null for {@code default:}); {@code constant} set by Sema. */
    static final class Case implements Stmt {
        final Pos pos;
        final Expr value;
        int constant;

        Case(Pos pos, Expr value) { this.pos = pos; this.value = value; }

        @Override public Pos pos() { return pos; }
    }

    record Asm(Pos pos, String text) implements Stmt { }

    record Empty(Pos pos) implements Stmt { }

    // ---- expressions ----

    abstract static sealed class Expr permits IntLit, StrLit, Ident, Unary, Postfix, Binary, Assign, Cond, Call,
            Index, Member, Cast, SizeofType, SizeofExpr, VaStart {
        final Pos pos;
        Type type;     // set by Sema

        Expr(Pos pos) { this.pos = pos; }
    }

    static final class IntLit extends Expr {
        final long value;
        IntLit(Pos pos, long value, Type t) { super(pos); this.value = value; this.type = t; }
    }

    /** A string literal; {@code bytes} holds one char per byte, without the terminating NUL. */
    static final class StrLit extends Expr {
        final String bytes;
        StrLit(Pos pos, String bytes) { super(pos); this.bytes = bytes; }
    }

    static final class Ident extends Expr {
        final String name;
        Sema.Sym sym;  // resolved by Sema
        Ident(Pos pos, String name) { super(pos); this.name = name; }
    }

    /** Prefix operators: - ~ ! * & ++ -- and unary +. */
    static final class Unary extends Expr {
        final String op;
        Expr e;
        Unary(Pos pos, String op, Expr e) { super(pos); this.op = op; this.e = e; }
    }

    /** Postfix ++ and --. */
    static final class Postfix extends Expr {
        final String op;
        Expr e;
        Postfix(Pos pos, String op, Expr e) { super(pos); this.op = op; this.e = e; }
    }

    static final class Binary extends Expr {
        final String op;
        Expr l, r;
        Type opType;  // the type the operation is computed in (Sema); pointer type for pointer arithmetic
        Binary(Pos pos, String op, Expr l, Expr r) { super(pos); this.op = op; this.l = l; this.r = r; }
    }

    /** Plain ({@code =}) or compound ({@code +=} etc.) assignment. */
    static final class Assign extends Expr {
        final String op;
        Expr l, r;
        Type opType;  // for compound assignment: type of the arithmetic, as for Binary
        Assign(Pos pos, String op, Expr l, Expr r) { super(pos); this.op = op; this.l = l; this.r = r; }
    }

    static final class Cond extends Expr {
        Expr c, a, b;
        Cond(Pos pos, Expr c, Expr a, Expr b) { super(pos); this.c = c; this.a = a; this.b = b; }
    }

    static final class Call extends Expr {
        Expr fn;
        final List<Expr> args;
        Call(Pos pos, Expr fn, List<Expr> args) { super(pos); this.fn = fn; this.args = args; }
    }

    static final class Index extends Expr {
        Expr a, i;
        Index(Pos pos, Expr a, Expr i) { super(pos); this.a = a; this.i = i; }
    }

    static final class Member extends Expr {
        Expr e;
        final String name;
        final boolean arrow;
        Type.Struct.Field field;  // Sema
        Member(Pos pos, Expr e, String name, boolean arrow) { super(pos); this.e = e; this.name = name; this.arrow = arrow; }
    }

    /** Explicit cast; the resolved target type is {@code type}. */
    static final class Cast extends Expr {
        final TypeExpr to;
        Expr e;
        Cast(Pos pos, TypeExpr to, Expr e) { super(pos); this.to = to; this.e = e; }
    }

    static final class SizeofType extends Expr {
        final TypeExpr of;
        Type resolved;  // Sema
        SizeofType(Pos pos, TypeExpr of) { super(pos); this.of = of; }
    }

    static final class SizeofExpr extends Expr {
        Expr e;
        SizeofExpr(Pos pos, Expr e) { super(pos); this.e = e; }
    }

    /** {@code va_start()}: pointer to the first variadic argument word of the current function. */
    static final class VaStart extends Expr {
        VaStart(Pos pos) { super(pos); }
    }
}
