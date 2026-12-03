package io.github.alenewport.silicon.gpu;

import static io.github.alenewport.silicon.gpu.Gpu.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.machine.Stateful;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class Gpu3dTest {
    static final int TARGET = 0x10000, DEPTH = 0x20000, VB = 0x30000;

    static int fx(double d) { return (int) Math.round(d * 65536); }

    static int[] coverage(Raster.Vertex a, Raster.Vertex b, Raster.Vertex c, int w, int h, int[] into) {
        Raster r = Raster.setup(a, b, c, w, h, false, false);
        if (r == null) return into;
        Raster.Fragments f = new Raster.Fragments();
        r.scan(r.minY, r.maxY, f);
        for (int i = 0; i < f.count; i++) into[f.y[i] * w + f.x[i]]++;
        return into;
    }

    static Raster.Vertex v(long x, long y) { return new Raster.Vertex(x, y, 0, 0, 0, 0); }

    @Property(tries = 300)
    void sharedEdgesCoverEachPixelExactlyOnce(@ForAll @IntRange(min = -40, max = 300) int x0, @ForAll @IntRange(min = -40, max = 300) int y0,
                                              @ForAll @IntRange(min = -40, max = 300) int x1, @ForAll @IntRange(min = -40, max = 300) int y1,
                                              @ForAll @IntRange(min = -40, max = 300) int x2, @ForAll @IntRange(min = -40, max = 300) int y2,
                                              @ForAll @IntRange(min = -40, max = 300) int x3, @ForAll @IntRange(min = -40, max = 300) int y3) {
        // 28.4 subpixel coordinates; triangles (p0,p1,p2) and (p0,p2,p3) share the edge p0-p2
        Raster.Vertex p0 = v(x0, y0), p1 = v(x1, y1), p2 = v(x2, y2), p3 = v(x3, y3);
        int[] cov = coverage(p0, p2, p3, 16, 16, coverage(p0, p1, p2, 16, 16, new int[256]));
        long s1 = side(p0, p2, p1), s3 = side(p0, p2, p3);
        if (s1 != 0 && s3 != 0 && (s1 > 0) != (s3 > 0)) // p1 and p3 on opposite sides: no overlap
            for (int c : cov) assertTrue(c <= 1, "pixel covered twice");
        // winding and vertex order do not change coverage
        assertArrayEquals(coverage(p0, p1, p2, 16, 16, new int[256]), coverage(p2, p1, p0, 16, 16, new int[256]));
        assertArrayEquals(coverage(p0, p1, p2, 16, 16, new int[256]), coverage(p1, p2, p0, 16, 16, new int[256]));
    }

    static long side(Raster.Vertex a, Raster.Vertex b, Raster.Vertex p) { return (b.x() - a.x()) * (p.y() - a.y()) - (b.y() - a.y()) * (p.x() - a.x()); }

    @Test
    void squareSplitInTwoCoversEveryPixelOnce() {
        Raster.Vertex a = v(0, 0), b = v(160, 0), c = v(160, 160), d = v(0, 160);
        int[] cov = coverage(a, c, d, 10, 10, coverage(a, b, c, 10, 10, new int[100]));
        for (int n : cov) assertEquals(1, n);
        // a triangle covering exactly pixel (0,0)'s centre on its top and left edges includes it,
        // the same centre on a bottom/right edge does not
        assertEquals(1, coverage(v(8, 8), v(40, 8), v(8, 40), 4, 4, new int[16])[0]);
        assertEquals(0, coverage(v(-24, 8), v(8, 8), v(8, -24), 4, 4, new int[16])[0]);
    }

    @Test
    void triangleInterpolatesColoursAndFlatUsesFirstVertex() {
        GpuDriver d = new GpuDriver(16, 16);
        d.cmd(OP_SET_TARGET, TARGET, 16, 16).cmd(OP_CLEAR, 0)
                .cmd(OP_TRIANGLE, 0, 0, 0xFF0000, 16, 0, 0x00FF00, 0, 16, 0x0000FF).finish();
        int c00 = d.peek(TARGET);
        assertTrue((c00 >>> 16 & 0xFF) > 220 && (c00 >>> 8 & 0xFF) < 20, Integer.toHexString(c00));
        int c = d.peek(TARGET + 4 * (0 * 16 + 14));
        assertTrue((c >>> 8 & 0xFF) > 200, "near the green corner: " + Integer.toHexString(c));
        assertEquals(0, d.peek(TARGET + 4 * (15 * 16 + 15)), "outside");
        assertEquals(120, d.gpu.stats().pixels() - 256, "16x16 right triangle without the diagonal");
        d.cmd(OP_SET_STATE, STATE_FLAT).cmd(OP_TRIANGLE, 0, 16, 0x0000FF, 16, 0, 0x00FF00, 16, 16, 0xFF0000).finish();
        assertEquals(0x0000FF, d.peek(TARGET + 4 * (15 * 16 + 15)));
        assertEquals(0x0000FF, d.peek(TARGET + 4 * (8 * 16 + 14)));
        assertEquals(2, d.gpu.stats().triangles());
    }

    GpuDriver scene() {
        GpuDriver d = new GpuDriver(16, 16);
        d.cmd(OP_SET_TARGET, TARGET, 16, 16).cmd(OP_SET_DEPTH, DEPTH).cmd(OP_CLEAR, 0).cmd(OP_CLEAR_DEPTH, fx(1));
        return d;
    }

    /** Uploads triangles given as (x, y, z, colour) per vertex in 16.16 NDC. */
    static int[] tri(double[] xyz, int color) {
        int[] out = new int[18];
        for (int k = 0; k < 3; k++) {
            out[6 * k] = fx(xyz[3 * k]);
            out[6 * k + 1] = fx(xyz[3 * k + 1]);
            out[6 * k + 2] = fx(xyz[3 * k + 2]);
            out[6 * k + 3] = color;
        }
        return out;
    }

    static final double[] CCW = {-1, -1, 0, 1, -1, 0, -1, 1, 0}; // lower-left half, counter-clockwise in NDC

    @Test
    void identityTransformMapsNdcToViewportWithYUp() {
        GpuDriver d = scene();
        d.upload(VB, tri(CCW, 0xAA));
        d.cmd(OP_DRAW, VB, 3).finish();
        assertEquals(0xAA, d.peek(TARGET + 4 * (15 * 16)), "NDC (-1,-1) is the bottom-left pixel");
        assertEquals(0, d.peek(TARGET + 4 * 15), "top-right half empty");
        assertEquals(1, d.gpu.stats().triangles());
        // viewport restricted to the right half
        d.cmd(OP_CLEAR, 0).cmd(OP_SET_VIEWPORT, 8, 0, 8, 16).cmd(OP_DRAW, VB, 3).finish();
        assertEquals(0, d.peek(TARGET + 4 * (15 * 16)));
        assertEquals(0xAA, d.peek(TARGET + 4 * (15 * 16 + 8)));
    }

    @Test
    void backFaceCullingAndDepthTest() {
        GpuDriver d = scene();
        double[] cw = {-1, -1, 0, -1, 1, 0, 1, -1, 0};
        d.upload(VB, tri(cw, 0xBB));
        d.cmd(OP_DRAW, VB, 3).finish();
        assertEquals(0xBB, d.peek(TARGET + 4 * (15 * 16)), "no culling: both windings drawn");
        d.cmd(OP_CLEAR, 0).cmd(OP_SET_STATE, STATE_CULL_BACK).cmd(OP_DRAW, VB, 3).finish();
        assertEquals(0, d.peek(TARGET + 4 * (15 * 16)), "clockwise culled");

        double[] near = {-1, -1, -0.5, 1, -1, -0.5, -1, 1, -0.5}, far = {-1, -1, 0.5, 1, -1, 0.5, -1, 1, 0.5};
        int[] vb = new int[36];
        System.arraycopy(tri(near, 0x11), 0, vb, 0, 18);
        System.arraycopy(tri(far, 0x22), 0, vb, 18, 18);
        d.upload(VB, vb);
        d.cmd(OP_SET_STATE, STATE_DEPTH).cmd(OP_DRAW, VB, 6).finish();
        assertEquals(0x11, d.peek(TARGET + 4 * (15 * 16)), "far triangle drawn later fails the depth test");
        assertEquals(fx(-0.5), d.peek(DEPTH + 4 * (15 * 16)));
        d.cmd(OP_SET_STATE, 0).cmd(OP_DRAW, VB, 6).finish();
        assertEquals(0x22, d.peek(TARGET + 4 * (15 * 16)), "without depth test the last triangle wins");
    }

    @Test
    void perspectiveProjectionAndDroppedTriangles() {
        GpuDriver d = scene();
        // projection: x' = x, y' = y, z' = z, w' = -z (camera looks down -z, as OpenGL)
        int[] proj = {fx(1), 0, 0, 0, 0, fx(1), 0, 0, 0, 0, fx(1), 0, 0, 0, fx(-1), 0};
        int[] p = new int[17];
        p[0] = MATRIX_PROJECTION;
        System.arraycopy(proj, 0, p, 1, 16);
        d.cmd(OP_SET_MATRIX, p);
        double[] atDepth2 = {-1, -1, -2, 1, -1, -2, -1, 1, -2}; // projects to half size
        d.upload(VB, tri(atDepth2, 0xCC));
        d.cmd(OP_DRAW, VB, 3).finish();
        assertEquals(0xCC, d.peek(TARGET + 4 * (11 * 16 + 4)), "(-0.5,-0.5) NDC corner");
        assertEquals(0, d.peek(TARGET + 4 * (15 * 16)), "shrunk by perspective");
        long before = d.gpu.stats().triangles();
        double[] behind = {-1, -1, 1, 1, -1, -2, -1, 1, -2};    // one vertex behind the eye (w < 0)
        d.upload(VB, tri(behind, 0xDD));
        d.cmd(OP_DRAW, VB, 3).finish();
        assertEquals(before, d.gpu.stats().triangles(), "dropped, not clipped");
    }

    @Test
    void rejectsBadDrawArguments() {
        GpuDriver d = scene();
        d.cmd(OP_DRAW, VB, 4);
        d.gpu.tick(1000);
        assertEquals(ERR_ARGUMENT, d.reg(ERROR));
        d.reg(CTRL, CTRL_RESET);
        d.cmd(OP_DRAW, (4 << 20) - 24, 6);
        d.gpu.tick(1000);
        assertEquals(ERR_ADDRESS, d.reg(ERROR));
        d.reg(CTRL, CTRL_RESET);
        int[] badSlot = new int[17];
        badSlot[0] = 2;
        d.cmd(OP_SET_MATRIX, badSlot);
        d.gpu.tick(1000);
        assertEquals(ERR_ARGUMENT, d.reg(ERROR));
        d.reg(CTRL, CTRL_RESET);
        d.cmd(OP_SET_VIEWPORT, 0, 0, 0, 10);
        d.gpu.tick(1000);
        assertEquals(ERR_ARGUMENT, d.reg(ERROR));
        d.reg(CTRL, CTRL_RESET);
        d.cmd(OP_SET_DEPTH, (4 << 20) - 16).cmd(OP_SET_STATE, STATE_DEPTH).cmd(OP_DRAW, VB, 0);
        d.gpu.tick(1000);
        assertEquals(ERR_ADDRESS, d.reg(ERROR), "depth buffer must fit the target");
    }

    /** Queues a depth-tested, shaded DRAW of random triangles on a w x h target (up to 320 x 240). */
    static GpuDriver shadedDraw(int w, int h, int triangles, int[] shader) {
        int target = 0x100000, depth = 0x200000, vb = 0x300000, code = 0x3F0000;
        GpuDriver d = new GpuDriver(16, 16);
        d.cmd(OP_SET_TARGET, target, w, h).cmd(OP_SET_DEPTH, depth).cmd(OP_CLEAR, 0).cmd(OP_CLEAR_DEPTH, fx(1));
        d.upload(code, shader);
        d.cmd(OP_SET_SHADER, code, shader.length).cmd(OP_SET_STATE, STATE_DEPTH);
        java.util.Random rnd = new java.util.Random(7);
        double[] xyz = new double[9];
        for (int t = 0; t < triangles; t++) {
            for (int i = 0; i < 9; i++) xyz[i] = i % 3 == 2 ? rnd.nextDouble() * 1.8 - 0.9 : rnd.nextDouble() * 2.4 - 1.2;
            d.upload(vb + 72 * t, tri(xyz, rnd.nextInt()));
        }
        return d.cmd(OP_DRAW, vb, 3 * triangles);
    }

    @Test
    void drawRunsInCreditSizedPiecesWithTheSameResult() {
        int[] xorShader = {Shader.ins(Shader.XOR, 2, 2, 0, 0), Shader.ins(Shader.END, 0, 0, 0, 0)};
        GpuDriver whole = shadedDraw(64, 160, 60, xorShader), pieces = shadedDraw(64, 160, 60, xorShader);
        whole.gpu.tick(1L << 40);
        assertFalse(whole.gpu.isBusy());
        assertEquals(60, whole.gpu.stats().triangles(), "random triangles all on screen");

        Gpu g = pieces.gpu;
        while (g.stats().commands() < 6) g.tick(50); // up to the DRAW
        int drawAt = (int) pieces.reg(RING_HEAD);
        Stateful.State mid = null;
        int ticks = 0;
        while (g.isBusy()) {
            long before = g.stats().triangles();
            g.tick(50);
            ticks++;
            assertTrue(g.stats().triangles() - before <= 1, "a 50-cycle tick sets up at most one 76-cycle triangle");
            if (g.isBusy() && g.stats().commands() == 6) assertEquals(drawAt, pieces.reg(RING_HEAD), "HEAD stays on the DRAW in flight");
            if (ticks == 100) mid = g.saveState(null);
        }
        assertTrue(ticks > 1000, "ran over many ticks: " + ticks);
        assertArrayEquals(whole.gpu.vram(), g.vram());
        assertEquals(whole.gpu.stats(), g.stats(), "same cycles and counters");

        int[] done = g.vram().clone();
        g.restoreState(mid); // mid-draw: the cursor is part of the state
        assertTrue(g.isBusy());
        while (g.isBusy()) g.tick(1000);
        assertArrayEquals(done, g.vram());
        assertEquals(whole.gpu.stats(), g.stats());
    }

    @Test
    void hugeDrawDoesNotHoldTheHostInOneTick() {
        // thousands of full-target triangles with a shader at the step limit: hours if run whole
        int[] slow = {Shader.ins(Shader.LDI, 1, 0, 0, 0), 1000, Shader.ins(Shader.ADDI, 1, 1, 0, -1), Shader.ins(Shader.BNZ, 0, 1, 0, -2),
                Shader.ins(Shader.END, 0, 0, 0, 0)};
        GpuDriver d = shadedDraw(320, 240, 5000, slow);
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(10), () -> {
            for (int i = 0; i < 1000; i++) d.gpu.tick(1000);
        });
        assertTrue(d.gpu.isBusy());
        assertTrue(d.gpu.stats().triangles() < 5000);
    }

    @Test
    void matrixMultiplySaturates() {
        int[] big = new int[16];
        java.util.Arrays.fill(big, Integer.MAX_VALUE);
        int[] r = Gpu.multiply(big, big);
        assertEquals(Integer.MAX_VALUE, r[0]);
        int[] id = {fx(1), 0, 0, 0, 0, fx(1), 0, 0, 0, 0, fx(1), 0, 0, 0, 0, fx(1)};
        int[] m = new int[16];
        for (int i = 0; i < 16; i++) m[i] = fx(i - 7.25);
        assertArrayEquals(m, Gpu.multiply(id, m));
        assertArrayEquals(m, Gpu.multiply(m, id));
    }
}
