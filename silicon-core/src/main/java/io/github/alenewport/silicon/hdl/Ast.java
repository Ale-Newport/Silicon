package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.logic.Value;
import java.util.List;

/** Immutable syntax tree of the supported Verilog subset (see docs/hdl.md). */
final class Ast {
    private Ast() { }

    record Pos(int line, int col) { }

    sealed interface Expr permits Num, Str, Id, Index, Range, Unary, Binary, Cond, Concat, Repl, SysCall {
        Pos pos();
    }

    record Num(Pos pos, Value value, boolean signed) implements Expr { }
    record Str(Pos pos, String text) implements Expr { }
    record Id(Pos pos, String name) implements Expr { }
    record Index(Pos pos, Id base, Expr index) implements Expr { }
    record Range(Pos pos, Id base, Expr msb, Expr lsb) implements Expr { }
    record Unary(Pos pos, String op, Expr operand) implements Expr { }
    record Binary(Pos pos, String op, Expr left, Expr right) implements Expr { }
    record Cond(Pos pos, Expr cond, Expr then, Expr otherwise) implements Expr { }
    record Concat(Pos pos, List<Expr> items) implements Expr { }
    record Repl(Pos pos, Expr count, Concat body) implements Expr { }
    record SysCall(Pos pos, String name, List<Expr> args) implements Expr { }

    sealed interface Stmt permits Block, Assign, If, Case, For, While, Repeat, Forever, Delay, EventCtl, Wait, SysTask, Null {
        Pos pos();
    }

    record Block(Pos pos, List<Stmt> body) implements Stmt { }
    record Assign(Pos pos, Expr lhs, Expr rhs, boolean blocking) implements Stmt { }
    record If(Pos pos, Expr cond, Stmt then, Stmt otherwise) implements Stmt { }
    /** A case arm; an empty label list is the default arm. */
    record CaseItem(Pos pos, List<Expr> labels, Stmt body) { }
    record Case(Pos pos, String kind, Expr expr, List<CaseItem> items) implements Stmt { }
    record For(Pos pos, Assign init, Expr cond, Assign step, Stmt body) implements Stmt { }
    record While(Pos pos, Expr cond, Stmt body) implements Stmt { }
    record Repeat(Pos pos, Expr count, Stmt body) implements Stmt { }
    record Forever(Pos pos, Stmt body) implements Stmt { }
    record Delay(Pos pos, Expr amount, Stmt body) implements Stmt { }
    /** One term of an event list; {@code edge} is "posedge", "negedge" or null for any change. */
    record Event(String edge, Expr expr) { }
    /** {@code @(...) body}; an empty event list means {@code @*}. */
    record EventCtl(Pos pos, List<Event> events, Stmt body) implements Stmt { }
    record Wait(Pos pos, Expr cond, Stmt body) implements Stmt { }
    record SysTask(Pos pos, String name, List<Expr> args) implements Stmt { }
    record Null(Pos pos) implements Stmt { }

    sealed interface Item permits Decl, ContAssign, GateInst, ModInst, Proc {
        Pos pos();
    }

    /**
     * A declaration. {@code kind} is input, output, inout, wire, reg, integer, parameter or
     * localparam; msb/lsb are null when no range is given; {@code init} is an initializer.
     */
    record Decl(Pos pos, String kind, boolean reg, boolean signed, Expr msb, Expr lsb, String name, Expr init) implements Item { }
    record ContAssign(Pos pos, Expr delay, Expr lhs, Expr rhs) implements Item { }
    record GateInst(Pos pos, String type, Expr delay, String name, List<Expr> terms) implements Item { }
    /** A port or parameter connection: by name when {@code name} is non-null; {@code expr} null = unconnected. */
    record Conn(Pos pos, String name, Expr expr) { }
    record ModInst(Pos pos, String module, List<Conn> params, String name, List<Conn> ports) implements Item { }
    record Proc(Pos pos, boolean initial, Stmt body) implements Item { }

    /** A module. ANSI port declarations are included in {@code items} as {@link Decl}s. */
    record ModuleDecl(Pos pos, String name, List<String> ports, List<Decl> headerParams, List<Item> items) { }
}
