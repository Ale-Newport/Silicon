package io.github.alenewport.silicon.os;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.dev.Keyboard;
import io.github.alenewport.silicon.dev.Mouse;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** The gui program: framebuffer drawing driven by mouse and keyboard events. */
class GuiTest {
    static final int W = 320, DESKTOP = 0xFF3A6EA5, TITLE = 0xFF000080, CLIENT = 0xFFE0E0E0;

    static int px(Guest g, int x, int y) { return g.computer.framebuffer().frame()[y * W + x]; }

    /** Pixels of a rectangle, to compare regions before and after an event. */
    static int[] region(Guest g, int x, int y, int w, int h) {
        int[] f = g.computer.framebuffer().frame(), r = new int[w * h];
        for (int j = 0; j < h; j++) System.arraycopy(f, (y + j) * W + x, r, j * w, w);
        return r;
    }

    @Test
    void drawsADesktopAndReactsToMouseAndKeyboard() {
        Guest g = Guest.booted();
        g.type("gui\n");
        assertEquals("gui\ngui: ready (320x240), press ESC in the window to quit\n", g.until("quit\n", 5_000_000));
        // Desktop, task bar, window (title bar at 50,40; client below) and the cursor at the centre.
        assertEquals(DESKTOP, px(g, 5, 5));
        assertEquals(0xFFC0C0C0, px(g, 200, 235));
        assertEquals(TITLE, px(g, 52, 41));
        assertEquals(CLIENT, px(g, 52, 100));
        assertTrue(Arrays.stream(region(g, 54, 43, 120, 7)).anyMatch(p -> p == 0xFFFFFFFF), "title text");
        assertEquals(0xFF000000, px(g, 160, 120), "cursor outline");
        assertEquals(0xFFFFFFFF, px(g, 161, 122), "cursor fill");

        // Moving the mouse moves the cursor and restores what was under it.
        g.computer.mouse().move(20, 20);
        g.run(400_000);
        assertEquals(0xFF000000, px(g, 20, 20));
        assertEquals(0xFFFFFFFF, px(g, 21, 22));
        assertEquals(CLIENT, px(g, 161, 122));

        // Typing shows the text in the window.
        int[] before = region(g, 56, 102, 180, 8);
        g.computer.keyboard().press('O');
        g.computer.keyboard().press('k');
        g.run(400_000);
        assertFalse(Arrays.equals(before, region(g, 56, 102, 180, 8)), "typed text drawn");

        // Dragging the title bar moves the window by the drag distance.
        g.computer.mouse().move(100, 45);
        g.run(300_000);
        g.computer.mouse().press(Mouse.LEFT);
        g.run(300_000);
        g.computer.mouse().move(140, 95);
        g.run(1_500_000);
        g.computer.mouse().release(Mouse.LEFT);
        g.run(300_000);
        assertEquals(TITLE, px(g, 92, 91), "title bar at its new place (90,90)");
        assertEquals(DESKTOP, px(g, 52, 41), "old place repainted");
        assertEquals(DESKTOP, px(g, 60, 80));

        // ESC quits; the console gets the keyboard back.
        g.computer.keyboard().press(Keyboard.ESCAPE);
        assertEquals("gui: bye\n$ ", g.until("$ ", 3_000_000));
        assertEquals(0xFF202040, px(g, 5, 5));
        for (char ch : "hello\n".toCharArray()) g.computer.keyboard().press(ch);
        assertTrue(g.until(Guest.PROMPT, 3_000_000).contains("Hello from SiliconOS"));
    }

    @Test
    void onlyOneProcessOwnsTheDisplay() {
        Guest g = Guest.booted();
        g.type("gui &\n");
        g.until("quit\n", 5_000_000);
        assertEquals("gui: cannot map the framebuffer: busy\n[3] exit status 1\n", g.command("gui"));
        g.computer.keyboard().press(Keyboard.ESCAPE);
        g.until("gui: bye\n", 3_000_000);
    }
}
