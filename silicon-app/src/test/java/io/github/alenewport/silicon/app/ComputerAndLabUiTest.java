package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

/**
 * The Computer and Performance Lab tabs in the real window. Key events are fired at the nodes (not
 * typed through the OS), so the tests do not depend on which window has the keyboard focus.
 */
@ExtendWith(ApplicationExtension.class)
class ComputerAndLabUiTest {
    private MainWindow win;
    private Settings settings;

    @Start
    void start(Stage stage) throws Exception {
        System.setProperty("silicon.inWindowMenu", "true");
        settings = Settings.isolated(Files.createTempDirectory("silicon-computer-test").resolve("data"));
        win = new MainWindow(stage, settings);
        win.show();
    }

    @AfterEach
    void stop(FxRobot r) {
        r.interact(() -> win.dispose());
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
            WaitForAsyncUtils.waitFor(60, TimeUnit.SECONDS, () -> cond.get());
        } catch (Exception e) {
            fail("timed out waiting for " + what);
        }
    }

    private static void typeOn(Node n, String text) {
        for (char c : text.toCharArray()) {
            if (c == '\n') {
                Event.fireEvent(n, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
                Event.fireEvent(n, new KeyEvent(KeyEvent.KEY_RELEASED, "", "", KeyCode.ENTER, false, false, false, false));
            } else Event.fireEvent(n, new KeyEvent(KeyEvent.KEY_TYPED, String.valueOf(c), "", KeyCode.UNDEFINED, false, false, false, false));
        }
    }

    @Test
    void bootsToThePromptTakesKeyboardAndSerialInputAndTravelsBack(FxRobot r) {
        ComputerTab c = fx(r, () -> { // the welcome page entry
            win.stage().getScene().getRoot().lookupAll(".card").stream()
                    .filter(n -> n.getAccessibleText() != null && n.getAccessibleText().startsWith("Boot SiliconOS"))
                    .map(javafx.scene.control.Button.class::cast).findFirst().orElseThrow().fire();
            ComputerTab t = win.pages().computer();
            t.setSpeed(20_000_000);
            return t;
        });
        assertFalse(fx(r, () -> win.pages().showingMain()));
        waitFor("the shell prompt", () -> fx(r, () -> c.terminal().getText().endsWith("$ ")));

        r.interact(() -> typeOn(c.screen(), "ls\n")); // the guest keyboard
        waitFor("ls output", () -> fx(r, () -> c.terminal().getText().contains("readme.txt") && c.terminal().getText().endsWith("$ ")));
        r.interact(() -> typeOn(c.terminal(), "hello ui\n")); // the serial port
        waitFor("hello output", () -> fx(r, () -> c.terminal().getText().contains("argv[1] = ui")));

        r.interact(() -> c.runButton().fire());
        waitFor("pause", () -> fx(r, () -> c.runButton().getText().equals("Run") && !c.reverseStepButton().isDisabled()));
        long cycles = c.engine().frame().cycles(), instret = c.engine().frame().instret();
        r.interact(() -> c.reverseStepButton().fire());
        waitFor("the reverse step", () -> c.engine().frame().instret() == instret - 1);
        assertTrue(c.engine().frame().cycles() < cycles);
        assertTrue(fx(r, () -> c.terminal().getText().contains("argv[1] = ui")), "the terminal shows the state at that point");
    }

    @Test
    void circuitUndoRedoAndPasteDoNothingWhileAPageIsShown(FxRobot r) {
        r.interact(() -> {
            win.newProject();
            win.activeTab().canvas.sheet().add(new Part("n1", "NOT", new Point(0, 0)));
            win.commit();
            win.activeTab().canvas.selectAll();
            win.copy();
        });
        String before = fx(r, () -> win.doc().json());
        r.interact(() -> {
            win.pages().openLab();
            win.undo();
            win.redo();
            win.paste();
        });
        assertEquals(before, fx(r, () -> win.doc().json()), "the hidden circuit is unchanged");
        r.interact(() -> {
            win.pages().showMain();
            win.undo();
        });
        assertTrue(fx(r, () -> win.activeTab().canvas.sheet().parts().isEmpty()), "undo works again on the Circuits tab");
        r.interact(() -> win.doc().markSaved(win.doc().file()));
    }

    @Test
    void runsAPerfLabJobAndExportsCsv(FxRobot r) throws Exception {
        PerfLabTab lab = fx(r, () -> win.pages().openLab());
        r.interact(() -> lab.runButton().fire());
        waitFor("a result row", () -> fx(r, () -> lab.guestTable().getItems().size() == 1));
        List<Object> row = fx(r, () -> lab.guestTable().getItems().getFirst());
        assertEquals("sort", row.getFirst());
        assertEquals("HALTED", row.get(3));

        Path csv = Files.createTempFile("silicon-lab", ".csv");
        r.interact(() -> lab.export(csv, false));
        lab.lab().sync();
        List<String> lines = Files.readAllLines(csv);
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).startsWith("workload,config,model,stop,instructions,cycles,ipc"), lines.get(0));
        assertTrue(lines.get(1).startsWith("sort,\"in-order, mul 3 div 20, two-bit 512, BTB 64, L1 16K 4-way 64B lines, L2 256K 8-way, memory 100, TLB 32\",in-order 5-stage,HALTED,"), lines.get(1));
        Files.delete(csv);

        r.interact(() -> {
            win.showWelcome(true);
            assertTrue(win.pages().showingMain());
        });
    }
}
