package io.github.alenewport.silicon.asm.riscv;

import io.github.alenewport.silicon.asm.riscv.Isa.Fmt;
import io.github.alenewport.silicon.asm.riscv.Isa.Op;
import java.util.function.LongFunction;

/**
 * Decodes RISC-V instruction words back to assembler text that {@link Assembler} accepts and that
 * re-assembles to the same word. Branch and jump targets print as a symbol name when the symbol
 * lookup knows the target address, otherwise as a PC-relative offset (the form the assembler reads
 * for numeric targets). Words that are not valid instructions print as {@code .word 0x...}.
 */
public final class Disassembler {
    private final int xlen;
    private final boolean aliases;
    private final LongFunction<String> symbols;

    /**
     * @param aliases print pseudo-instructions such as {@code li}, {@code mv} and {@code ret}
     * @param symbols maps an address to a label, or returns null; may be null
     */
    public Disassembler(int xlen, boolean aliases, LongFunction<String> symbols) {
        if (xlen != 32 && xlen != 64) throw new IllegalArgumentException("xlen must be 32 or 64");
        this.xlen = xlen;
        this.aliases = aliases;
        this.symbols = symbols;
    }

    public Disassembler(int xlen) { this(xlen, true, null); }

    /** The instruction encoded by {@code w}, or null if it is not valid for {@code xlen}. */
    public static Op decode(int w, int xlen) {
        for (Op op : Isa.OPS) {
            if ((w & op.mask()) != op.match() || op.rv64Only() && xlen == 32) continue;
            if (op.fmt() == Fmt.SHIFT && xlen == 32 && (w >>> 25 & 1) != 0) continue;
            if (op.fmt() == Fmt.FENCE && (w >>> 28 != 0 || Isa.rd(w) != 0 || Isa.rs1(w) != 0)) continue;
            return op;
        }
        return null;
    }

    /** Text for the instruction word {@code w} located at {@code pc}. */
    public String disassemble(int w, long pc) {
        Op op = decode(w, xlen);
        if (op == null) return String.format(".word 0x%08x", w);
        if (aliases) {
            String a = alias(op, w, pc);
            if (a != null) return a;
        }
        String n = op.name(), rd = reg(Isa.rd(w)), rs1 = reg(Isa.rs1(w)), rs2 = reg(Isa.rs2(w));
        return switch (op.fmt()) {
            case R -> n + " " + rd + ", " + rs1 + ", " + rs2;
            case I -> n + " " + rd + ", " + rs1 + ", " + Isa.immI(w);
            case SHIFT -> n + " " + rd + ", " + rs1 + ", " + (w >>> 20 & 0x3F);
            case SHIFTW -> n + " " + rd + ", " + rs1 + ", " + (w >>> 20 & 0x1F);
            case LOAD, JALR -> n + " " + rd + ", " + Isa.immI(w) + "(" + rs1 + ")";
            case STORE -> n + " " + rs2 + ", " + Isa.immS(w) + "(" + rs1 + ")";
            case BRANCH -> n + " " + rs1 + ", " + rs2 + ", " + target(pc, Isa.immB(w));
            case U -> n + " " + rd + ", 0x" + Integer.toHexString(Isa.immU(w));
            case JAL -> n + " " + rd + ", " + target(pc, Isa.immJ(w));
            case AMO -> n + ordering(w) + " " + rd + ", " + rs2 + ", (" + rs1 + ")";
            case LR -> n + ordering(w) + " " + rd + ", (" + rs1 + ")";
            case CSR -> n + " " + rd + ", " + csr(w) + ", " + rs1;
            case CSRI -> n + " " + rd + ", " + csr(w) + ", " + Isa.rs1(w);
            case FENCE -> n + " " + fenceSet(w >>> 24 & 15) + ", " + fenceSet(w >>> 20 & 15);
            case NONE -> n;
            case SFENCE -> n + " " + rs1 + ", " + rs2;
        };
    }

    private String alias(Op op, int w, long pc) {
        int rdn = Isa.rd(w), rs1n = Isa.rs1(w), rs2n = Isa.rs2(w), imm = Isa.immI(w);
        String rd = reg(rdn), rs1 = reg(rs1n), rs2 = reg(rs2n);
        return switch (op.name()) {
            case "addi" -> rdn == 0 && rs1n == 0 && imm == 0 ? "nop" : rs1n == 0 ? "li " + rd + ", " + imm : imm == 0 ? "mv " + rd + ", " + rs1 : null;
            case "addiw" -> imm == 0 ? "sext.w " + rd + ", " + rs1 : null;
            case "xori" -> imm == -1 ? "not " + rd + ", " + rs1 : null;
            case "sltiu" -> imm == 1 ? "seqz " + rd + ", " + rs1 : null;
            case "sub", "subw" -> rs1n == 0 ? (op.name().equals("sub") ? "neg " : "negw ") + rd + ", " + rs2 : null;
            case "sltu" -> rs1n == 0 ? "snez " + rd + ", " + rs2 : null;
            case "slt" -> rs2n == 0 ? "sltz " + rd + ", " + rs1 : rs1n == 0 ? "sgtz " + rd + ", " + rs2 : null;
            case "beq", "bne" -> rs2n == 0 ? op.name() + "z " + rs1 + ", " + target(pc, Isa.immB(w)) : null;
            case "bge" -> rs1n == 0 ? "blez " + rs2 + ", " + target(pc, Isa.immB(w))
                    : rs2n == 0 ? "bgez " + rs1 + ", " + target(pc, Isa.immB(w)) : null;
            case "blt" -> rs2n == 0 ? "bltz " + rs1 + ", " + target(pc, Isa.immB(w))
                    : rs1n == 0 ? "bgtz " + rs2 + ", " + target(pc, Isa.immB(w)) : null;
            case "jal" -> rdn == 0 ? "j " + target(pc, Isa.immJ(w)) : rdn == 1 ? "jal " + target(pc, Isa.immJ(w)) : null;
            case "jalr" -> imm != 0 ? null : rdn == 0 && rs1n == 1 ? "ret" : rdn == 0 ? "jr " + rs1 : rdn == 1 ? "jalr " + rs1 : null;
            case "csrrs" -> rs1n == 0 ? "csrr " + rd + ", " + csr(w) : rdn == 0 ? "csrs " + csr(w) + ", " + rs1 : null;
            case "csrrw" -> w == 0xC0001073 ? "unimp" : rdn == 0 ? "csrw " + csr(w) + ", " + rs1 : null;
            case "csrrc" -> rdn == 0 ? "csrc " + csr(w) + ", " + rs1 : null;
            case "csrrwi", "csrrsi", "csrrci" -> rdn == 0 ? "csr" + op.name().substring(4) + " " + csr(w) + ", " + rs1n : null;
            case "fence" -> (w >>> 20 & 0xFF) == 0xFF ? "fence" : null;
            case "sfence.vma" -> rs2n != 0 ? null : rs1n == 0 ? "sfence.vma" : "sfence.vma " + rs1;
            default -> null;
        };
    }

    private static String reg(int r) { return Isa.registerName(r); }

    private static String ordering(int w) {
        return switch (w >>> 25 & 3) {
            case 3 -> ".aqrl";
            case 2 -> ".aq";
            case 1 -> ".rl";
            default -> "";
        };
    }

    private static String csr(int w) {
        int n = w >>> 20;
        String name = Isa.csrName(n);
        return name != null ? name : "0x" + Integer.toHexString(n);
    }

    private static String fenceSet(int bits) {
        if (bits == 0) return "0";
        StringBuilder b = new StringBuilder();
        if ((bits & 8) != 0) b.append('i');
        if ((bits & 4) != 0) b.append('o');
        if ((bits & 2) != 0) b.append('r');
        if ((bits & 1) != 0) b.append('w');
        return b.toString();
    }

    private String target(long pc, int offset) {
        long t = pc + offset;
        if (xlen == 32) t &= 0xFFFFFFFFL;
        String name = symbols != null ? symbols.apply(t) : null;
        return name != null ? name : Integer.toString(offset);
    }

    /**
     * Disassembles little-endian code placed at {@code base}: one line per word with address,
     * encoding and text, preceded by a {@code label:} line where the symbol lookup names the address.
     */
    public String listing(byte[] code, long base) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 4 <= code.length; i += 4) {
            int w = code[i] & 0xFF | (code[i + 1] & 0xFF) << 8 | (code[i + 2] & 0xFF) << 16 | code[i + 3] << 24;
            long pc = base + i;
            String label = symbols != null ? symbols.apply(pc) : null;
            if (label != null) b.append(label).append(":\n");
            b.append(String.format("%8x: %08x  %s\n", pc, w, disassemble(w, pc)));
        }
        return b.toString();
    }
}
