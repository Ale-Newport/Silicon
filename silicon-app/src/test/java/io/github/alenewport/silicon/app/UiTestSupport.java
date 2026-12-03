package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import javafx.event.Event;
import javafx.event.EventTarget;
import javafx.event.EventType;
import javafx.geometry.Point2D;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Screen;
import javafx.stage.Stage;

/**
 * Helpers shared by the tests that drive the real window. The window is sized to fit a 1024x768 display,
 * and keys are fired at the scene's focus owner instead of typed through the OS, so the tests do not
 * depend on the screen size or on which window the OS gives the keyboard to.
 */
final class UiTestSupport {
    static final double WIDTH = 1000, HEIGHT = 700;
    static final long TIMEOUT_SECONDS = 15;
    private static final boolean MAC = System.getProperty("os.name").toLowerCase().contains("mac");

    private UiTestSupport() {}

    /** Shows the window at the test size, logs the geometry, and checks that the window is on the screen. */
    static void show(MainWindow win) {
        Stage stage = win.stage();
        stage.setWidth(WIDTH);
        stage.setHeight(HEIGHT);
        win.show();
        stage.toFront();
        System.out.println("UI test geometry: " + geometry(stage));
        assertTrue(Screen.getPrimary().getVisualBounds().contains(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight()),
                "the test window is on the screen: " + geometry(stage));
    }

    static String geometry(Stage stage) {
        Rectangle2D s = Screen.getPrimary().getVisualBounds();
        return "screen visual bounds " + s.getMinX() + "," + s.getMinY() + " " + s.getWidth() + "x" + s.getHeight()
                + ", window " + stage.getX() + "," + stage.getY() + " " + stage.getWidth() + "x" + stage.getHeight();
    }

    /** Fails with the geometry if {@code p} (screen coordinates) is outside {@code n}, so a click there would miss. */
    static Point2D inside(Node n, Point2D p, String what) {
        assertTrue(n.localToScreen(n.getLayoutBounds()).contains(p),
                what + " at " + p + " is outside " + n.localToScreen(n.getLayoutBounds()) + "; " + geometry((Stage) n.getScene().getWindow()));
        return p;
    }

    /** Fires KEY_TYPED for each character at {@code target}, and ENTER as KEY_PRESSED/RELEASED. Call on the FX thread. */
    static void typeOn(EventTarget target, String text) {
        for (char c : text.toCharArray()) {
            if (c == '\n') fireKey(target, KeyCode.ENTER, false, false);
            else Event.fireEvent(target, new KeyEvent(KeyEvent.KEY_TYPED, String.valueOf(c), "", KeyCode.UNDEFINED, false, false, false, false));
        }
    }

    /** Presses and releases {@code code} at the scene's focus owner (or the scene), as the OS would. Call on the FX thread. */
    static void press(Scene scene, KeyCode code, boolean shortcut, boolean shift) {
        fireKey(scene.getFocusOwner() != null ? scene.getFocusOwner() : scene, code, shortcut, shift);
    }

    private static void fireKey(EventTarget target, KeyCode code, boolean shortcut, boolean shift) {
        for (EventType<KeyEvent> type : List.of(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED))
            Event.fireEvent(target, new KeyEvent(type, "", "", code, shift, shortcut && !MAC, false, shortcut && MAC));
    }
}
