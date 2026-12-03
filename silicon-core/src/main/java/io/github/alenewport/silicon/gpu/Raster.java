package io.github.alenewport.silicon.gpu;

/**
 * Edge-function triangle rasterizer. Vertex positions are screen coordinates in 28.4 fixed point
 * (y down); pixels are sampled at their centres. Shared edges follow the top-left rule, so
 * adjacent triangles cover each pixel exactly once. Attributes are interpolated linearly in screen
 * space with 16.16 barycentric weights.
 */
final class Raster {
    /** Screen-space vertex. {@code z} is 16.16 NDC depth, {@code u, v} are 16.16 texture coordinates. */
    record Vertex(long x, long y, int z, int color, int u, int v) { }

    /** Fragments produced by one scan, structure-of-arrays; reused between scans. */
    static final class Fragments {
        int count;
        int[] x = new int[0], y = x, z = x, color = x, u = x, v = x;

        void ensure(int n) {
            if (x.length >= n) return;
            x = new int[n];
            y = new int[n];
            z = new int[n];
            color = new int[n];
            u = new int[n];
            v = new int[n];
        }

        /** Copies fragment {@code from} to slot {@code to} (compaction). */
        void move(int from, int to) {
            x[to] = x[from];
            y[to] = y[from];
            z[to] = z[from];
            color[to] = color[from];
            u[to] = u[from];
            v[to] = v[from];
        }
    }

    private final Vertex a, b, c;
    private final long area;
    private final int biasA, biasB, biasC;
    private final boolean flat;
    final int minX, maxX, minY, maxY;

    private Raster(Vertex a, Vertex b, Vertex c, long area, int width, int height, boolean flat) {
        this.a = a;
        this.b = b;
        this.c = c;
        this.area = area;
        this.flat = flat;
        biasA = topLeft(b, c) ? 0 : -1;
        biasB = topLeft(c, a) ? 0 : -1;
        biasC = topLeft(a, b) ? 0 : -1;
        minX = (int) Math.max(0, Math.ceilDiv(Math.min(a.x, Math.min(b.x, c.x)) - 8, 16));
        maxX = (int) Math.min(width - 1, Math.floorDiv(Math.max(a.x, Math.max(b.x, c.x)) - 8, 16));
        minY = (int) Math.max(0, Math.ceilDiv(Math.min(a.y, Math.min(b.y, c.y)) - 8, 16));
        maxY = (int) Math.min(height - 1, Math.floorDiv(Math.max(a.y, Math.max(b.y, c.y)) - 8, 16));
    }

    /**
     * Prepares a triangle for a {@code width x height} target. Returns null if it has zero area or
     * is back-facing while {@code cullBack} is set. Front faces appear counter-clockwise on the
     * display (as in NDC with y up); in y-down screen coordinates their signed area is negative.
     * Internally vertices are reordered to positive area. With {@code flat}, every fragment takes
     * the colour of the first vertex.
     */
    static Raster setup(Vertex a, Vertex b, Vertex c, int width, int height, boolean cullBack, boolean flat) {
        long area = edge(a, b, c.x, c.y);
        if (area == 0) return null;
        if (area > 0) return cullBack ? null : new Raster(a, b, c, area, width, height, flat);
        return new Raster(a, c, b, -area, width, height, flat);
    }

    /** E(p) for the directed edge p→q: positive on the inside of a front-facing triangle. */
    private static long edge(Vertex p, Vertex q, long x, long y) { return (q.x - p.x) * (y - p.y) - (q.y - p.y) * (x - p.x); }

    /** Top edges are horizontal going right; left edges go up (y-down screen space, positive-area winding). */
    private static boolean topLeft(Vertex p, Vertex q) {
        long dy = q.y - p.y;
        return dy < 0 || dy == 0 && q.x > p.x;
    }

    /** Rasterizes rows {@code y0..y1} (inclusive, already inside the bounding box) into {@code out}. */
    void scan(int y0, int y1, Fragments out) {
        out.count = 0;
        if (minX > maxX || y0 > y1) return;
        out.ensure((maxX - minX + 1) * (y1 - y0 + 1));
        for (int py = y0; py <= y1; py++) {
            long sy = py * 16L + 8;
            for (int px = minX; px <= maxX; px++) {
                long sx = px * 16L + 8;
                long wa = edge(b, c, sx, sy), wb = edge(c, a, sx, sy), wc = edge(a, b, sx, sy);
                if (wa + biasA < 0 || wb + biasB < 0 || wc + biasC < 0) continue;
                long la = (wa << 16) / area, lb = (wb << 16) / area, lc = 65536 - la - lb;
                int i = out.count++;
                out.x[i] = px;
                out.y[i] = py;
                out.z[i] = lerp(la, lb, lc, a.z, b.z, c.z);
                out.u[i] = lerp(la, lb, lc, a.u, b.u, c.u);
                out.v[i] = lerp(la, lb, lc, a.v, b.v, c.v);
                out.color[i] = flat ? a.color : lerpColor(la, lb, lc);
            }
        }
    }

    private static int lerp(long la, long lb, long lc, int va, int vb, int vc) { return (int) (la * va + lb * vb + lc * vc >> 16); }

    private int lerpColor(long la, long lb, long lc) {
        int out = 0;
        for (int sh = 0; sh < 32; sh += 8)
            out |= (int) (la * (a.color >>> sh & 0xFF) + lb * (b.color >>> sh & 0xFF) + lc * (c.color >>> sh & 0xFF) + 32768 >> 16) << sh;
        return out;
    }
}
