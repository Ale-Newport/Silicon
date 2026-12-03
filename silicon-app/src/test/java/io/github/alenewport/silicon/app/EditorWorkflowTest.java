package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.ProjectIO;
import io.github.alenewport.silicon.schematic.Rotation;
import io.github.alenewport.silicon.schematic.Schematic;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.TreeCell;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

/**
 * Drives the real window with the mouse and keyboard: build, wire, simulate, undo, save and open. Keys are
 * fired at the focused node, except in the text field test, which types through the OS.
 */
@ExtendWith(ApplicationExtension.class)
class EditorWorkflowTest {
    private MainWindow win;
    private Settings settings;
    private Path dir;

    @Start
    void start(Stage stage) throws Exception {
        System.setProperty("silicon.inWindowMenu", "true");
        dir = Files.createTempDirectory("silicon-gui-test");
        settings = Settings.isolated(dir.resolve("data"));
        win = new MainWindow(stage, settings);
        UiTestSupport.show(win);
    }

    @AfterEach
    void stop(FxRobot r) {
        r.interact(() -> {
            for (Window w : List.copyOf(Window.getWindows())) if (w != win.stage() && w instanceof Stage s) s.close();
            win.doc().markSaved(win.doc().file());
            win.dispose();
        });
        assertFalse(Files.exists(win.recovery().file()), "a clean exit removes the autosave");
        settings.discard();
    }

    private <T> T fx(FxRobot r, Supplier<T> s) {
        Object[] out = new Object[1];
        r.interact(() -> out[0] = s.get());
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }

    private static void waitFor(String what, Supplier<Boolean> cond) {
        try {
            WaitForAsyncUtils.waitFor(UiTestSupport.TIMEOUT_SECONDS, TimeUnit.SECONDS, () -> cond.get());
        } catch (Exception e) {
            fail("timed out waiting for " + what);
        }
    }

    /** Replaces the focused field's text by typing through the OS. Typing needs a focused window, which the OS may grant late. */
    private void typeInto(FxRobot r, String text) {
        r.interact(() -> { win.stage().toFront(); win.stage().requestFocus(); });
        waitFor("the editor window to gain keyboard focus", () -> win.stage().isFocused());
        r.push(KeyCode.SHORTCUT, KeyCode.A).write(text);
    }

    /** Presses a key at the focused node, as the OS would deliver it to the window. */
    private void key(FxRobot r, KeyCode code, boolean shortcut, boolean shift) {
        r.interact(() -> UiTestSupport.press(win.stage().getScene(), code, shortcut, shift));
    }

    private CircuitCanvas canvas() { return win.activeTab().canvas; }

    /** The screen point of a grid point, checked to be inside the visible canvas so that a click there hits it. */
    private Point2D screen(FxRobot r, double gx, double gy) {
        return fx(r, () -> UiTestSupport.inside(canvas(), canvas().screenPoint(gx, gy), "grid point (" + gx + ", " + gy + ")"));
    }

    /** Searches the palette, clicks the entry, then clicks the sheet. Returns the new part. */
    private Part placeFromPalette(FxRobot r, String search, String name, int gx, int gy) {
        r.clickOn(win.palette().searchField());
        r.interact(() -> {
            win.palette().searchField().selectAll();
            UiTestSupport.typeOn(win.palette().searchField(), search);
        });
        Node cell = fx(r, () -> win.palette().lookupAll(".tree-cell").stream()
                .filter(n -> n instanceof TreeCell<?> c && name.equals(c.getText())).findFirst().orElse(null));
        assertNotNull(cell, "palette shows " + name);
        r.clickOn(cell);
        int before = fx(r, () -> canvas().sheet().parts().size());
        r.clickOn(screen(r, gx, gy));
        waitFor(name + " placed", () -> fx(r, () -> canvas().sheet().parts().size()) == before + 1);
        return fx(r, () -> canvas().sheet().parts().getLast());
    }

    private Point pin(FxRobot r, Part p, int index) {
        return fx(r, () -> Geometry.pinPoints(p, win.typeOf(p)).get(index));
    }

    private Point2D bodyCentre(FxRobot r, Part p) {
        Geometry.Box b = fx(r, () -> Geometry.bounds(p, win.typeOf(p)));
        return screen(r, (b.x0() + b.x1()) / 2 - 0.4, (b.y0() + b.y1()) / 2);
    }

    /** Drags a wire from a to b, moving horizontally first. */
    private void drawWire(FxRobot r, Point a, Point b) {
        r.moveTo(screen(r, a.x(), a.y())).press(MouseButton.PRIMARY);
        r.moveTo(screen(r, b.x(), a.y()));
        r.moveTo(screen(r, b.x(), b.y()));
        r.release(MouseButton.PRIMARY);
        WaitForAsyncUtils.waitForFxEvents();
    }

    @Test
    void buildAnAndGateFromThePaletteWireItAndSimulate(FxRobot r) {
        r.interact(win::newProject); // also fits the view, once the events it queues have run
        r.interact(() -> canvas().setView(20, 13, 4)); // every part and wire below is in view on a 1000x700 window
        Part sw1 = placeFromPalette(r, "switch", "Switch", 2, 0);
        Part sw2 = placeFromPalette(r, "switch", "Switch", 2, 7);
        Part and = placeFromPalette(r, "and", "AND gate", 14, 4);
        Part led = placeFromPalette(r, "led", "LED", 24, 3);

        drawWire(r, pin(r, sw1, 0), pin(r, and, 0));
        drawWire(r, pin(r, sw2, 0), pin(r, and, 1));
        drawWire(r, pin(r, and, 2), pin(r, led, 0));
        assertTrue(fx(r, () -> canvas().sheet().wires().size()) >= 3);

        r.clickOn(win.runButton());
        waitFor("simulation running", () -> win.engine().frame().running());
        waitFor("LED is 0", () -> Value.ZERO.equals(fx(r, () -> canvas().liveValue(led.id()))));
        assertTrue(win.engine().frame().diagnostics().isEmpty(), "fully wired: " + win.engine().frame().diagnostics());

        r.clickOn(bodyCentre(r, sw1));
        waitFor("switch 1 on", () -> Value.ONE.equals(fx(r, () -> canvas().liveValue(sw1.id()))));
        assertEquals(Value.ZERO, fx(r, () -> canvas().liveValue(led.id())), "AND with one input high");
        r.clickOn(bodyCentre(r, sw2));
        waitFor("LED lights", () -> Value.ONE.equals(fx(r, () -> canvas().liveValue(led.id()))));
        r.clickOn(bodyCentre(r, sw1));
        waitFor("LED goes dark", () -> Value.ZERO.equals(fx(r, () -> canvas().liveValue(led.id()))));
    }

    @Test
    void undoAndRedoWithKeyboardShortcuts(FxRobot r) {
        r.interact(() -> win.newProject());
        Part p = placeFromPalette(r, "xor", "XOR gate", 0, 0);
        Point before = p.position();
        r.drag(bodyCentre(r, p), MouseButton.PRIMARY).moveBy(60, 0).drop();
        Point moved = fx(r, () -> canvas().sheet().part(p.id()).position());
        assertNotEquals(before, moved, "dragging moves the part");

        r.clickOn(screen(r, 10, 10)); // empty sheet
        key(r, KeyCode.Z, true, false);
        assertEquals(before, fx(r, () -> canvas().sheet().part(p.id()).position()), "undo the move");
        key(r, KeyCode.Z, true, false);
        assertTrue(fx(r, () -> canvas().sheet().parts().isEmpty()), "undo the placement");
        key(r, KeyCode.Z, true, true);
        key(r, KeyCode.Z, true, true);
        assertEquals(moved, fx(r, () -> canvas().sheet().part(p.id()).position()), "redo both");

        r.interact(() -> canvas().select(p.id()));
        r.clickOn(bodyCentre(r, fx(r, () -> canvas().sheet().part(p.id()))));
        key(r, KeyCode.R, false, false);
        assertEquals(io.github.alenewport.silicon.schematic.Rotation.R90, fx(r, () -> canvas().sheet().part(p.id()).rotation()));
        key(r, KeyCode.DELETE, false, false);
        assertTrue(fx(r, () -> canvas().sheet().parts().isEmpty()), "delete key");
        key(r, KeyCode.Z, true, false);
        assertEquals(1, (int) fx(r, () -> canvas().sheet().parts().size()));
    }

    @Test
    void inspectorEditsAfterUndoReachTheCurrentProject(FxRobot r) {
        r.interact(() -> win.newProject());
        Part p = placeFromPalette(r, "not", "NOT gate", 0, 0);
        r.interact(() -> canvas().select(p.id()));
        r.interact(() -> setRotationInInspector(Rotation.R90));
        assertEquals(Rotation.R90, fx(r, () -> canvas().sheet().part(p.id()).rotation()));
        r.interact(() -> {
            win.undo(); // replaces the project object while the inspector keeps focus
            setRotationInInspector(Rotation.R180);
        });
        assertEquals(Rotation.R180, fx(r, () -> win.doc().project().circuits().get(win.doc().project().mainCircuit()).part(p.id()).rotation()),
                "the edit after undo lands on the current project");
    }

    /** Focuses the inspector's Rotation box and picks a value. */
    @SuppressWarnings("unchecked")
    private void setRotationInInspector(Rotation value) {
        ChoiceBox<Rotation> box = (ChoiceBox<Rotation>) win.stage().getScene().getRoot().lookupAll(".inspector .choice-box").stream()
                .filter(n -> "Rotation".equals(n.getAccessibleText())).findFirst().orElseThrow();
        box.requestFocus();
        box.setValue(value);
    }

    @Test
    void copyPasteAndTypingInTextFieldsDoNotTriggerEditorKeys(FxRobot r) {
        r.interact(() -> win.newProject());
        Part p = placeFromPalette(r, "not", "NOT gate", 0, 0);
        r.sleep(700); // a quick second click on the same spot would be a double-click (focuses the inspector)
        r.clickOn(bodyCentre(r, p));
        key(r, KeyCode.C, true, false);
        assertTrue(fx(r, win::statusText).startsWith("Copied 1"), fx(r, win::statusText) + " focus=" + fx(r, () -> win.stage().getScene().getFocusOwner())
                + " sel=" + fx(r, () -> canvas().selParts));
        key(r, KeyCode.V, true, false);
        assertEquals(2, (int) fx(r, () -> canvas().sheet().parts().size()), "pasted a copy: " + fx(r, win::statusText));
        key(r, KeyCode.D, true, false);
        assertEquals(3, (int) fx(r, () -> canvas().sheet().parts().size()), "duplicated");
        r.clickOn(win.palette().searchField());
        typeInto(r, "rm"); // real typing through the OS: the keys must reach the text field, not the editor
        assertEquals("rm", fx(r, () -> win.palette().searchField().getText()));
        assertTrue(fx(r, () -> canvas().sheet().parts().stream().allMatch(x -> x.rotation() == io.github.alenewport.silicon.schematic.Rotation.R0)),
                "typing R in a text field does not rotate parts");
    }

    @Test
    void saveAndOpenRoundTrip(FxRobot r) throws Exception {
        Examples.Example ex = Examples.all().getFirst();
        r.interact(() -> win.openExample(ex));
        Path file = dir.resolve("saved.silicon");
        assertTrue(fx(r, () -> win.saveTo(file)));
        assertTrue(Files.exists(file));
        String saved = fx(r, () -> win.doc().json());
        assertFalse(fx(r, () -> win.doc().isDirty()));
        assertEquals(saved, ProjectIO.toJson(ProjectIO.load(file)));

        r.interact(() -> {
            win.newProject();
            assertTrue(win.load(file));
        });
        assertEquals(saved, fx(r, () -> win.doc().json()));
        assertEquals(file, fx(r, () -> win.doc().file()));
        assertTrue(settings.recentFiles().contains(file.toAbsolutePath().normalize()));

        Path bad = dir.resolve("bad.silicon");
        Files.writeString(bad, "{\"format\": \"silicon-project\", \"version\": 1}");
        assertFalse(fx(r, () -> win.load(bad)));
        assertTrue(fx(r, win::lastError).contains("missing 'name'"), fx(r, win::lastError));
        assertEquals(saved, fx(r, () -> win.doc().json()), "a failed open keeps the current project");
    }

    @Test
    void autosaveWritesRecoveryFileUntilSaved(FxRobot r) throws Exception {
        r.interact(() -> win.newProject());
        placeFromPalette(r, "led", "LED", 0, 0);
        assertTrue(fx(r, () -> win.doc().isDirty()));
        r.interact(win::autosaveNow);
        win.flushAutosave();
        Path rec = win.recovery().file();
        assertTrue(Files.exists(rec));
        assertEquals(fx(r, () -> win.doc().json()), Files.readString(rec));
        r.interact(() -> win.saveTo(dir.resolve("kept.silicon")));
        win.flushAutosave();
        assertFalse(Files.exists(rec), "saving removes the recovery copy");
        placeFromPalette(r, "led", "LED", 6, 0);
        r.interact(win::autosaveNow);
        win.flushAutosave();
        assertTrue(Files.exists(rec), "left for the clean exit in stop() to remove");
    }

    @Test
    void everyBundledExampleOpensAndSimulates(FxRobot r) {
        for (Examples.Example ex : Examples.all()) {
            r.interact(() -> win.openExample(ex));
            waitFor(ex.file() + " elaborated", () -> win.engine().frame().version() == fx(r, () -> win.doc().version())
                    && win.engine().frame().elab() != null
                    && fx(r, () -> win.doc().project().mainCircuit()).equals(win.engine().frame().root()));
            for (int i = 0; i < 5; i++) win.engine().stepClock();
            win.engine().sync();
            WaitForAsyncUtils.sleep(100, TimeUnit.MILLISECONDS);
            SimEngine.Frame f = win.engine().frame();
            assertNull(f.error(), ex.file());
            assertTrue(f.diagnostics().stream().noneMatch(SimEngine.Problem::error), ex.file() + " " + f.diagnostics());
            assertTrue(f.time() > 0, ex.file());
            assertFalse(fx(r, () -> win.welcomeVisible()));
        }
    }

    @Test
    void hierarchyNavigationShowsInstanceValues(FxRobot r) {
        Examples.Example fa = Examples.all().stream().filter(e -> e.file().equals("full-adder.silicon")).findFirst().orElseThrow();
        r.interact(() -> win.openExample(fa));
        r.clickOn(win.runButton());
        waitFor("running", () -> win.engine().frame().running());
        r.interact(() -> canvas().fit());
        Part h1 = fx(r, () -> canvas().sheet().part("h1"));
        r.doubleClickOn(bodyCentre(r, h1));
        waitFor("inside h1", () -> "h1/".equals(fx(r, () -> win.activeTab().path())));
        assertEquals("half adder", fx(r, () -> win.activeTab().circuitName()));
        waitFor("live value of the instance's port", () -> fx(r, () -> canvas().liveValue("a")) != null);
        r.interact(() -> win.activeTab().up(0));
        assertEquals("", fx(r, () -> win.activeTab().path()));
    }

    @Test
    void newSheetWithPinsBecomesAPlaceableSubcircuit(FxRobot r) {
        r.interact(() -> {
            win.newProject();
            assertNull(win.addSheet("inverter"));
            Schematic s = canvas().sheet();
            s.add(new Part("in1", io.github.alenewport.silicon.schematic.PartLibrary.PIN_IN, new Point(0, 0)));
            s.add(new Part("out1", io.github.alenewport.silicon.schematic.PartLibrary.PIN_OUT, new Point(10, 0)));
            win.commit();
            win.openSheet("main");
        });
        Part sub = placeFromPalette(r, "inverter", "inverter", 0, 0);
        assertEquals(io.github.alenewport.silicon.schematic.PartLibrary.SUB, sub.type());
        assertEquals("inverter", sub.get("circuit"));
        assertEquals(2, fx(r, () -> win.typeOf(sub).pins(sub).size()));
        r.interact(() -> assertNull(win.renameSheet(win.doc().project().circuit("inverter"), "not")));
        assertEquals("not", fx(r, () -> canvas().sheet().part(sub.id()).get("circuit")), "renaming updates references");
    }
}
