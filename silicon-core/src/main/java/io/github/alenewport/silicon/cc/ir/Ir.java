package io.github.alenewport.silicon.cc.ir;

import io.github.alenewport.silicon.cc.Pos;
import java.util.ArrayList;
import java.util.List;

/**
 * SiliconC intermediate representation: functions made of basic blocks of three-address
 * instructions over 32-bit virtual registers. Registers are not in SSA form (a variable kept in a
 * register is simply reassigned). Every block ends with exactly one terminator (JUMP, BR or RET).
 */
public final class Ir {
    private Ir() { }

    /** Binary operations on 32-bit words. Comparisons produce 0 or 1. Semantics match RV32IM. */
    public enum Op {
        ADD, SUB, MUL, DIV, DIVU, REM, REMU, AND, OR, XOR, SHL, SHR, SAR,
        EQ, NE, LT, LTU, LE, LEU, GT, GTU, GE, GEU;

        public boolean isCompare() { return ordinal() >= EQ.ordinal(); }

        public boolean isCommutative() {
            return this == ADD || this == MUL || this == AND || this == OR || this == XOR || this == EQ || this == NE;
        }

        /** Evaluates with RISC-V semantics: wrapping arithmetic, x/0 = -1, x%0 = x, shifts use the low 5 bits. */
        public int eval(int a, int b) {
            return switch (this) {
                case ADD -> a + b;
                case SUB -> a - b;
                case MUL -> a * b;
                case DIV -> b == 0 ? -1 : (a == Integer.MIN_VALUE && b == -1) ? a : a / b;
                case DIVU -> b == 0 ? -1 : Integer.divideUnsigned(a, b);
                case REM -> b == 0 ? a : (a == Integer.MIN_VALUE && b == -1) ? 0 : a % b;
                case REMU -> b == 0 ? a : Integer.remainderUnsigned(a, b);
                case AND -> a & b;
                case OR -> a | b;
                case XOR -> a ^ b;
                case SHL -> a << (b & 31);
                case SHR -> a >>> (b & 31);
                case SAR -> a >> (b & 31);
                case EQ -> a == b ? 1 : 0;
                case NE -> a != b ? 1 : 0;
                case LT -> a < b ? 1 : 0;
                case LTU -> Integer.compareUnsigned(a, b) < 0 ? 1 : 0;
                case LE -> a <= b ? 1 : 0;
                case LEU -> Integer.compareUnsigned(a, b) <= 0 ? 1 : 0;
                case GT -> a > b ? 1 : 0;
                case GTU -> Integer.compareUnsigned(a, b) > 0 ? 1 : 0;
                case GE -> a >= b ? 1 : 0;
                case GEU -> Integer.compareUnsigned(a, b) >= 0 ? 1 : 0;
            };
        }
    }

    /** An instruction operand: a virtual register or an immediate. */
    public sealed interface Value permits Reg, Imm { }

    public record Reg(int id) implements Value {
        @Override public String toString() { return "%" + id; }
    }

    public record Imm(int value) implements Value {
        @Override public String toString() { return Integer.toString(value); }
    }

    public enum Kind { MOV, BIN, FRAME, SYM, LOAD, STORE, CALL, VASTART, ASM, JUMP, BR, RET }

    /**
     * One instruction. Field use by kind:
     * MOV dst=a; BIN dst=op(a,b); FRAME dst=&amp;slot; SYM dst=&amp;sym; LOAD dst=[a+offset] (size 1
     * zero-extends, or 4); STORE [a+offset]=b; CALL dst?=sym(args) or a(args); VASTART dst; ASM text;
     * JUMP t; BR a?t:f; RET a?.
     */
    public static final class Insn {
        public final Kind kind;
        public Op op;
        public Reg dst;
        public Value a, b;
        public int offset, size, slot;
        public boolean isVolatile;
        public String sym, text;
        public List<Value> args;
        public Block t, f;
        public Pos pos;

        public Insn(Kind kind) { this.kind = kind; }

        public boolean isTerminator() { return kind == Kind.JUMP || kind == Kind.BR || kind == Kind.RET; }

        /** True if removing the instruction (when its result is unused) cannot change behaviour. */
        public boolean isPure() {
            return switch (kind) {
                case MOV, BIN, FRAME, SYM, VASTART -> true;
                case LOAD -> !isVolatile;
                default -> false;
            };
        }

        /** Operands read by this instruction. */
        public List<Value> uses() {
            List<Value> u = new ArrayList<>(2);
            if (a != null) u.add(a);
            if (b != null) u.add(b);
            if (args != null) u.addAll(args);
            return u;
        }

        @Override public String toString() {
            String d = dst == null ? "" : dst + " = ";
            return switch (kind) {
                case MOV -> d + a;
                case BIN -> d + op.name().toLowerCase() + " " + a + ", " + b;
                case FRAME -> d + "frame " + slot;
                case SYM -> d + "&" + sym;
                case LOAD -> d + "load" + size + (isVolatile ? " volatile" : "") + " [" + a + (offset != 0 ? "+" + offset : "") + "]";
                case STORE -> "store" + size + (isVolatile ? " volatile" : "") + " [" + a + (offset != 0 ? "+" + offset : "") + "], " + b;
                case CALL -> d + "call " + (sym != null ? sym : "*" + a) + "(" + String.join(", ", args.stream().map(String::valueOf).toList()) + ")";
                case VASTART -> d + "va_start";
                case ASM -> "asm " + text.replace("\n", "\\n");
                case JUMP -> "jump " + t;
                case BR -> "br " + a + ", " + t + ", " + f;
                case RET -> "ret" + (a == null ? "" : " " + a);
            };
        }
    }

    public static final class Block {
        public final int id;
        public final List<Insn> insns = new ArrayList<>();

        public Block(int id) { this.id = id; }

        public Insn terminator() { return insns.getLast(); }

        /** Successor blocks according to the terminator. */
        public List<Block> successors() {
            Insn t = terminator();
            return switch (t.kind) {
                case JUMP -> List.of(t.t);
                case BR -> t.t == t.f ? List.of(t.t) : List.of(t.t, t.f);
                default -> List.of();
            };
        }

        @Override public String toString() { return "B" + id; }
    }

    /** A stack object (address-taken local, array or struct). */
    public record Slot(int size, int align) { }

    public static final class Function {
        public final String name;
        public final List<Reg> params = new ArrayList<>();
        public final boolean variadic, returnsValue;
        public final List<Block> blocks = new ArrayList<>();
        public final List<Slot> slots = new ArrayList<>();
        public final Pos pos;
        private int nextReg, nextBlock;

        public Function(String name, boolean variadic, boolean returnsValue, Pos pos) {
            this.name = name;
            this.variadic = variadic;
            this.returnsValue = returnsValue;
            this.pos = pos;
        }

        public Reg newReg() { return new Reg(nextReg++); }

        public int regCount() { return nextReg; }

        public Block newBlock() {
            Block b = new Block(nextBlock++);
            blocks.add(b);
            return b;
        }

        public int newSlot(int size, int align) {
            slots.add(new Slot(size, align));
            return slots.size() - 1;
        }

        @Override public String toString() {
            StringBuilder sb = new StringBuilder("func " + name + "(" + String.join(", ", params.stream().map(String::valueOf).toList())
                    + (variadic ? ", ..." : "") + ")\n");
            for (int k = 0; k < slots.size(); k++) sb.append("  slot ").append(k).append(": ").append(slots.get(k).size()).append(" bytes\n");
            for (Block b : blocks) {
                sb.append(b).append(":\n");
                for (Insn i : b.insns) sb.append("  ").append(i).append('\n');
            }
            return sb.toString();
        }
    }

    /** A relocation inside a global's initial image: the word at {@code offset} holds {@code &sym + addend}. */
    public record Reloc(int offset, String sym, int addend) { }

    /**
     * A global object. {@code init == null} means zero-initialised (.bss). {@code local} objects
     * (string literals) are not exported.
     */
    public record Global(String name, int size, int align, byte[] init, List<Reloc> relocs, boolean readOnly, boolean local) { }

    public static final class Module {
        public final List<Function> functions = new ArrayList<>();
        public final List<Global> globals = new ArrayList<>();
        /** Top-level asm blocks, emitted verbatim into .text. */
        public final List<String> asm = new ArrayList<>();

        public Function function(String name) {
            for (Function f : functions) if (f.name.equals(name)) return f;
            return null;
        }

        @Override public String toString() {
            StringBuilder sb = new StringBuilder();
            for (Global g : globals) sb.append("global ").append(g.name()).append(" ").append(g.size()).append(g.init() == null ? " bss" : "").append('\n');
            for (Function f : functions) sb.append(f);
            return sb.toString();
        }
    }
}
