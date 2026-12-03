package io.github.alenewport.silicon.cc;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** A resolved SiliconC type. Immutable except for struct layouts, which are completed once. */
final class Type {
    enum Kind { VOID, BOOL, CHAR, INT, UINT, PTR, ARRAY, STRUCT, FUNC }

    /** A struct type; complete once {@link #define} has run. */
    static final class Struct {
        record Field(String name, Type type, int offset) { }

        final String name;
        final List<Field> fields = new ArrayList<>();
        int size, align = 1;
        boolean complete;
        Pos definedAt;

        Struct(String name) { this.name = name; }

        Field field(String n) {
            for (Field f : fields) if (f.name.equals(n)) return f;
            return null;
        }

        void define(List<String> names, List<Type> types, Pos at) {
            int off = 0;
            for (int k = 0; k < names.size(); k++) {
                Type t = types.get(k);
                off = alignUp(off, t.align());
                fields.add(new Field(names.get(k), t, off));
                off += t.size();
                align = Math.max(align, t.align());
            }
            size = alignUp(Math.max(off, 1), align);
            complete = true;
            definedAt = at;
        }
    }

    static final Type VOID = new Type(Kind.VOID), BOOL = new Type(Kind.BOOL), CHAR = new Type(Kind.CHAR),
            INT = new Type(Kind.INT), UINT = new Type(Kind.UINT);
    static final Type VOID_PTR = ptr(VOID);

    final Kind kind;
    final Type base;          // PTR target, ARRAY element, FUNC return
    final int len;            // ARRAY length (-1 when unknown, e.g. "int a[]" before its initializer)
    final Struct struct;
    final List<Type> params;  // FUNC
    final boolean variadic;   // FUNC
    final boolean isConst, isVolatile;

    private Type(Kind kind, Type base, int len, Struct struct, List<Type> params, boolean variadic, boolean c, boolean v) {
        this.kind = kind; this.base = base; this.len = len; this.struct = struct;
        this.params = params; this.variadic = variadic; this.isConst = c; this.isVolatile = v;
    }

    private Type(Kind k) { this(k, null, 0, null, null, false, false, false); }

    static Type ptr(Type to) { return new Type(Kind.PTR, to, 0, null, null, false, false, false); }

    static Type array(Type elem, int len) { return new Type(Kind.ARRAY, elem, len, null, null, false, false, false); }

    static Type struct(Struct s) { return new Type(Kind.STRUCT, null, 0, s, null, false, false, false); }

    static Type func(Type ret, List<Type> params, boolean variadic) {
        return new Type(Kind.FUNC, ret, 0, null, List.copyOf(params), variadic, false, false);
    }

    Type qualified(boolean c, boolean v) {
        if (c == isConst && v == isVolatile) return this;
        return new Type(kind, base, len, struct, params, variadic, c, v);
    }

    Type unqualified() { return qualified(false, false); }

    boolean isInteger() { return kind == Kind.BOOL || kind == Kind.CHAR || kind == Kind.INT || kind == Kind.UINT; }
    boolean isPointer() { return kind == Kind.PTR; }
    boolean isScalar() { return isInteger() || isPointer(); }
    boolean isArray() { return kind == Kind.ARRAY; }
    boolean isStruct() { return kind == Kind.STRUCT; }
    boolean isFunc() { return kind == Kind.FUNC; }
    boolean isVoid() { return kind == Kind.VOID; }
    boolean isUnsigned() { return kind != Kind.INT; }
    boolean isFuncPtr() { return isPointer() && base.isFunc(); }

    /** True for types with a known size that can be stored in a variable. */
    boolean isComplete() {
        return switch (kind) {
            case VOID, FUNC -> false;
            case STRUCT -> struct.complete;
            case ARRAY -> len >= 0 && base.isComplete();
            default -> true;
        };
    }

    int size() {
        return switch (kind) {
            case BOOL, CHAR -> 1;
            case INT, UINT, PTR -> 4;
            case ARRAY -> Math.max(len, 0) * base.size();
            case STRUCT -> struct.size;
            case VOID, FUNC -> 1;
        };
    }

    int align() {
        return switch (kind) {
            case ARRAY -> base.align();
            case STRUCT -> struct.align;
            default -> size();
        };
    }

    /** Structural equality ignoring top-level qualifiers (qualifiers of pointees do count). */
    static boolean same(Type a, Type b) {
        if (a.kind != b.kind) return false;
        return switch (a.kind) {
            case PTR -> same(a.base, b.base) && a.base.isConst == b.base.isConst && a.base.isVolatile == b.base.isVolatile;
            case ARRAY -> a.len == b.len && same(a.base, b.base);
            case STRUCT -> a.struct == b.struct;
            case FUNC -> {
                if (a.variadic != b.variadic || a.params.size() != b.params.size() || !same(a.base, b.base)) yield false;
                for (int k = 0; k < a.params.size(); k++) if (!same(a.params.get(k), b.params.get(k))) yield false;
                yield true;
            }
            default -> true;
        };
    }

    static int alignUp(int v, int a) { return (v + a - 1) / a * a; }

    @Override public boolean equals(Object o) { return o instanceof Type t && same(this, t) && isConst == t.isConst && isVolatile == t.isVolatile; }

    @Override public int hashCode() { return Objects.hash(kind, len); }

    @Override public String toString() { return render(""); }

    /** Renders C-style, with {@code inner} as the declarator text (used for pointers to functions/arrays). */
    private String render(String inner) {
        String q = (isConst ? "const " : "") + (isVolatile ? "volatile " : "");
        return switch (kind) {
            case VOID, BOOL, CHAR, INT, UINT -> q + kind.name().toLowerCase() + (inner.isEmpty() ? "" : " " + inner);
            case STRUCT -> q + "struct " + struct.name + (inner.isEmpty() ? "" : " " + inner);
            case PTR -> {
                String star = "*" + (isConst ? " const" : "") + (isVolatile ? " volatile" : "") + (isConst || isVolatile ? (inner.isEmpty() ? "" : " ") : "") + inner;
                yield base.render(base.isFunc() || base.isArray() ? "(" + star + ")" : star).replace(" *", "*");
            }
            case ARRAY -> base.render(inner + "[" + (len >= 0 ? len : "") + "]");
            case FUNC -> {
                StringBuilder sb = new StringBuilder(inner).append('(');
                for (int k = 0; k < params.size(); k++) sb.append(k > 0 ? ", " : "").append(params.get(k));
                if (variadic) sb.append(params.isEmpty() ? "..." : ", ...");
                yield base.render(sb.append(')').toString());
            }
        };
    }
}
