package io.github.alenewport.silicon.cpu.riscv;

/** Minimal instruction encoders for tests (not an assembler). */
public final class Asm {
    private Asm() { }

    public static int r(int f7, int rs2, int rs1, int f3, int rd, int op) { return f7 << 25 | rs2 << 20 | rs1 << 15 | f3 << 12 | rd << 7 | op; }
    public static int i(int imm, int rs1, int f3, int rd, int op) { return (imm & 0xFFF) << 20 | rs1 << 15 | f3 << 12 | rd << 7 | op; }
    public static int s(int imm, int rs2, int rs1, int f3, int op) {
        return ((imm >> 5) & 0x7F) << 25 | rs2 << 20 | rs1 << 15 | f3 << 12 | (imm & 31) << 7 | op;
    }
    public static int b(int imm, int rs2, int rs1, int f3) {
        return ((imm >> 12) & 1) << 31 | ((imm >> 5) & 0x3F) << 25 | rs2 << 20 | rs1 << 15 | f3 << 12 | ((imm >> 1) & 0xF) << 8
                | ((imm >> 11) & 1) << 7 | 0x63;
    }
    public static int u(int imm20, int rd, int op) { return imm20 << 12 | rd << 7 | op; }
    public static int j(int imm, int rd) {
        return ((imm >> 20) & 1) << 31 | ((imm >> 1) & 0x3FF) << 21 | ((imm >> 11) & 1) << 20 | ((imm >> 12) & 0xFF) << 12 | rd << 7 | 0x6F;
    }

    // RV32I/RV64I
    public static int lui(int rd, int imm20) { return u(imm20, rd, 0x37); }
    public static int auipc(int rd, int imm20) { return u(imm20, rd, 0x17); }
    public static int jal(int rd, int off) { return j(off, rd); }
    public static int jalr(int rd, int rs1, int off) { return i(off, rs1, 0, rd, 0x67); }
    public static int beq(int a, int b, int off) { return b(off, b, a, 0); }
    public static int bne(int a, int b, int off) { return b(off, b, a, 1); }
    public static int blt(int a, int b, int off) { return b(off, b, a, 4); }
    public static int bge(int a, int b, int off) { return b(off, b, a, 5); }
    public static int bltu(int a, int b, int off) { return b(off, b, a, 6); }
    public static int bgeu(int a, int b, int off) { return b(off, b, a, 7); }
    public static int load(int f3, int rd, int rs1, int off) { return i(off, rs1, f3, rd, 0x03); }
    public static int lb(int rd, int rs1, int off) { return load(0, rd, rs1, off); }
    public static int lh(int rd, int rs1, int off) { return load(1, rd, rs1, off); }
    public static int lw(int rd, int rs1, int off) { return load(2, rd, rs1, off); }
    public static int ld(int rd, int rs1, int off) { return load(3, rd, rs1, off); }
    public static int lbu(int rd, int rs1, int off) { return load(4, rd, rs1, off); }
    public static int lhu(int rd, int rs1, int off) { return load(5, rd, rs1, off); }
    public static int lwu(int rd, int rs1, int off) { return load(6, rd, rs1, off); }
    public static int sb(int rs2, int rs1, int off) { return s(off, rs2, rs1, 0, 0x23); }
    public static int sh(int rs2, int rs1, int off) { return s(off, rs2, rs1, 1, 0x23); }
    public static int sw(int rs2, int rs1, int off) { return s(off, rs2, rs1, 2, 0x23); }
    public static int sd(int rs2, int rs1, int off) { return s(off, rs2, rs1, 3, 0x23); }
    public static int addi(int rd, int rs1, int imm) { return i(imm, rs1, 0, rd, 0x13); }
    public static int slti(int rd, int rs1, int imm) { return i(imm, rs1, 2, rd, 0x13); }
    public static int sltiu(int rd, int rs1, int imm) { return i(imm, rs1, 3, rd, 0x13); }
    public static int xori(int rd, int rs1, int imm) { return i(imm, rs1, 4, rd, 0x13); }
    public static int ori(int rd, int rs1, int imm) { return i(imm, rs1, 6, rd, 0x13); }
    public static int andi(int rd, int rs1, int imm) { return i(imm, rs1, 7, rd, 0x13); }
    public static int slli(int rd, int rs1, int sh) { return i(sh, rs1, 1, rd, 0x13); }
    public static int srli(int rd, int rs1, int sh) { return i(sh, rs1, 5, rd, 0x13); }
    public static int srai(int rd, int rs1, int sh) { return i(0x400 | sh, rs1, 5, rd, 0x13); }
    public static int op(int f7, int f3, int rd, int rs1, int rs2) { return r(f7, rs2, rs1, f3, rd, 0x33); }
    public static int add(int rd, int a, int b) { return op(0, 0, rd, a, b); }
    public static int sub(int rd, int a, int b) { return op(0x20, 0, rd, a, b); }
    public static int sll(int rd, int a, int b) { return op(0, 1, rd, a, b); }
    public static int slt(int rd, int a, int b) { return op(0, 2, rd, a, b); }
    public static int sltu(int rd, int a, int b) { return op(0, 3, rd, a, b); }
    public static int xor(int rd, int a, int b) { return op(0, 4, rd, a, b); }
    public static int srl(int rd, int a, int b) { return op(0, 5, rd, a, b); }
    public static int sra(int rd, int a, int b) { return op(0x20, 5, rd, a, b); }
    public static int or(int rd, int a, int b) { return op(0, 6, rd, a, b); }
    public static int and(int rd, int a, int b) { return op(0, 7, rd, a, b); }
    // M
    public static int mul(int rd, int a, int b) { return op(1, 0, rd, a, b); }
    public static int mulh(int rd, int a, int b) { return op(1, 1, rd, a, b); }
    public static int mulhsu(int rd, int a, int b) { return op(1, 2, rd, a, b); }
    public static int mulhu(int rd, int a, int b) { return op(1, 3, rd, a, b); }
    public static int div(int rd, int a, int b) { return op(1, 4, rd, a, b); }
    public static int divu(int rd, int a, int b) { return op(1, 5, rd, a, b); }
    public static int rem(int rd, int a, int b) { return op(1, 6, rd, a, b); }
    public static int remu(int rd, int a, int b) { return op(1, 7, rd, a, b); }
    // RV64 word ops
    public static int addiw(int rd, int rs1, int imm) { return i(imm, rs1, 0, rd, 0x1B); }
    public static int slliw(int rd, int rs1, int sh) { return i(sh, rs1, 1, rd, 0x1B); }
    public static int srliw(int rd, int rs1, int sh) { return i(sh, rs1, 5, rd, 0x1B); }
    public static int sraiw(int rd, int rs1, int sh) { return i(0x400 | sh, rs1, 5, rd, 0x1B); }
    public static int op32(int f7, int f3, int rd, int rs1, int rs2) { return r(f7, rs2, rs1, f3, rd, 0x3B); }
    public static int addw(int rd, int a, int b) { return op32(0, 0, rd, a, b); }
    public static int subw(int rd, int a, int b) { return op32(0x20, 0, rd, a, b); }
    public static int sllw(int rd, int a, int b) { return op32(0, 1, rd, a, b); }
    public static int srlw(int rd, int a, int b) { return op32(0, 5, rd, a, b); }
    public static int sraw(int rd, int a, int b) { return op32(0x20, 5, rd, a, b); }
    public static int mulw(int rd, int a, int b) { return op32(1, 0, rd, a, b); }
    public static int divw(int rd, int a, int b) { return op32(1, 4, rd, a, b); }
    public static int divuw(int rd, int a, int b) { return op32(1, 5, rd, a, b); }
    public static int remw(int rd, int a, int b) { return op32(1, 6, rd, a, b); }
    public static int remuw(int rd, int a, int b) { return op32(1, 7, rd, a, b); }
    // A
    public static int amo(int f5, int f3, int rd, int rs1, int rs2) { return r(f5 << 2, rs2, rs1, f3, rd, 0x2F); }
    public static int lrW(int rd, int rs1) { return amo(0b00010, 2, rd, rs1, 0); }
    public static int scW(int rd, int rs1, int rs2) { return amo(0b00011, 2, rd, rs1, rs2); }
    public static int lrD(int rd, int rs1) { return amo(0b00010, 3, rd, rs1, 0); }
    public static int scD(int rd, int rs1, int rs2) { return amo(0b00011, 3, rd, rs1, rs2); }
    // System
    public static final int ECALL = 0x73, EBREAK = 0x0010_0073, MRET = 0x3020_0073, SRET = 0x1020_0073, WFI = 0x1050_0073;
    public static final int FENCE = 0x0FF0_000F, FENCE_I = 0x0000_100F;
    public static int sfenceVma(int rs1, int rs2) { return r(0x09, rs2, rs1, 0, 0, 0x73); }
    public static int csrrw(int rd, int csr, int rs1) { return csr << 20 | rs1 << 15 | 1 << 12 | rd << 7 | 0x73; }
    public static int csrrs(int rd, int csr, int rs1) { return csr << 20 | rs1 << 15 | 2 << 12 | rd << 7 | 0x73; }
    public static int csrrc(int rd, int csr, int rs1) { return csr << 20 | rs1 << 15 | 3 << 12 | rd << 7 | 0x73; }
    public static int csrrwi(int rd, int csr, int uimm) { return csr << 20 | uimm << 15 | 5 << 12 | rd << 7 | 0x73; }
    public static int csrrsi(int rd, int csr, int uimm) { return csr << 20 | uimm << 15 | 6 << 12 | rd << 7 | 0x73; }
    public static int csrrci(int rd, int csr, int uimm) { return csr << 20 | uimm << 15 | 7 << 12 | rd << 7 | 0x73; }
}
