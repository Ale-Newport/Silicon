package io.github.alenewport.silicon.gpu;

import java.util.Arrays;

/**
 * The GPU's tiny shader bytecode. Each instruction is one 32-bit word
 * {@code op | d << 8 | a << 12 | b << 16 | imm12 << 20} (imm12 signed); LDI is followed by a
 * 32-bit immediate word. There are 16 integer registers r0..r15 (16.16 fixed point where an
 * instruction says so) and 16 constants c0..c15 set by SET_CONST. See {@code docs/gpu.md} for
 * the instruction table and the inputs/outputs of fragment and compute shaders.
 *
 * <p>Robustness rules: out-of-range or misaligned LD reads 0, out-of-range ST is dropped, a jump
 * outside the program ends it, and an invocation stops after {@link #MAX_STEPS} instructions;
 * each of these counts as a fault. Nothing a guest writes can throw on the host.
 */
public final class Shader {
    public static final int END = 0, MOV = 1, LDI = 2, LDC = 3, ADD = 4, SUB = 5, MUL = 6, IMUL = 7, DIV = 8, AND = 9,
            OR = 10, XOR = 11, SHL = 12, SHR = 13, SAR = 14, MIN = 15, MAX = 16, ADDI = 17, SLT = 18, LD = 19, ST = 20,
            TEX = 21, CMUL = 22, CADD = 23, KILL = 24, BZ = 25, BNZ = 26;
    private static final int LAST_OP = BNZ;
    public static final int MAX_WORDS = 1024, MAX_STEPS = 1024, REGISTERS = 16, CONSTANTS = 16;

    /** Encodes one instruction; {@code imm} must fit in signed 12 bits. */
    public static int ins(int op, int d, int a, int b, int imm) {
        if (op < 0 || op > LAST_OP || ((d | a | b) & ~15) != 0 || imm < -2048 || imm > 2047) throw new IllegalArgumentException("bad instruction");
        return op | d << 8 | a << 12 | b << 16 | imm << 20;
    }

    /** Where an invocation reads memory, constants and the texture. */
    record Env(int[] vram, int[] consts, int texBase, int texW, int texH, boolean compute) { }

    /** Growable list of (word index, value) stores, applied after the invocations that made them. */
    static final class StoreLog {
        private long[] e = new long[16];
        private int n;

        void add(int word, int value) {
            if (n == e.length) e = Arrays.copyOf(e, 2 * n);
            e[n++] = (long) word << 32 | value & 0xFFFFFFFFL;
        }

        void applyTo(int[] vram) {
            for (int i = 0; i < n; i++) vram[(int) (e[i] >>> 32)] = (int) e[i];
            n = 0;
        }
    }

    /** Per-invocation state; one per compute unit, reused. */
    static final class Lane {
        final int[] r = new int[REGISTERS];
        boolean killed;
        int steps, faults;
        StoreLog log;

        void reset() {
            Arrays.fill(r, 0);
            killed = false;
            steps = faults = 0;
        }
    }

    private final int[] code;

    private Shader(int[] code) { this.code = code; }

    /** Copies and validates {@code words} instruction words starting at VRAM word {@code at} (already bounds-checked). */
    static Shader load(int[] vram, int at, int words) {
        int[] code = Arrays.copyOfRange(vram, at, at + words);
        for (int pc = 0; pc < words; pc++) {
            int op = code[pc] & 0xFF;
            if (op > LAST_OP) throw new IllegalArgumentException("unknown shader opcode " + op + " at word " + pc);
            if (op == LDI && ++pc == words) throw new IllegalArgumentException("LDI without immediate");
        }
        return new Shader(code);
    }

    /** Runs one invocation; results are left in {@code lane}. */
    void run(Lane lane, Env env) {
        int[] r = lane.r, vram = env.vram();
        int pc = 0;
        while (pc >= 0 && pc < code.length) {
            if (lane.steps == MAX_STEPS) {
                lane.faults++;
                return;
            }
            lane.steps++;
            int w = code[pc++], d = w >>> 8 & 15, a = r[w >>> 12 & 15], b = r[w >>> 16 & 15], imm = w >> 20;
            switch (w & 0xFF) {
                case END -> { return; }
                case MOV -> r[d] = a;
                case LDI -> {
                    if (pc == code.length) { // branched onto the final LDI's immediate
                        lane.faults++;
                        return;
                    }
                    r[d] = code[pc++];
                }
                case LDC -> r[d] = env.consts()[imm & 15];
                case ADD -> r[d] = a + b;
                case SUB -> r[d] = a - b;
                case MUL -> r[d] = (int) ((long) a * b >> 16);
                case IMUL -> r[d] = a * b;
                case DIV -> r[d] = b == 0 ? 0 : Math.clamp(((long) a << 16) / b, Integer.MIN_VALUE, Integer.MAX_VALUE);
                case AND -> r[d] = a & b;
                case OR -> r[d] = a | b;
                case XOR -> r[d] = a ^ b;
                case SHL -> r[d] = a << (b & 31);
                case SHR -> r[d] = a >>> (b & 31);
                case SAR -> r[d] = a >> (b & 31);
                case MIN -> r[d] = Math.min(a, b);
                case MAX -> r[d] = Math.max(a, b);
                case ADDI -> r[d] = a + imm;
                case SLT -> r[d] = a < b ? 1 : 0;
                case LD -> {
                    long addr = (a & 0xFFFFFFFFL) + 4L * imm;
                    if (addr >= 0 && addr % 4 == 0 && addr < 4L * vram.length) r[d] = vram[(int) (addr >>> 2)];
                    else {
                        r[d] = 0;
                        lane.faults++;
                    }
                }
                case ST -> {
                    long addr = (a & 0xFFFFFFFFL) + 4L * imm;
                    if (env.compute() && addr >= 0 && addr % 4 == 0 && addr < 4L * vram.length) lane.log.add((int) (addr >>> 2), r[d]);
                    else lane.faults++;
                }
                case TEX -> {
                    if (env.texW() == 0) {
                        r[d] = 0;
                        lane.faults++;
                    } else {
                        int tx = Math.floorMod((long) a * env.texW() >> 16, env.texW());
                        int ty = Math.floorMod((long) b * env.texH() >> 16, env.texH());
                        r[d] = vram[env.texBase() + ty * env.texW() + tx];
                    }
                }
                case CMUL -> r[d] = perChannel(a, b, true);
                case CADD -> r[d] = perChannel(a, b, false);
                case KILL -> {
                    lane.killed = true;
                    return;
                }
                case BZ -> { if (a == 0) pc += imm; }
                case BNZ -> { if (a != 0) pc += imm; }
                default -> { // only reachable by jumping into an LDI immediate
                    lane.faults++;
                    return;
                }
            }
        }
        if (pc != code.length) lane.faults++; // jumped outside the program
    }

    private static int perChannel(int a, int b, boolean multiply) {
        int out = 0;
        for (int sh = 0; sh < 32; sh += 8) {
            int x = a >>> sh & 0xFF, y = b >>> sh & 0xFF;
            out |= (multiply ? (x * y + 127) / 255 : Math.min(255, x + y)) << sh;
        }
        return out;
    }
}
