package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Value;
import org.junit.jupiter.api.Test;

class RecorderTest {
    /** A clock toggling every time unit, from 0 to 99. */
    private static Recorder.Series clock() {
        long[] times = new long[100];
        Value[] values = new Value[100];
        for (int i = 0; i < 100; i++) {
            times[i] = i;
            values[i] = i % 2 == 0 ? Value.ZERO : Value.ONE;
        }
        return new Recorder.Series("clk", 1, true, times, values, 100);
    }

    @Test
    void transitionsWithinOnePixelMergeOnlyWhenZoomedOut() {
        Recorder.Series s = clock();
        assertEquals(0, s.lastInPixel(0, 0, 100, 1), "one unit per pixel draws every edge");
        assertEquals(0, s.lastInPixel(0, 0, 100, 4));
        assertEquals(8, s.lastInPixel(0, 0, 100, 0.1), "ten units per pixel: samples 0..8 end before x + 1");
        assertEquals(99, s.lastInPixel(0, 0, 100, 0.001), "the whole trace fits in one pixel");
        assertEquals(97, s.lastInPixel(90, 90, 98, 0.001), "nothing from the end time on is merged");
    }
}
