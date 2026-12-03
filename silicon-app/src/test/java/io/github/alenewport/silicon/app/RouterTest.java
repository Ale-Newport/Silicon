package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Wire;
import java.util.List;
import org.junit.jupiter.api.Test;

class RouterTest {
    private static int length(List<Point> pts) {
        int n = 0;
        for (int i = 1; i < pts.size(); i++) n += Math.abs(pts.get(i).x() - pts.get(i - 1).x()) + Math.abs(pts.get(i).y() - pts.get(i - 1).y());
        return n;
    }

    private static void assertManhattan(List<Point> pts) {
        for (int i = 1; i < pts.size(); i++)
            assertTrue(pts.get(i).x() == pts.get(i - 1).x() || pts.get(i).y() == pts.get(i - 1).y(), "segment " + i + " not axis aligned: " + pts);
    }

    @Test
    void straightLineWhenNothingIsInTheWay() {
        List<Point> r = Router.route(new Point(0, 0), new Point(10, 0), List.of(), List.of());
        assertEquals(List.of(new Point(0, 0), new Point(10, 0)), r);
    }

    @Test
    void singleBendForDiagonalTargets() {
        List<Point> r = Router.route(new Point(0, 0), new Point(6, 4), List.of(), List.of());
        assertEquals(3, r.size(), "one bend: " + r);
        assertEquals(10, length(r));
        assertManhattan(r);
    }

    @Test
    void goesAroundPartOutlines() {
        Geometry.Box part = new Geometry.Box(4, -3, 6, 3);
        List<Point> r = Router.route(new Point(0, 0), new Point(10, 0), List.of(part), List.of());
        assertNotNull(r);
        assertManhattan(r);
        for (int i = 1; i < r.size(); i++) {
            Wire w = new Wire(r.get(i - 1), r.get(i));
            for (int x = 4; x <= 6; x++) for (int y = -3; y <= 3; y++) assertFalse(w.contains(new Point(x, y)), "route enters the part: " + r);
        }
        assertEquals(18, length(r), "shortest detour over or under the part: " + r);
    }

    @Test
    void neverRunsAlongOrBendsOnExistingWires() {
        List<Wire> existing = List.of(new Wire(new Point(-5, 0), new Point(15, 0)));
        List<Point> r = Router.route(new Point(5, -5), new Point(5, 5), List.of(), existing);
        assertEquals(List.of(new Point(5, -5), new Point(5, 5)), r, "a perpendicular crossing is fine");
        List<Point> along = Router.route(new Point(0, -2), new Point(10, 2), List.of(), existing);
        assertNotNull(along);
        for (Point corner : along) assertFalse(existing.getFirst().contains(corner), "corner on an existing wire: " + along);
    }

    @Test
    void returnsNullWhenBoxedIn() {
        Geometry.Box wall = new Geometry.Box(-20, -20, 20, 20);
        assertNull(Router.route(new Point(-30, 0), new Point(0, 0), List.of(new Geometry.Box(-1, -1, 1, 1), wall), List.of()));
    }

    @Test
    void endsTooFarApartAreNotSearched() {
        assertNull(Router.route(new Point(0, 0), new Point(100_000, 100_000), List.of(), List.of()), "no grid is allocated; the caller draws an L");
        assertNotNull(Router.route(new Point(0, 0), new Point(60, 40), List.of(), List.of()));
    }

    @Test
    void lShapesAndWireSplitting() {
        assertEquals(List.of(new Point(0, 0), new Point(5, 0), new Point(5, 3)), Router.lShape(new Point(0, 0), new Point(5, 3), true));
        assertEquals(List.of(new Point(0, 0), new Point(0, 3), new Point(5, 3)), Router.lShape(new Point(0, 0), new Point(5, 3), false));
        assertEquals(2, Router.wires(Router.lShape(new Point(0, 0), new Point(5, 3), true)).size());
        assertEquals(1, Router.wires(Router.lShape(new Point(0, 0), new Point(5, 0), false)).size());
    }
}
