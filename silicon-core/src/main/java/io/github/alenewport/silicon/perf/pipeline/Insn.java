package io.github.alenewport.silicon.perf.pipeline;

/**
 * The few fields of a RISC-V RV32/RV64 I+M (+A) instruction that timing models need. Register
 * fields an instruction does not use are 0, and x0 never creates a dependency. Compressed (16-bit)
 * and unrecognised encodings decode as {@link Kind#OTHER} with no register operands.
 *
 * @param target taken target of a branch or JAL, otherwise -1
 */
public record Insn(Kind kind, int rd, int rs1, int rs2, int length, long target) {
    public enum Kind { ALU, LOAD, STORE, BRANCH, JAL, JALR, MUL, DIV, OTHER }

    public static Insn decode(long pc, long raw) {
        int w = (int) raw;
        if ((w & 3) != 3) return new Insn(Kind.OTHER, 0, 0, 0, 2, -1);
        int op = w & 0x7F, rd = (w >>> 7) & 31, f3 = (w >>> 12) & 7, rs1 = (w >>> 15) & 31, rs2 = (w >>> 20) & 31;
        return switch (op) {
            case 0x37, 0x17 -> new Insn(Kind.ALU, rd, 0, 0, 4, -1); // LUI, AUIPC
            case 0x13, 0x1B -> new Insn(Kind.ALU, rd, rs1, 0, 4, -1); // OP-IMM(-32)
            case 0x33, 0x3B -> new Insn((w >>> 25) == 1 ? (f3 < 4 ? Kind.MUL : Kind.DIV) : Kind.ALU, rd, rs1, rs2, 4, -1);
            case 0x03 -> new Insn(Kind.LOAD, rd, rs1, 0, 4, -1);
            case 0x2F -> new Insn(Kind.LOAD, rd, rs1, rs2, 4, -1); // AMO / LR / SC: memory op with a result
            case 0x23 -> new Insn(Kind.STORE, 0, rs1, rs2, 4, -1);
            case 0x63 -> new Insn(Kind.BRANCH, 0, rs1, rs2, 4,
                    pc + (((w >> 31) << 12) | (((w >>> 7) & 1) << 11) | (((w >>> 25) & 0x3F) << 5) | (((w >>> 8) & 0xF) << 1)));
            case 0x6F -> new Insn(Kind.JAL, rd, 0, 0, 4,
                    pc + (((w >> 31) << 20) | (w & 0xFF000) | (((w >>> 20) & 1) << 11) | (((w >>> 21) & 0x3FF) << 1)));
            case 0x67 -> new Insn(Kind.JALR, rd, rs1, 0, 4, -1);
            case 0x73 -> f3 == 0 || f3 == 4 ? new Insn(Kind.OTHER, 0, 0, 0, 4, -1) // ECALL, EBREAK, xRET, WFI
                    : new Insn(Kind.OTHER, rd, f3 < 4 ? rs1 : 0, 0, 4, -1); // CSR access
            default -> new Insn(Kind.OTHER, 0, 0, 0, 4, -1); // FENCE, floating point, unknown
        };
    }

    public boolean isMemory() { return kind == Kind.LOAD || kind == Kind.STORE; }
}
