package io.github.alenewport.silicon.cpu.riscv;

/** Minimal instruction encoders for tests (not an assembler). */
final class Asm {
    private Asm() { }

    static int r(int f7, int rs2, int rs1, int f3, int rd, int op) { return f7 << 25 | rs2 << 20 | rs1 << 15 | f3 << 12 | rd << 7 | op; }
    static int i(int imm, int rs1, int f3, int rd, int op) { return (imm & 0xFFF) << 20 | rs1 << 15 | f3 << 12 | rd << 7 | op; }
    static int s(int imm, int rs2, int rs1, int f3, int op) {
        return ((imm >> 5) & 0x7F) << 25 | rs2 << 20 | rs1 << 15 | f3 << 12 | (imm & 31) << 7 | op;
    }
    static int b(int imm, int rs2, int rs1, int f3) {
        return ((imm >> 12) & 1) << 31 | ((imm >> 5) & 0x3F) << 25 | rs2 << 20 | rs1 << 15 | f3 << 12 | ((imm >> 1) & 0xF) << 8
                | ((imm >> 11) & 1) << 7 | 0x63;
    }
    static int u(int imm20, int rd, int op) { return imm20 << 12 | rd << 7 | op; }
    static int j(int imm, int rd) {
        return ((imm >> 20) & 1) << 31 | ((imm >> 1) & 0x3FF) << 21 | ((imm >> 11) & 1) << 20 | ((imm >> 12) & 0xFF) << 12 | rd << 7 | 0x6F;
    }

    // RV32I/RV64I
    static int lui(int rd, int imm20) { return u(imm20, rd, 0x37); }
    static int auipc(int rd, int imm20) { return u(imm20, rd, 0x17); }
    static int jal(int rd, int off) { return j(off, rd); }
    static int jalr(int rd, int rs1, int off) { return i(off, rs1, 0, rd, 0x67); }
    static int beq(int a, int b, int off) { return b(off, b, a, 0); }
    static int bne(int a, int b, int off) { return b(off, b, a, 1); }
    static int blt(int a, int b, int off) { return b(off, b, a, 4); }
    static int bge(int a, int b, int off) { return b(off, b, a, 5); }
    static int bltu(int a, int b, int off) { return b(off, b, a, 6); }
    static int bgeu(int a, int b, int off) { return b(off, b, a, 7); }
    static int load(int f3, int rd, int rs1, int off) { return i(off, rs1, f3, rd, 0x03); }
    static int lb(int rd, int rs1, int off) { return load(0, rd, rs1, off); }
    static int lh(int rd, int rs1, int off) { return load(1, rd, rs1, off); }
    static int lw(int rd, int rs1, int off) { return load(2, rd, rs1, off); }
    static int ld(int rd, int rs1, int off) { return load(3, rd, rs1, off); }
    static int lbu(int rd, int rs1, int off) { return load(4, rd, rs1, off); }
    static int lhu(int rd, int rs1, int off) { return load(5, rd, rs1, off); }
    static int lwu(int rd, int rs1, int off) { return load(6, rd, rs1, off); }
    static int sb(int rs2, int rs1, int off) { return s(off, rs2, rs1, 0, 0x23); }
    static int sh(int rs2, int rs1, int off) { return s(off, rs2, rs1, 1, 0x23); }
    static int sw(int rs2, int rs1, int off) { return s(off, rs2, rs1, 2, 0x23); }
    static int sd(int rs2, int rs1, int off) { return s(off, rs2, rs1, 3, 0x23); }
    static int addi(int rd, int rs1, int imm) { return i(imm, rs1, 0, rd, 0x13); }
    static int slti(int rd, int rs1, int imm) { return i(imm, rs1, 2, rd, 0x13); }
    static int sltiu(int rd, int rs1, int imm) { return i(imm, rs1, 3, rd, 0x13); }
    static int xori(int rd, int rs1, int imm) { return i(imm, rs1, 4, rd, 0x13); }
    static int ori(int rd, int rs1, int imm) { return i(imm, rs1, 6, rd, 0x13); }
    static int andi(int rd, int rs1, int imm) { return i(imm, rs1, 7, rd, 0x13); }
    static int slli(int rd, int rs1, int sh) { return i(sh, rs1, 1, rd, 0x13); }
    static int srli(int rd, int rs1, int sh) { return i(sh, rs1, 5, rd, 0x13); }
    static int srai(int rd, int rs1, int sh) { return i(0x400 | sh, rs1, 5, rd, 0x13); }
    static int op(int f7, int f3, int rd, int rs1, int rs2) { return r(f7, rs2, rs1, f3, rd, 0x33); }
    static int add(int rd, int a, int b) { return op(0, 0, rd, a, b); }
    static int sub(int rd, int a, int b) { return op(0x20, 0, rd, a, b); }
    static int sll(int rd, int a, int b) { return op(0, 1, rd, a, b); }
    static int slt(int rd, int a, int b) { return op(0, 2, rd, a, b); }
    static int sltu(int rd, int a, int b) { return op(0, 3, rd, a, b); }
    static int xor(int rd, int a, int b) { return op(0, 4, rd, a, b); }
    static int srl(int rd, int a, int b) { return op(0, 5, rd, a, b); }
    static int sra(int rd, int a, int b) { return op(0x20, 5, rd, a, b); }
    static int or(int rd, int a, int b) { return op(0, 6, rd, a, b); }
    static int and(int rd, int a, int b) { return op(0, 7, rd, a, b); }
    // M
    static int mul(int rd, int a, int b) { return op(1, 0, rd, a, b); }
    static int mulh(int rd, int a, int b) { return op(1, 1, rd, a, b); }
    static int mulhsu(int rd, int a, int b) { return op(1, 2, rd, a, b); }
    static int mulhu(int rd, int a, int b) { return op(1, 3, rd, a, b); }
    static int div(int rd, int a, int b) { return op(1, 4, rd, a, b); }
    static int divu(int rd, int a, int b) { return op(1, 5, rd, a, b); }
    static int rem(int rd, int a, int b) { return op(1, 6, rd, a, b); }
    static int remu(int rd, int a, int b) { return op(1, 7, rd, a, b); }
    // RV64 word ops
    static int addiw(int rd, int rs1, int imm) { return i(imm, rs1, 0, rd, 0x1B); }
    static int slliw(int rd, int rs1, int sh) { return i(sh, rs1, 1, rd, 0x1B); }
    static int srliw(int rd, int rs1, int sh) { return i(sh, rs1, 5, rd, 0x1B); }
    static int sraiw(int rd, int rs1, int sh) { return i(0x400 | sh, rs1, 5, rd, 0x1B); }
    static int op32(int f7, int f3, int rd, int rs1, int rs2) { return r(f7, rs2, rs1, f3, rd, 0x3B); }
    static int addw(int rd, int a, int b) { return op32(0, 0, rd, a, b); }
    static int subw(int rd, int a, int b) { return op32(0x20, 0, rd, a, b); }
    static int sllw(int rd, int a, int b) { return op32(0, 1, rd, a, b); }
    static int srlw(int rd, int a, int b) { return op32(0, 5, rd, a, b); }
    static int sraw(int rd, int a, int b) { return op32(0x20, 5, rd, a, b); }
    static int mulw(int rd, int a, int b) { return op32(1, 0, rd, a, b); }
    static int divw(int rd, int a, int b) { return op32(1, 4, rd, a, b); }
    static int divuw(int rd, int a, int b) { return op32(1, 5, rd, a, b); }
    static int remw(int rd, int a, int b) { return op32(1, 6, rd, a, b); }
    static int remuw(int rd, int a, int b) { return op32(1, 7, rd, a, b); }
    // A
    static int amo(int f5, int f3, int rd, int rs1, int rs2) { return r(f5 << 2, rs2, rs1, f3, rd, 0x2F); }
    static int lrW(int rd, int rs1) { return amo(0b00010, 2, rd, rs1, 0); }
    static int scW(int rd, int rs1, int rs2) { return amo(0b00011, 2, rd, rs1, rs2); }
    static int lrD(int rd, int rs1) { return amo(0b00010, 3, rd, rs1, 0); }
    static int scD(int rd, int rs1, int rs2) { return amo(0b00011, 3, rd, rs1, rs2); }
    // System
    static final int ECALL = 0x73, EBREAK = 0x0010_0073, MRET = 0x3020_0073, SRET = 0x1020_0073, WFI = 0x1050_0073;
    static final int FENCE = 0x0FF0_000F, FENCE_I = 0x0000_100F;
    static int sfenceVma(int rs1, int rs2) { return r(0x09, rs2, rs1, 0, 0, 0x73); }
    static int csrrw(int rd, int csr, int rs1) { return csr << 20 | rs1 << 15 | 1 << 12 | rd << 7 | 0x73; }
    static int csrrs(int rd, int csr, int rs1) { return csr << 20 | rs1 << 15 | 2 << 12 | rd << 7 | 0x73; }
    static int csrrc(int rd, int csr, int rs1) { return csr << 20 | rs1 << 15 | 3 << 12 | rd << 7 | 0x73; }
    static int csrrwi(int rd, int csr, int uimm) { return csr << 20 | uimm << 15 | 5 << 12 | rd << 7 | 0x73; }
    static int csrrsi(int rd, int csr, int uimm) { return csr << 20 | uimm << 15 | 6 << 12 | rd << 7 | 0x73; }
    static int csrrci(int rd, int csr, int uimm) { return csr << 20 | uimm << 15 | 7 << 12 | rd << 7 | 0x73; }
}
