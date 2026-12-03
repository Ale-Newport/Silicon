package io.github.alenewport.silicon.gpu;

import static io.github.alenewport.silicon.gpu.Shader.*;

import java.util.Arrays;

/** Tiny host-side assembler for shader bytecode, used by the test programs. */
final class Asm {
    private int[] code = new int[0];

    int pc() { return code.length; }

    Asm emit(int... words) {
        int n = code.length;
        code = Arrays.copyOf(code, n + words.length);
        System.arraycopy(words, 0, code, n, words.length);
        return this;
    }

    Asm op(int op, int d, int a, int b) { return emit(ins(op, d, a, b, 0)); }
    Asm ldi(int d, int value) { return emit(ins(LDI, d, 0, 0, 0), value); }
    Asm ldc(int d, int c) { return emit(ins(LDC, d, 0, 0, c)); }
    Asm addi(int d, int a, int imm) { return emit(ins(ADDI, d, a, 0, imm)); }
    Asm ld(int d, int a, int imm) { return emit(ins(LD, d, a, 0, imm)); }
    Asm st(int value, int a, int imm) { return emit(ins(ST, value, a, 0, imm)); }
    Asm tex(int d, int u, int v) { return emit(ins(TEX, d, u, v, 0)); }
    /** Branch to absolute word {@code target} if r[a] != 0. */
    Asm bnz(int a, int target) { return emit(ins(BNZ, 0, a, 0, target - pc() - 1)); }
    Asm bz(int a, int target) { return emit(ins(BZ, 0, a, 0, target - pc() - 1)); }
    Asm end() { return emit(ins(END, 0, 0, 0, 0)); }

    int[] words() { return code.clone(); }
}
