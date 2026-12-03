package io.github.alenewport.silicon.gpu;

import static io.github.alenewport.silicon.gpu.Gpu.*;
import static io.github.alenewport.silicon.gpu.Shader.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Example programs that drive the GPU only through MMIO, as guest code will, checked against
 * golden images. Every program runs in sequential and parallel mode, which must agree exactly.
 */
class GpuProgramsTest {
    static final int TARGET = 0x10000, TARGET2 = 0x18000, DEPTH = 0x20000, TEX = 0x28000, VB = 0x30000, CODE = 0x38000;

    record Result(int[] image, Gpu.Stats stats) { }

    static Result both(Function<Boolean, Result> program) {
        Result seq = program.apply(false), par = program.apply(true);
        assertArrayEquals(seq.image(), par.image(), "parallel image differs");
        assertEquals(seq.stats(), par.stats(), "parallel counters differ");
        return seq;
    }

    static GpuDriver driver(int w, int h, boolean parallel) {
        GpuDriver d = new GpuDriver(w, h);
        d.gpu.setParallel(parallel);
        return d;
    }

    static int fx(double v) { return (int) Math.round(v * 65536); }

    // ---- 2D drawing ----

    static Result drawing2d(boolean parallel) {
        GpuDriver d = driver(64, 48, parallel);
        d.cmd(OP_SET_TARGET, TARGET, 64, 48).cmd(OP_CLEAR, 0x101830)
                .cmd(OP_FILL_RECT, 4, 4, 24, 16, 0xC04040).cmd(OP_RECT, 2, 2, 28, 20, 0xFFFFFF);
        for (int k = 0; k < 12; k++) {
            double a = k * Math.PI / 6;
            d.cmd(OP_LINE, 46, 24, 46 + (int) Math.round(16 * StrictMath.cos(a)), 24 + (int) Math.round(16 * StrictMath.sin(a)),
                    0x00FF00 + k * 0x150000);
        }
        d.cmd(OP_TRIANGLE, 6, 44, 0xFFFF00, 30, 26, 0x00FFFF, 30, 44, 0xFF00FF);
        for (int x = 34; x < 62; x += 3) d.cmd(OP_PIXEL, x, 45, 0xFFFFFF);
        return new Result(d.showFrame(), d.gpu.stats());
    }

    @Test
    void drawing2d() throws IOException {
        Result r = both(GpuProgramsTest::drawing2d);
        Golden.check("drawing2d", 64, 48, r.image());
    }

    // ---- sprites ----

    /** 16x8 atlas: a ball with transparent corners (x 0..7) and an opaque brick (x 8..15). */
    static int[] atlas() {
        int[] t = new int[16 * 8];
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 8; x++) {
                double dx = x - 3.5, dy = y - 3.5;
                boolean in = dx * dx + dy * dy <= 13;
                t[y * 16 + x] = in ? 0xFF000000 | (255 - 20 * y) << 16 | (120 + 15 * x) << 8 | 40 : 0;
                boolean mortar = y == 7 || (y < 4 ? x == 7 : x == 3);
                t[y * 16 + 8 + x] = mortar ? 0xFFC8C8C8 : 0xFFA0402A;
            }
        return t;
    }

    static Result sprites(boolean parallel) {
        GpuDriver d = driver(64, 48, parallel);
        d.upload(TEX, atlas());
        d.cmd(OP_SET_TARGET, TARGET, 64, 48).cmd(OP_CLEAR, 0x6090E0).cmd(OP_SET_TEXTURE, TEX, 16, 8);
        for (int x = 0; x < 64; x += 8) d.cmd(OP_BLIT, 8, 0, 8, 8, x, 40, 0);
        for (int x = 16; x < 48; x += 8) d.cmd(OP_BLIT, 8, 0, 8, 8, x, 32, 0);
        int[][] balls = {{5, 10}, {20, 25}, {-3, 20}, {60, 5}, {30, 28}};
        for (int[] b : balls) d.cmd(OP_BLIT, 0, 0, 8, 8, b[0], b[1], BLIT_TRANSPARENT);
        return new Result(d.showFrame(), d.gpu.stats());
    }

    @Test
    void sprites() throws IOException {
        Result r = both(GpuProgramsTest::sprites);
        Golden.check("sprites", 64, 48, r.image());
    }

    // ---- animation: double-buffered frames flipped at vsync ----

    static Result animation(boolean parallel) {
        GpuDriver d = driver(32, 24, parallel);
        d.upload(TEX, atlas());
        d.cmd(OP_SET_TARGET, TARGET, 32, 24).cmd(OP_SET_TEXTURE, TEX, 16, 8);
        int[] heights = {0, 8, 12, 8};
        int[][] frames = new int[4][];
        for (int f = 0; f < 4; f++) {
            d.cmd(OP_CLEAR, 0x202040).cmd(OP_FILL_RECT, 0, 22, 32, 2, 0x40A040)
                    .cmd(OP_BLIT, 0, 0, 8, 8, 2 + 7 * f, 14 - heights[f], BLIT_TRANSPARENT);
            frames[f] = d.showFrame();
            assertEquals(f % 2 == 0 ? 1 : 0, d.fb.frontPage(), "pages alternate");
        }
        return new Result(Golden.strip(32, 24, frames), d.gpu.stats());
    }

    @Test
    void animation() throws IOException {
        Result r = both(GpuProgramsTest::animation);
        Golden.check("animation", 128, 24, r.image());
    }

    // ---- a triangle through the 3D pipeline ----

    static Result triangle(boolean parallel) {
        GpuDriver d = driver(48, 48, parallel);
        d.upload(VB, fx(-0.9), fx(-0.8), 0, 0xFFFF0000, 0, 0,
                fx(0.85), fx(-0.6), 0, 0xFF00FF00, 0, 0,
                fx(-0.1), fx(0.9), 0, 0xFF0000FF, 0, 0);
        d.cmd(OP_SET_TARGET, TARGET, 48, 48).cmd(OP_CLEAR, 0).cmd(OP_DRAW, VB, 3);
        return new Result(d.showFrame(), d.gpu.stats());
    }

    @Test
    void triangle() throws IOException {
        Result r = both(GpuProgramsTest::triangle);
        assertEquals(1, r.stats().triangles());
        Golden.check("triangle", 48, 48, r.image());
    }

    // ---- rotating cube: matrices, perspective, culling, depth buffer, fragment shader ----

    /** 36 vertices of a unit cube, counter-clockwise from outside, coloured by corner (RGB cube). */
    static int[] cube() {
        int[] vb = new int[36 * VERTEX_WORDS];
        int n = 0;
        int[][] square = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
        for (int axis = 0; axis < 3; axis++)
            for (int s = -1; s <= 1; s += 2) {
                int[][] q = new int[4][3];
                for (int k = 0; k < 4; k++) {
                    int[] c = square[s > 0 ? k : 3 - k];
                    q[k][axis] = s;
                    q[k][(axis + 1) % 3] = c[0];
                    q[k][(axis + 2) % 3] = c[1];
                }
                for (int k : new int[] {0, 1, 2, 0, 2, 3}) {
                    int[] p = q[k];
                    vb[n++] = p[0] << 16;
                    vb[n++] = p[1] << 16;
                    vb[n++] = p[2] << 16;
                    vb[n++] = 0xFF000000 | (p[0] > 0 ? 0xFF0000 : 0x200000) | (p[1] > 0 ? 0xFF00 : 0x2000) | (p[2] > 0 ? 0xFF : 0x20);
                    vb[n++] = 0;
                    vb[n++] = 0;
                }
            }
        return vb;
    }

    static int[] matrixCommand(int slot, double[] m) {
        int[] a = new int[17];
        a[0] = slot;
        for (int i = 0; i < 16; i++) a[1 + i] = fx(m[i]);
        return a;
    }

    static double[] mul(double[] p, double[] q) {
        double[] r = new double[16];
        for (int i = 0; i < 4; i++)
            for (int j = 0; j < 4; j++)
                for (int k = 0; k < 4; k++) r[4 * i + j] += p[4 * i + k] * q[4 * k + j];
        return r;
    }

    static Result cube(boolean parallel) {
        GpuDriver d = driver(48, 48, parallel);
        d.upload(VB, cube());
        int[] shader = new Asm().ldc(6, 0).op(CMUL, 2, 2, 6).end().words(); // tint by constant c0
        d.upload(CODE, shader);
        double f = 1 / StrictMath.tan(Math.toRadians(30)), near = 1, far = 10;
        double[] proj = {f, 0, 0, 0, 0, f, 0, 0, 0, 0, (far + near) / (near - far), 2 * far * near / (near - far), 0, 0, -1, 0};
        d.cmd(OP_SET_TARGET, TARGET, 48, 48).cmd(OP_SET_DEPTH, DEPTH).cmd(OP_SET_STATE, STATE_DEPTH | STATE_CULL_BACK)
                .cmd(OP_SET_MATRIX, matrixCommand(MATRIX_PROJECTION, proj))
                .cmd(OP_SET_CONST, 0, 0xFFF0E0D0).cmd(OP_SET_SHADER, CODE, shader.length);
        int[][] frames = new int[4][];
        for (int t = 0; t < 4; t++) {
            double ay = Math.toRadians(25 * t + 20), ax = Math.toRadians(20 + 10 * t);
            double cy = StrictMath.cos(ay), sy = StrictMath.sin(ay), cx = StrictMath.cos(ax), sx = StrictMath.sin(ax);
            double[] rotY = {cy, 0, sy, 0, 0, 1, 0, 0, -sy, 0, cy, 0, 0, 0, 0, 1};
            double[] rotX = {1, 0, 0, 0, 0, cx, -sx, 0, 0, sx, cx, 0, 0, 0, 0, 1};
            double[] move = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, -5, 0, 0, 0, 1};
            d.cmd(OP_SET_MATRIX, matrixCommand(MATRIX_MODELVIEW, mul(move, mul(rotX, rotY))))
                    .cmd(OP_CLEAR, 0x101010).cmd(OP_CLEAR_DEPTH, 0x7FFFFFFF).cmd(OP_DRAW, VB, 36);
            frames[t] = d.showFrame();
        }
        return new Result(Golden.strip(48, 48, frames), d.gpu.stats());
    }

    @Test
    void rotatingCube() throws IOException {
        Result r = both(GpuProgramsTest::cube);
        // per frame 12 triangles are submitted; back faces are culled, so at most 3 faces (6 triangles) remain
        assertTrue(r.stats().triangles() <= 4 * 6 && r.stats().triangles() >= 4 * 4, "triangles " + r.stats().triangles());
        assertTrue(r.stats().invocations() > 0);
        Golden.check("cube", 4 * 48, 48, r.image());
    }

    // ---- compute: 3x3 box blur over a VRAM image ----

    /** Box blur with edge clamping. Constants: c0 source, c1 destination, c2 width, c3 height. */
    static int[] blurShader() {
        Asm a = new Asm().ldc(13, 2).ldc(14, 3).ldi(3, 8).ldi(5, -1);
        int loopY = a.pc();
        a.ldi(6, -1);
        int loopX = a.pc();
        a.op(ADD, 7, 0, 6).op(MAX, 7, 7, 15).addi(8, 13, -1).op(MIN, 7, 7, 8)     // sx = clamp(x + dx)
                .op(ADD, 9, 1, 5).op(MAX, 9, 9, 15).addi(8, 14, -1).op(MIN, 9, 9, 8) // sy = clamp(y + dy)
                .op(IMUL, 9, 9, 13).op(ADD, 9, 9, 7).op(ADD, 9, 9, 9).op(ADD, 9, 9, 9)
                .ldc(8, 0).op(ADD, 9, 9, 8).ld(9, 9, 0)                                // texel
                .ldi(8, 0xFF)
                .op(AND, 7, 9, 8).op(ADD, 12, 12, 7)
                .op(SHR, 9, 9, 3).op(AND, 7, 9, 8).op(ADD, 11, 11, 7)
                .op(SHR, 9, 9, 3).op(AND, 7, 9, 8).op(ADD, 10, 10, 7)
                .addi(6, 6, 1).addi(4, 6, -2).bnz(4, loopX)
                .addi(5, 5, 1).addi(4, 5, -2).bnz(4, loopY)
                .ldi(4, 9 << 16).op(DIV, 10, 10, 4).op(DIV, 11, 11, 4).op(DIV, 12, 12, 4)
                .ldi(4, 16).op(SHL, 10, 10, 4).op(SHL, 11, 11, 3).op(OR, 10, 10, 11).op(OR, 10, 10, 12)
                .ldi(4, 0xFF000000).op(OR, 10, 10, 4)
                .op(ADD, 4, 2, 2).op(ADD, 4, 4, 4).ldc(8, 1).op(ADD, 4, 4, 8).st(10, 4, 0)
                .end();
        return a.words();
    }

    static int[] referenceBlur(int[] src, int w, int h) {
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0;
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int c = src[Math.clamp(y + dy, 0, h - 1) * w + Math.clamp(x + dx, 0, w - 1)];
                        r += c >>> 16 & 0xFF;
                        g += c >>> 8 & 0xFF;
                        b += c & 0xFF;
                    }
                out[y * w + x] = 0xFF000000 | r / 9 << 16 | g / 9 << 8 | b / 9;
            }
        return out;
    }

    static Result blur(boolean parallel) {
        GpuDriver d = driver(32, 32, parallel);
        int[] code = blurShader();
        d.upload(CODE, code);
        d.cmd(OP_SET_TARGET, TARGET, 32, 32).cmd(OP_CLEAR, 0xFF000000).cmd(OP_FILL_RECT, 8, 8, 12, 12, 0xFFFFFFFF)
                .cmd(OP_LINE, 0, 31, 31, 0, 0xFFFF2020).cmd(OP_PIXEL, 26, 26, 0xFF20FF20);
        int[] source = d.showFrame();
        d.cmd(OP_SET_CONST, 0, TARGET).cmd(OP_SET_CONST, 1, TARGET2).cmd(OP_SET_CONST, 2, 32).cmd(OP_SET_CONST, 3, 32)
                .cmd(OP_DISPATCH, CODE, code.length, 32, 32).cmd(OP_SET_TARGET, TARGET2, 32, 32);
        int[] blurred = d.showFrame();
        assertArrayEquals(referenceBlur(source, 32, 32), blurred, "GPU blur matches the host reference");
        assertEquals(0, d.gpu.stats().faults());
        return new Result(Golden.strip(32, 32, source, blurred), d.gpu.stats());
    }

    @Test
    void computeBlur() throws IOException {
        Result r = both(GpuProgramsTest::blur);
        assertEquals(32 * 32, r.stats().invocations());
        Golden.check("blur", 64, 32, r.image());
    }

    // ---- compute: large vector add ----

    @Test
    void computeVectorAdd() {
        int n = 20_000;
        long[] cycles = new long[2];
        for (int mode = 0; mode < 2; mode++) {
            GpuDriver d = driver(8, 8, mode == 1);
            int[] a = new int[n], b = new int[n];
            for (int i = 0; i < n; i++) {
                a[i] = i * 7 - 3;
                b[i] = i ^ 0x5A5A;
            }
            d.upload(0x100000, a);
            d.upload(0x200000, b);
            int[] code = ShaderTest.vectorAdd();
            d.upload(CODE, code);
            d.cmd(OP_SET_CONST, 0, 0x100000).cmd(OP_SET_CONST, 1, 0x200000).cmd(OP_SET_CONST, 2, 0x300000)
                    .cmd(OP_DISPATCH, CODE, code.length, n, 1).finish();
            for (int i = 0; i < n; i++) assertEquals(a[i] + b[i], d.gpu.vram()[0x300000 / 4 + i]);
            cycles[mode] = d.gpu.stats().cycles();
        }
        assertEquals(cycles[0], cycles[1]);
        // 20000 / 16 = 1250 waves over 4 units: the busiest unit runs 313 waves of 13 instructions
        assertEquals(3 * 4 + 6 + DISPATCH_COST + 313 * 13, cycles[0]);
    }
}
