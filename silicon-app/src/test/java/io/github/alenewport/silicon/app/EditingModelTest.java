package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Rotation;
import io.github.alenewport.silicon.schematic.Schematic;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** Undo history, documents and hit testing: the non-UI parts of the editor. */
class EditingModelTest {
    private static final Function<Part, PartType> TYPES = p -> PartLibrary.standard().get(p.type());

    @Test
    void undoStackIsBoundedAndRedoClearsOnNewEdit() {
        UndoStack u = new UndoStack(2);
        u.push("a");
        u.push("b");
        u.push("c");
        assertEquals(2, u.size(), "oldest entry dropped");
        assertEquals("c", u.undo("d"));
        assertEquals("b", u.undo("c"));
        assertNull(u.undo("b"));
        assertEquals("c", u.redo("b"));
        u.push("x");
        assertFalse(u.canRedo(), "a new edit clears redo");
    }

    @Test
    void documentCommitUndoRedoAndDirtyTracking() {
        Document d = Document.blank();
        assertFalse(d.isDirty());
        assertFalse(d.commit(), "no change, no history entry");
        d.project().circuit("main").add(new Part("sw1", "SWITCH", new Point(0, 0)));
        assertTrue(d.commit());
        assertTrue(d.isDirty());
        assertTrue(d.undo());
        assertTrue(d.project().circuit("main").parts().isEmpty());
        assertFalse(d.isDirty(), "undo back to the saved state is clean");
        assertTrue(d.redo());
        assertNotNull(d.project().circuit("main").part("sw1"));
        d.markSaved(java.nio.file.Path.of("x.silicon"));
        assertFalse(d.isDirty());
        assertEquals("x.silicon", d.title());
    }

    @Test
    void revertDropsUncommittedChanges() {
        Document d = Document.blank();
        d.project().circuit("main").add(new Part("g", "AND", new Point(0, 0)));
        d.revert();
        assertTrue(d.project().circuit("main").parts().isEmpty());
    }

    @Test
    void boundsFollowRotationAndMirror() {
        Part and = new Part("g", "AND", new Point(10, 10));
        Geometry.Box b = Geometry.bounds(and, TYPES.apply(and));
        assertEquals(new Geometry.Box(10, 9.5, 14, 12.5), b);
        and.rotate(Rotation.R90);
        b = Geometry.bounds(and, TYPES.apply(and));
        assertEquals(new Geometry.Box(7.5, 10, 10.5, 14), b);
        Part mirrored = new Part("m", "NOT", new Point(0, 0)).mirror(true);
        assertEquals(-3, Geometry.bounds(mirrored, TYPES.apply(mirrored)).x0());
        // Geometry must agree with the core's pin placement.
        for (Rotation r : Rotation.values())
            for (boolean m : new boolean[]{false, true}) {
                Part p = new Part("p", "DFF", new Point(3, 4)).rotate(r).mirror(m);
                Geometry.Box box = Geometry.bounds(p, TYPES.apply(p));
                for (Point pin : Geometry.pinPoints(p, TYPES.apply(p))) assertTrue(box.contains(pin.x(), pin.y()), r + " " + m);
            }
    }

    @Test
    void hitTestingFindsPinsWiresAndParts() {
        Schematic s = new Schematic("t");
        s.add(new Part("g", "AND", new Point(10, 0)));   // pins (10,0) (10,2) (14,1)
        s.wire(14, 1, 20, 1);
        assertEquals("g", Geometry.partAt(s, TYPES, 12, 1).id());
        assertNull(Geometry.partAt(s, TYPES, 30, 30));
        Geometry.PinHit hit = Geometry.pinAt(s, TYPES, 14.2, 1.1, 0.4);
        assertNotNull(hit);
        assertEquals(2, hit.index());
        assertEquals(new Point(14, 1), hit.at());
        assertEquals(0, Geometry.wireAt(s, 17, 1.2, 0.3));
        assertEquals(-1, Geometry.wireAt(s, 17, 2, 0.3));
        assertEquals(new Point(3, -2), Geometry.snap(2.6, -2.4));
    }

    @Test
    void junctionsAppearWhereThreeConnectionsMeet() {
        Schematic s = new Schematic("t");
        s.wire(0, 0, 10, 0);   // a T: (5,0) is inside this wire
        s.wire(5, 0, 5, 5);
        s.wire(20, -5, 20, 5); // a plain crossing: no dot
        s.wire(15, 0, 25, 0);
        s.wire(30, 0, 35, 0);  // two wires end to end: no dot
        s.wire(35, 0, 40, 0);
        assertEquals(java.util.Set.of(new Point(5, 0)), Geometry.junctions(s, TYPES));
    }
}
