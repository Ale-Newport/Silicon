package io.github.alenewport.silicon.perf.pipeline;

import io.github.alenewport.silicon.machine.ExecutionListener;
import io.github.alenewport.silicon.machine.ExecutionListener.Retired;
import java.util.ArrayList;
import java.util.List;

/** Tiny RV32IM encoder and correct-path trace builder for timing tests. */
final class Rv {
    private Rv() { }

    static int r(int f7, int rs2, int rs1, int f3, int rd, int op) { return f7 << 25 | rs2 << 20 | rs1 << 15 | f3 << 12 | rd << 7 | op; }
    static int i(int imm, int rs1, int f3, int rd, int op) { return (imm & 0xFFF) << 20 | rs1 << 15 | f3 << 12 | rd << 7 | op; }

    static int add(int rd, int rs1, int rs2) { return r(0, rs2, rs1, 0, rd, 0x33); }
    static int mul(int rd, int rs1, int rs2) { return r(1, rs2, rs1, 0, rd, 0x33); }
    static int div(int rd, int rs1, int rs2) { return r(1, rs2, rs1, 4, rd, 0x33); }
    static int addi(int rd, int rs1, int imm) { return i(imm, rs1, 0, rd, 0x13); }
    static int nop() { return addi(0, 0, 0); }
    static int lw(int rd, int rs1, int imm) { return i(imm, rs1, 2, rd, 0x03); }
    static int jalr(int rd, int rs1, int imm) { return i(imm, rs1, 0, rd, 0x67); }
    static int ecall() { return 0x73; }

    static int sw(int rs2, int rs1, int imm) { return ((imm >> 5) & 0x7F) << 25 | rs2 << 20 | rs1 << 15 | 2 << 12 | (imm & 0x1F) << 7 | 0x23; }

    static int branch(int f3, int rs1, int rs2, int off) {
        return ((off >> 12) & 1) << 31 | ((off >> 5) & 0x3F) << 25 | rs2 << 20 | rs1 << 15 | f3 << 12 | ((off >> 1) & 0xF) << 8 | ((off >> 11) & 1) << 7 | 0x63;
    }

    static int beq(int rs1, int rs2, int off) { return branch(0, rs1, rs2, off); }
    static int bne(int rs1, int rs2, int off) { return branch(1, rs1, rs2, off); }

    static int jal(int rd, int off) {
        return ((off >> 20) & 1) << 31 | ((off >> 1) & 0x3FF) << 21 | ((off >> 11) & 1) << 20 | ((off >> 12) & 0xFF) << 12 | rd << 7 | 0x6F;
    }

    /** Appends retired records along the correct path, starting at a given PC. */
    static final class Trace {
        private final List<Retired> out = new ArrayList<>();
        private long pc;

        Trace(long start) { pc = start; }

        private Trace emit(int raw, long next, long addr, int size, boolean write) {
            out.add(new Retired(pc, raw & 0xFFFFFFFFL, next, addr, size, write));
            pc = next;
            return this;
        }

        Trace op(int raw) { return emit(raw, pc + 4, -1, 0, false); }
        Trace mem(int raw, long addr) { return emit(raw, pc + 4, addr, 4, (raw & 0x7F) == 0x23); }
        Trace branch(int raw, boolean taken) { return emit(raw, taken ? Insn.decode(pc, raw).target() : pc + 4, -1, 0, false); }
        Trace jump(long target, int raw) { return emit(raw, target, -1, 0, false); }
        Trace at(long newPc) { pc = newPc; return this; }

        List<Retired> list() { return out; }

        <T extends ExecutionListener> T feed(T l) {
            out.forEach(l::retired);
            return l;
        }
    }
}
