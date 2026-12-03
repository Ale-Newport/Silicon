package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Wire;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Manhattan wire router: A* over grid points with a bend penalty, inside a bounded window.
 *
 * <p>Routes never enter part outlines (except at the two end points), never run along an existing
 * wire and never bend on or pass through an existing wire's end, so they cannot short unrelated
 * nets; crossing a wire at a right angle is allowed (crossings do not connect).
 */
final class Router {
    static final int MARGIN = 12, MAX_EXPANSIONS = 200_000, BEND_COST = 3;
    private static final int[] DX = {1, 0, -1, 0}, DY = {0, 1, 0, -1};

    private Router() { }

    /** Corner points from {@code from} to {@code to} inclusive, or null when no route exists. */
    static List<Point> route(Point from, Point to, List<Geometry.Box> obstacles, List<Wire> wires) {
        if (from.equals(to)) return null;
        int x0 = Math.min(from.x(), to.x()) - MARGIN, y0 = Math.min(from.y(), to.y()) - MARGIN;
        int w = Math.abs(from.x() - to.x()) + 2 * MARGIN + 1, h = Math.abs(from.y() - to.y()) + 2 * MARGIN + 1;
        if ((long) w * h > 4L * MAX_EXPANSIONS) return null; // too far apart to search; the caller draws an L
        int cells = w * h;
        // Per point: 0 free, 1 blocked, 2 crossable straight only (on a wire, perpendicular to it).
        byte[] blocked = new byte[cells];
        boolean[] horizWire = new boolean[cells], vertWire = new boolean[cells];
        for (Geometry.Box b : obstacles) {
            // Only the part of the box inside the window matters; clamping also keeps the int loops from overflowing.
            int bx0 = (int) Math.max(x0, Math.ceil(b.x0())), bx1 = (int) Math.min(x0 + w - 1, Math.floor(b.x1()));
            int by0 = (int) Math.max(y0, Math.ceil(b.y0())), by1 = (int) Math.min(y0 + h - 1, Math.floor(b.y1()));
            for (int y = by0; y <= by1; y++)
                for (int x = bx0; x <= bx1; x++) {
                    int i = index(x - x0, y - y0, w, h);
                    if (i >= 0) blocked[i] = 1;
                }
        }
        for (Wire wire : wires) {
            boolean horiz = wire.a().y() == wire.b().y();
            int ax = Math.min(wire.a().x(), wire.b().x()), bx = Math.max(wire.a().x(), wire.b().x());
            int ay = Math.min(wire.a().y(), wire.b().y()), by = Math.max(wire.a().y(), wire.b().y());
            for (int y = ay; y <= by; y++)
                for (int x = ax; x <= bx; x++) {
                    int i = index(x - x0, y - y0, w, h);
                    if (i < 0) continue;
                    if (horiz) horizWire[i] = true;
                    else vertWire[i] = true;
                }
            for (Point end : List.of(wire.a(), wire.b())) {
                int i = index(end.x() - x0, end.y() - y0, w, h);
                if (i >= 0) blocked[i] = 1;
            }
        }
        int start = index(from.x() - x0, from.y() - y0, w, h), goal = index(to.x() - x0, to.y() - y0, w, h);

        // State = point * 4 + incoming direction.
        int[] cost = new int[cells * 4];
        int[] prev = new int[cells * 4];
        Arrays.fill(cost, Integer.MAX_VALUE);
        PriorityQueue<int[]> open = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]));
        for (int d = 0; d < 4; d++) {
            cost[start * 4 + d] = 0;
            prev[start * 4 + d] = -1;
        }
        open.add(new int[]{heuristic(start, goal, w), 0, start * 4, -1});
        int expansions = 0;
        while (!open.isEmpty()) {
            int[] cur = open.poll();
            int state = cur[2], g = cur[1];
            if (cur[3] >= 0 && g > cost[state]) continue;
            int p = state / 4, inDir = cur[3];
            if (p == goal) return path(prev, state, w, x0, y0);
            if (++expansions > MAX_EXPANSIONS) return null;
            int px = p % w, py = p / w;
            boolean onWire = p != start && (horizWire[p] || vertWire[p]);
            for (int d = 0; d < 4; d++) {
                if (inDir >= 0 && d == (inDir + 2) % 4) continue;
                if (onWire && d != inDir) continue;
                int qx = px + DX[d], qy = py + DY[d];
                if (qx < 0 || qy < 0 || qx >= w || qy >= h) continue;
                int q = qy * w + qx;
                if (q != goal) {
                    if (blocked[q] != 0) continue;
                    boolean horiz = d % 2 == 0;
                    if (horiz ? horizWire[q] : vertWire[q]) continue;
                    if (horizWire[q] && vertWire[q]) continue;
                }
                int ng = g + 1 + (inDir >= 0 && d != inDir ? BEND_COST : 0);
                int ns = q * 4 + d;
                if (ng < cost[ns]) {
                    cost[ns] = ng;
                    prev[ns] = inDir < 0 ? -1 - p : state;
                    open.add(new int[]{ng + heuristic(q, goal, w), ng, ns, d});
                }
            }
        }
        return null;
    }

    private static int index(int x, int y, int w, int h) {
        return x < 0 || y < 0 || x >= w || y >= h ? -1 : y * w + x;
    }

    private static int heuristic(int p, int goal, int w) {
        return Math.abs(p % w - goal % w) + Math.abs(p / w - goal / w);
    }

    private static List<Point> path(int[] prev, int state, int w, int x0, int y0) {
        List<Point> pts = new ArrayList<>();
        int s = state;
        while (true) {
            int p = s / 4;
            pts.add(new Point(p % w + x0, p / w + y0));
            int before = prev[s];
            if (before < 0) {
                int startPoint = -1 - before;
                pts.add(new Point(startPoint % w + x0, startPoint / w + y0));
                break;
            }
            s = before;
        }
        Collections.reverse(pts);
        return corners(pts);
    }

    /** Keeps only the end points and the points where the direction changes. */
    static List<Point> corners(List<Point> pts) {
        List<Point> out = new ArrayList<>();
        for (int i = 0; i < pts.size(); i++) {
            if (i == 0 || i == pts.size() - 1) {
                out.add(pts.get(i));
                continue;
            }
            Point a = pts.get(i - 1), b = pts.get(i), c = pts.get(i + 1);
            boolean straight = (a.x() == b.x() && b.x() == c.x()) || (a.y() == b.y() && b.y() == c.y());
            if (!straight) out.add(b);
        }
        return out;
    }

    /** The simple L-shaped connection: horizontal first, or vertical first. */
    static List<Point> lShape(Point from, Point to, boolean horizontalFirst) {
        if (from.equals(to)) return List.of(from);
        Point corner = horizontalFirst ? new Point(to.x(), from.y()) : new Point(from.x(), to.y());
        if (corner.equals(from) || corner.equals(to)) return List.of(from, to);
        return List.of(from, corner, to);
    }

    /** Wires along a corner list, skipping zero-length segments. */
    static List<Wire> wires(List<Point> corners) {
        List<Wire> out = new ArrayList<>();
        for (int i = 1; i < corners.size(); i++)
            if (!corners.get(i - 1).equals(corners.get(i))) out.add(new Wire(corners.get(i - 1), corners.get(i)));
        return out;
    }
}
