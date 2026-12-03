package io.github.alenewport.silicon.gpu;

import static io.github.alenewport.silicon.gpu.Gpu.*;
import static io.github.alenewport.silicon.gpu.Shader.*;
import static org.junit.jupiter.api.Assertions.*;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

class ShaderTest {
    static final int CODE = 0x40000, OUT = 0x50000, A = 0x60000, B = 0x70000, TARGET = 0x10000, TEX = 0x20000;

    final GpuDriver d = new GpuDriver(8, 8);

    /** Runs {@code code} once as a compute shader (1x1 grid). */
    void run1(Asm code) {
        int[] w = code.words();
        d.upload(CODE, w);
        d.cmd(OP_DISPATCH, CODE, w.length, 1, 1).finish();
    }

    int out(int i) { return d.peek(OUT + 4 * i); }

    @Property(tries = 200)
    void arithmeticMatchesItsDefinition(@ForAll int x, @ForAll int y) {
        GpuDriver g = new GpuDriver(8, 8);
        int[] ops = {ADD, SUB, MUL, IMUL, DIV, AND, OR, XOR, SHL, SHR, SAR, MIN, MAX, SLT, CMUL, CADD};
        Asm a = new Asm().ldi(1, x).ldi(2, y).ldi(15, OUT);
        for (int i = 0; i < ops.length; i++) a.op(ops[i], 3, 1, 2).st(3, 15, i);
        a.op(MOV, 4, 1, 0).st(4, 15, ops.length).addi(5, 1, -7).st(5, 15, ops.length + 1).end();
        int[] w = a.words();
        g.upload(CODE, w);
        g.cmd(OP_DISPATCH, CODE, w.length, 1, 1).finish();
        long q = y == 0 ? 0 : Math.clamp(((long) x << 16) / y, Integer.MIN_VALUE, Integer.MAX_VALUE);
        int[] expect = {x + y, x - y, (int) ((long) x * y >> 16), x * y, (int) q, x & y, x | y, x ^ y, x << y, x >>> y, x >> y,
                Math.min(x, y), Math.max(x, y), x < y ? 1 : 0, channels(x, y, true), channels(x, y, false), x, x - 7};
        for (int i = 0; i < expect.length; i++) assertEquals(expect[i], g.peek(OUT + 4 * i), "op #" + i);
        assertEquals(0, g.gpu.stats().faults());
    }

    static int channels(int x, int y, boolean mul) {
        int r = 0;
        for (int sh = 0; sh < 32; sh += 8) {
            int a = x >>> sh & 0xFF, b = y >>> sh & 0xFF;
            r |= (mul ? (a * b + 127) / 255 : Math.min(255, a + b)) << sh;
        }
        return r;
    }

    @Test
    void loopsConstantsAndStepLimit() {
        d.cmd(OP_SET_CONST, 3, 10);
        // r1 = sum of 1..c3 using a countdown loop
        Asm a = new Asm().ldc(2, 3).ldi(1, 0).ldi(15, OUT);
        int loop = a.pc();
        a.op(ADD, 1, 1, 2).addi(2, 2, -1).bnz(2, loop).st(1, 15, 0).end();
        run1(a);
        assertEquals(55, out(0));
        long instr = d.gpu.stats().instructions();
        assertEquals(3 + 3 * 10 + 2, instr);

        Asm spin = new Asm();
        spin.ldi(1, 1).bnz(1, 0);
        run1(spin);
        assertEquals(1, d.gpu.stats().faults(), "infinite loop stopped at MAX_STEPS");
        assertEquals(instr + MAX_STEPS, d.gpu.stats().instructions());
    }

    @Test
    void memoryFaultsAreContained() {
        Asm a = new Asm().ldi(1, (4 << 20) - 4).ld(2, 1, 1)     // past the end
                .ldi(3, 2).ld(4, 3, 0)                              // misaligned
                .ldi(5, -8).ld(6, 5, 0)                             // "negative" = huge unsigned
                .st(1, 1, 1)                                        // store past the end: dropped
                .ldi(15, OUT).st(2, 15, 0).st(4, 15, 1).st(6, 15, 2)
                .bz(0, 1000);                                       // jump out of the program
        d.upload(OUT, 9, 9, 9);
        run1(a);
        assertEquals(0, out(0));
        assertEquals(0, out(1));
        assertEquals(0, out(2));
        assertEquals(5, d.gpu.stats().faults());
    }

    @Test
    void invalidProgramsAreRejected() {
        d.upload(CODE, 0xFF);
        d.cmd(OP_DISPATCH, CODE, 1, 1, 1);
        d.gpu.tick(1000);
        assertEquals(ERR_SHADER, d.reg(ERROR));
        d.reg(CTRL, CTRL_RESET);
        d.upload(CODE, ins(LDI, 1, 0, 0, 0));
        d.cmd(OP_SET_SHADER, CODE, 1);
        d.gpu.tick(1000);
        assertEquals(ERR_SHADER, d.reg(ERROR), "LDI without its immediate");
        d.reg(CTRL, CTRL_RESET);
        d.cmd(OP_SET_SHADER, CODE, MAX_WORDS + 1);
        d.gpu.tick(1000);
        assertEquals(ERR_SHADER, d.reg(ERROR));
        d.reg(CTRL, CTRL_RESET);
        d.cmd(OP_DISPATCH, (4 << 20) - 4, 2, 1, 1);
        d.gpu.tick(1000);
        assertEquals(ERR_ADDRESS, d.reg(ERROR));
        d.reg(CTRL, CTRL_RESET);
        d.upload(CODE, 0);
        d.cmd(OP_DISPATCH, CODE, 1, 2048, 1024);
        d.gpu.tick(1000);
        assertEquals(ERR_ARGUMENT, d.reg(ERROR), "grid too large");
        d.reg(CTRL, CTRL_RESET);
        d.cmd(OP_SET_CONST, 16, 0);
        d.gpu.tick(1000);
        assertEquals(ERR_ARGUMENT, d.reg(ERROR));
        assertThrows(IllegalArgumentException.class, () -> ins(ADD, 16, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> ins(ADDI, 0, 0, 0, 2048));
    }

    @Test
    void branchOntoTheFinalImmediateFaults() {
        // BZ skips to word 2, the immediate of the LDI, which decodes as an LDI with nothing after it
        for (boolean par : new boolean[] {false, true}) {
            GpuDriver g = new GpuDriver(8, 8);
            g.gpu.setParallel(par);
            int[] code = {ins(BZ, 0, 3, 0, 1), ins(LDI, 0, 0, 0, 0), LDI};
            g.upload(CODE, code);
            g.cmd(OP_DISPATCH, CODE, code.length, 1, 1).finish();
            assertEquals(1, g.gpu.stats().faults());
        }
    }

    /** c[i] = a[i] + b[i] over n elements; constants c0..c2 hold the three array addresses. */
    static int[] vectorAdd() {
        return new Asm().ldi(3, 2).op(SHL, 4, 2, 3)
                .ldc(5, 0).op(ADD, 5, 5, 4).ld(6, 5, 0)
                .ldc(5, 1).op(ADD, 5, 5, 4).ld(7, 5, 0)
                .op(ADD, 6, 6, 7)
                .ldc(5, 2).op(ADD, 5, 5, 4).st(6, 5, 0)
                .end().words();
    }

    GpuDriver vectorAddRun(boolean parallel, int n) {
        GpuDriver g = new GpuDriver(8, 8);
        g.gpu.setParallel(parallel);
        int[] a = new int[n], b = new int[n];
        for (int i = 0; i < n; i++) {
            a[i] = i * 3;
            b[i] = 1_000_000 - i;
        }
        g.upload(A, a);
        g.upload(B, b);
        int[] code = vectorAdd();
        g.upload(CODE, code);
        g.cmd(OP_SET_CONST, 0, A).cmd(OP_SET_CONST, 1, B).cmd(OP_SET_CONST, 2, OUT).cmd(OP_DISPATCH, CODE, code.length, n, 1).finish();
        return g;
    }

    @Test
    void vectorAddAndCycleModel() {
        GpuDriver g = vectorAddRun(false, 64);
        for (int i = 0; i < 64; i++) assertEquals(1_000_000 + 2 * i, g.peek(OUT + 4 * i));
        int steps = 13; // instructions per invocation (LDI counts once)
        assertEquals(64L * steps, g.gpu.stats().instructions());
        assertEquals(64, g.gpu.stats().invocations());
        // 64 invocations = 4 waves of 16 = one wave per compute unit, all in parallel
        assertEquals(3 * 4 + (2 + 4) + DISPATCH_COST + steps, g.gpu.stats().cycles());
        assertEquals(4, g.reg(COMPUTE_UNITS));
        assertEquals(16, g.reg(LANES));
    }

    @Test
    void parallelModeIsBitIdentical() {
        for (int n : new int[] {1, 17, 1000, 5000}) {
            GpuDriver s = vectorAddRun(false, n), p = vectorAddRun(true, n);
            assertTrue(p.gpu.isParallel());
            assertArrayEquals(s.gpu.vram(), p.gpu.vram(), "n=" + n);
            assertEquals(s.gpu.stats(), p.gpu.stats());
        }
    }

    @Test
    void racingStoresResolveToHighestInvocation() {
        // every invocation stores its linear index to the same word
        int[] code = new Asm().ldi(15, OUT).st(2, 15, 0).end().words();
        for (boolean par : new boolean[] {false, true}) {
            GpuDriver g = new GpuDriver(8, 8);
            g.gpu.setParallel(par);
            g.upload(CODE, code);
            g.cmd(OP_DISPATCH, CODE, code.length, 100, 30).finish();
            assertEquals(2999, g.peek(OUT));
        }
    }

    @Test
    void fragmentShaderTexturesKillsAndCannotStore() {
        d.upload(TEX, 0xFF0000FF, 0xFF00FF00, 0xFFFF0000, 0x00000000); // 2x2: blue, green / red, transparent
        // colour = texel(u, v) * vertex colour; kill fully transparent texels; also try an illegal store
        int[] fs = new Asm().tex(6, 3, 4).bz(6, 6).op(CMUL, 2, 6, 2).ldi(15, OUT).end()
                .emit(ins(KILL, 0, 0, 0, 0)).words();
        assertEquals(7, fs.length);
        d.upload(CODE, fs);
        d.upload(CODE + 0x100, new Asm().st(0, 0, 0).end().words());
        // two triangles covering the target, u,v in 16.16 spanning the texture once
        int one = 1 << 16;
        int[] vb = {
                -one, -one, 0, 0xFFFFFFFF, 0, one, one, -one, 0, 0xFFFFFFFF, one, one, -one, one, 0, 0xFFFFFFFF, 0, 0,
                one, -one, 0, 0xFFFFFFFF, one, one, one, one, 0, 0xFFFFFFFF, one, 0, -one, one, 0, 0xFFFFFFFF, 0, 0};
        d.upload(0x30000, vb);
        d.cmd(OP_SET_TARGET, TARGET, 8, 8).cmd(OP_CLEAR, 0x123456).cmd(OP_SET_TEXTURE, TEX, 2, 2)
                .cmd(OP_SET_SHADER, CODE, fs.length).cmd(OP_DRAW, 0x30000, 6).finish();
        int px00 = d.peek(TARGET), px70 = d.peek(TARGET + 4 * 7), px07 = d.peek(TARGET + 4 * 56), px77 = d.peek(TARGET + 4 * 63);
        assertEquals(0xFF0000FF, px00, "top-left texel");
        assertEquals(0xFF00FF00, px70);
        assertEquals(0xFFFF0000, px07);
        assertEquals(0x123456, px77, "killed fragments leave the target untouched");
        assertEquals(64, d.gpu.stats().invocations());
        assertEquals(64 - 16, d.gpu.stats().pixels() - 64);
        d.cmd(OP_SET_SHADER, CODE + 0x100, 2).cmd(OP_DRAW, 0x30000, 3).finish();
        assertTrue(d.gpu.stats().faults() > 0, "fragment shaders may not store");
        d.cmd(OP_SET_SHADER, 0, 0).finish();
    }
}
