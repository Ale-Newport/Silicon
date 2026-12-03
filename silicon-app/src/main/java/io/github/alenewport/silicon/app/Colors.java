package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.logic.Value;
import javafx.scene.paint.Color;

/** Canvas colours for one theme. Signal colours follow the usual convention: greens for 0/1, red X, blue Z. */
record Colors(Color background, Color grid, Color gridMajor, Color ink, Color body, Color text, Color zero, Color one,
              Color unknown, Color highZ, Color floating, Color selection, Color error, Color warning) {

    static final Colors LIGHT = new Colors(Color.web("#fbfbfc"), Color.web("#eceef1"), Color.web("#dde1e6"), Color.web("#2c3138"),
            Color.web("#ffffff"), Color.web("#1d2126"), Color.web("#1b6b2a"), Color.web("#22b83a"), Color.web("#d32f2f"),
            Color.web("#3d6fc4"), Color.web("#8d939b"), Color.web("#1f6fd6"), Color.web("#d32f2f"), Color.web("#c77700"));

    static final Colors DARK = new Colors(Color.web("#1b1d21"), Color.web("#24272c"), Color.web("#2e3238"), Color.web("#c3c8cf"),
            Color.web("#2a2e34"), Color.web("#e6e9ed"), Color.web("#2f8a3e"), Color.web("#5cf07a"), Color.web("#ff5c5c"),
            Color.web("#6c9ff2"), Color.web("#6d737b"), Color.web("#4aa3ff"), Color.web("#ff5c5c"), Color.web("#ffb547"));

    /** Colour of a wire carrying {@code v}; null means the wire is not connected to anything. */
    Color of(Value v) {
        if (v == null) return floating;
        if (v.isAllZ()) return highZ;
        if (!v.isFullyKnown()) return unknown;
        return v.val() == 0 ? zero : one;
    }

    /** LED colour for its colour property. */
    static Color led(String name) {
        return switch (name) {
            case "green" -> Color.web("#35e05a");
            case "yellow" -> Color.web("#ffd23f");
            case "blue" -> Color.web("#4d9dff");
            default -> Color.web("#ff4040");
        };
    }
}
