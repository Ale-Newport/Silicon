package io.github.alenewport.silicon.elf;

import io.github.alenewport.silicon.asm.riscv.Disassembler;
import io.github.alenewport.silicon.asm.riscv.Isa;

/**
 * Test oracle only: a minimal RV32IM/RV64IM interpreter (no CSRs, traps or atomics) that runs a
 * linked image until {@code ebreak}, so linker tests can check that relocated code actually works.
 */
final class MiniRv {
    private final int xlen;
    private final long base;
    private final byte[] mem;
    final long[] x = new long[32];

    MiniRv(LinkedImage img) {
        xlen = img.xlen();
        base = img.base();
        mem = new byte[(int) img.memSize()];
        System.arraycopy(img.image(), 0, mem, 0, img.image().length);
    }

    private long norm(long v) { return xlen == 32 ? (int) v : v; }

    private int index(long addr, int size) {
        long o = xlen == 32 ? addr - base & 0xFFFFFFFFL : addr - base;
        if (o < 0 || o + size > mem.length) throw new IllegalStateException("access outside the image at 0x" + Long.toHexString(addr));
        return (int) o;
    }

    private long load(long addr, int size, boolean signed) {
        int i = index(addr, size);
        long v = 0;
        for (int k = size - 1; k >= 0; k--) v = v << 8 | mem[i + k] & 0xFF;
        return signed ? v << 64 - 8 * size >> 64 - 8 * size : v;
    }

    private void store(long addr, int size, long v) {
        int i = index(addr, size);
        for (int k = 0; k < size; k++) mem[i + k] = (byte) (v >>> 8 * k);
    }

    /** Runs from {@code pc} until ebreak; returns a0. */
    long run(long pc, int maxSteps) {
        for (int step = 0; step < maxSteps; step++) {
            int w = (int) load(pc, 4, false);
            var op = Disassembler.decode(w, xlen);
            if (op == null) throw new IllegalStateException("illegal instruction 0x" + Integer.toHexString(w) + " at 0x" + Long.toHexString(pc));
            int rd = w >>> 7 & 31;
            long a = x[w >>> 15 & 31], b = x[w >>> 20 & 31], i = Isa.immI(w), next = pc + 4;
            int sh = op.fmt() == Isa.Fmt.SHIFT ? w >>> 20 & 63 : w >>> 20 & 31, mask = xlen - 1;
            long r = 0;
            boolean write = true;
            switch (op.name()) {
                case "lui" -> r = Isa.immU(w) << 12;
                case "auipc" -> r = pc + (Isa.immU(w) << 12);
                case "jal" -> { r = next; next = pc + Isa.immJ(w); }
                case "jalr" -> { r = next; next = a + i & ~1L; }
                case "beq", "bne", "blt", "bge", "bltu", "bgeu" -> {
                    write = false;
                    boolean t = switch (op.name()) {
                        case "beq" -> a == b; case "bne" -> a != b; case "blt" -> a < b; case "bge" -> a >= b;
                        case "bltu" -> Long.compareUnsigned(a, b) < 0; // RV32 values are kept sign-extended, which preserves unsigned order
                        default -> Long.compareUnsigned(a, b) >= 0;
                    };
                    if (t) next = pc + Isa.immB(w);
                }
                case "lb" -> r = load(a + i, 1, true);
                case "lh" -> r = load(a + i, 2, true);
                case "lw" -> r = load(a + i, 4, true);
                case "ld" -> r = load(a + i, 8, true);
                case "lbu" -> r = load(a + i, 1, false);
                case "lhu" -> r = load(a + i, 2, false);
                case "lwu" -> r = load(a + i, 4, false);
                case "sb", "sh", "sw", "sd" -> {
                    write = false;
                    store(a + Isa.immS(w), switch (op.name()) { case "sb" -> 1; case "sh" -> 2; case "sw" -> 4; default -> 8; }, b);
                }
                case "addi" -> r = a + i;
                case "slti" -> r = a < i ? 1 : 0;
                case "sltiu" -> r = Long.compareUnsigned(a, norm(i)) < 0 ? 1 : 0;
                case "xori" -> r = a ^ i;
                case "ori" -> r = a | i;
                case "andi" -> r = a & i;
                case "slli" -> r = a << sh;
                case "srli" -> r = xlen == 32 ? (a & 0xFFFFFFFFL) >>> sh : a >>> sh;
                case "srai" -> r = a >> sh;
                case "add" -> r = a + b;
                case "sub" -> r = a - b;
                case "sll" -> r = a << (b & mask);
                case "slt" -> r = a < b ? 1 : 0;
                case "sltu" -> r = Long.compareUnsigned(a, b) < 0 ? 1 : 0;
                case "xor" -> r = a ^ b;
                case "srl" -> r = xlen == 32 ? (a & 0xFFFFFFFFL) >>> (b & mask) : a >>> (b & mask);
                case "sra" -> r = a >> (b & mask);
                case "or" -> r = a | b;
                case "and" -> r = a & b;
                case "addiw" -> r = (int) (a + i);
                case "slliw" -> r = (int) a << sh;
                case "srliw" -> r = (int) a >>> sh;
                case "sraiw" -> r = (int) a >> sh;
                case "addw" -> r = (int) (a + b);
                case "subw" -> r = (int) (a - b);
                case "sllw" -> r = (int) a << (b & 31);
                case "srlw" -> r = (int) a >>> (b & 31);
                case "sraw" -> r = (int) a >> (b & 31);
                case "mul" -> r = a * b;
                case "mulw" -> r = (int) a * (int) b;
                case "div", "divw" -> {
                    long p = op.name().equals("divw") ? (int) a : a, q = op.name().equals("divw") ? (int) b : b;
                    r = q == 0 ? -1 : p / q;
                    if (op.name().equals("divw")) r = (int) r;
                }
                case "rem", "remw" -> {
                    long p = op.name().equals("remw") ? (int) a : a, q = op.name().equals("remw") ? (int) b : b;
                    r = q == 0 ? p : p % q;
                    if (op.name().equals("remw")) r = (int) r;
                }
                case "divu" -> r = xlen == 32 ? (b == 0 ? -1 : Integer.divideUnsigned((int) a, (int) b)) : (b == 0 ? -1 : Long.divideUnsigned(a, b));
                case "remu" -> r = xlen == 32 ? (b == 0 ? a : Integer.remainderUnsigned((int) a, (int) b)) : (b == 0 ? a : Long.remainderUnsigned(a, b));
                case "ebreak" -> { return x[10]; }
                default -> throw new IllegalStateException("MiniRv does not implement " + op.name());
            }
            if (write && rd != 0) x[rd] = norm(r);
            pc = norm(next);
        }
        throw new IllegalStateException("no ebreak after " + maxSteps + " steps");
    }
}
