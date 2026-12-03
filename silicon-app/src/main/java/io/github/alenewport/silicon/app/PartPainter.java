package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Point;
import java.util.List;
import java.util.function.IntFunction;
import javafx.geometry.Point2D;
import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import javafx.scene.transform.Affine;

/**
 * Draws parts in grid units. The graphics context must already map grid units to pixels. Each known
 * type has its own drawing; any other type (including ones registered later) becomes a labelled box
 * with named pins, so new library parts are usable without editor changes.
 */
final class PartPainter {
    /** Below this many pixels per grid unit text is skipped (adaptive detail). */
    static final double TEXT_MIN_SCALE = 7;
    static final String FONT = "System";

    private final GraphicsContext g;
    private final Colors c;
    private final double scale;

    PartPainter(GraphicsContext g, Colors c, double scale) {
        this.g = g;
        this.c = c;
        this.scale = scale;
    }

    boolean detailed() { return scale >= TEXT_MIN_SCALE; }

    /** Pixels to grid units, for line widths. */
    double px(double pixels) { return pixels / scale; }

    /**
     * Draws {@code p}. {@code live} gives the current value on pin {@code i} (in {@link PartType#pins}
     * order), or null when not simulating.
     */
    void draw(Part p, PartType t, IntFunction<Value> live) {
        g.save();
        g.translate(p.position().x(), p.position().y());
        g.rotate(p.rotation().ordinal() * 90);
        if (p.mirrored()) g.scale(-1, 1);
        g.setLineWidth(px(1.6));
        g.setLineCap(StrokeLineCap.ROUND);
        g.setLineJoin(StrokeLineJoin.ROUND);
        g.setStroke(c.ink());
        g.setFill(c.body());
        if (t == null) drawBox(p, null, "?" + p.type());
        else {
            String type = p.type();
            if (Geometry.isGate(type)) drawGate(type, t.size(p).y());
            else switch (type) {
                case "NOT", "BUFFER" -> drawUnary(type.equals("NOT"));
                case "TRISTATE" -> drawTriState();
                case "SWITCH" -> drawSwitch(live.apply(0));
                case "BUTTON" -> drawButton(live.apply(0));
                case "CLOCK" -> drawClock(live.apply(0));
                case "CONST" -> drawConst(PartLibrary.WIDTH.intValue(p), p.get("value"));
                case "LED" -> drawLed(live.apply(0), p.get("color"));
                case "PROBE" -> drawProbe(live.apply(0), p.get("radix"), t.size(p).x());
                case PartLibrary.PIN_IN -> drawPort(true, live.apply(0));
                case PartLibrary.PIN_OUT -> drawPort(false, live.apply(0));
                case PartLibrary.TUNNEL -> drawTunnel(PartLibrary.TUNNEL_LABEL.value(p));
                case PartLibrary.SUB -> drawBox(p, t, t.name());
                default -> drawBox(p, t, t.name().length() * 0.45 <= t.size(p).x() - 2 ? t.name() : t.id());
            }
            if (detailed()) drawPins(p, t);
        }
        g.restore();
    }

    private void drawPins(Part p, PartType t) {
        g.setFill(c.ink());
        double r = Math.max(px(2), 0.1);
        for (PartType.Pin pin : t.pins(p)) g.fillOval(pin.offset().x() - r, pin.offset().y() - r, 2 * r, 2 * r);
    }

    private void line(double x0, double y0, double x1, double y1) { g.strokeLine(x0, y0, x1, y1); }

    private void fillStroke() {
        g.fill();
        g.stroke();
    }

    private void bubble(double x, double y) {
        double r = 0.22;
        g.setFill(c.body());
        g.fillOval(x - r, y - r, 2 * r, 2 * r);
        g.strokeOval(x - r, y - r, 2 * r, 2 * r);
    }

    private void drawGate(String type, int h) {
        boolean inverted = type.startsWith("N") || type.equals("XNOR");
        String base = type.equals("XNOR") ? "XOR" : inverted ? type.substring(1) : type;
        double top = -0.5, bot = h + 0.5, mid = h / 2.0, right = 3.5;
        int inputs = h / 2 + 1;
        // Input leads end at the body's back edge (curved for OR/XOR).
        for (int i = 0; i < inputs; i++) {
            double y = 2 * i, end = 0.5;
            if (!base.equals("AND")) {
                double tt = (bot - y) / (bot - top);
                end = 0.4 + 1.4 * tt * (1 - tt);
            }
            line(0, y, end, y);
        }
        if (inverted) {
            bubble(right + 0.22, mid);
            line(right + 0.44, mid, 4, mid);
        } else line(right, mid, 4, mid);
        g.setFill(c.body());
        g.beginPath();
        if (base.equals("AND")) {
            double rx = 1.5;
            g.moveTo(0.5, top);
            g.lineTo(right - rx, top);
            g.arcTo(right, top, right, mid, Math.min(rx, (bot - top) / 2));
            g.arcTo(right, bot, right - rx, bot, Math.min(rx, (bot - top) / 2));
            g.lineTo(0.5, bot);
            g.closePath();
        } else {
            g.moveTo(0.4, top);
            g.quadraticCurveTo(2.3, top, right, mid);
            g.quadraticCurveTo(2.3, bot, 0.4, bot);
            g.quadraticCurveTo(1.1, mid, 0.4, top);
            g.closePath();
        }
        fillStroke();
        if (base.equals("XOR")) {
            g.beginPath();
            g.moveTo(0.05, top);
            g.quadraticCurveTo(0.75, mid, 0.05, bot);
            g.stroke();
        }
    }

    private void drawUnary(boolean invert) {
        line(0, 1, 0.5, 1);
        g.beginPath();
        g.moveTo(0.5, 0.15);
        g.lineTo(invert ? 2.3 : 2.6, 1);
        g.lineTo(0.5, 1.85);
        g.closePath();
        fillStroke();
        if (invert) {
            bubble(2.52, 1);
            line(2.74, 1, 3, 1);
        } else line(2.6, 1, 3, 1);
    }

    private void drawTriState() {
        line(0, 1, 0.8, 1);
        line(3.2, 1, 4, 1);
        line(2, 2, 2, 1.45);
        g.beginPath();
        g.moveTo(0.8, 0.1);
        g.lineTo(3.2, 1);
        g.lineTo(0.8, 1.9);
        g.closePath();
        fillStroke();
    }

    private void roundBox(double x0, double y0, double x1, double y1, double arc, Color fill) {
        g.setFill(fill);
        g.fillRoundRect(x0, y0, x1 - x0, y1 - y0, arc, arc);
        g.strokeRoundRect(x0, y0, x1 - x0, y1 - y0, arc, arc);
    }

    private void drawSwitch(Value v) {
        line(2.4, 1, 3, 1);
        roundBox(0, 0.2, 2.4, 1.8, 0.4, c.body());
        if (v != null && v.width() > 1) {
            text(format(v, "hex"), 1.2, 1, 0.9, TextAlignment.CENTER, c.text(), true);
            return;
        }
        boolean on = v != null && v.isOne();
        Color track = on ? c.one() : v == null || v.isFullyKnown() ? c.floating() : c.of(v);
        g.setFill(track.deriveColor(0, 1, 1, on ? 0.9 : 0.45));
        g.fillRoundRect(0.35, 0.6, 1.7, 0.8, 0.8, 0.8);
        g.setFill(c.body());
        double kx = on ? 1.25 : 0.35;
        g.fillOval(kx, 0.6, 0.8, 0.8);
        g.strokeOval(kx, 0.6, 0.8, 0.8);
    }

    private void drawButton(Value v) {
        line(2.4, 1, 3, 1);
        roundBox(0, 0.2, 2.4, 1.8, 0.3, c.body());
        boolean on = v != null && v.isOne();
        g.setFill(on ? c.one() : c.ink().deriveColor(0, 1, 1, 0.25));
        g.fillOval(0.6, 0.4, 1.2, 1.2);
        g.strokeOval(0.6, 0.4, 1.2, 1.2);
    }

    private void drawClock(Value v) {
        line(2.4, 1, 3, 1);
        roundBox(0, 0.2, 2.4, 1.8, 0.3, c.body());
        g.setStroke(v == null ? c.ink() : c.of(v));
        g.beginPath();
        g.moveTo(0.4, 1.4);
        g.lineTo(0.8, 1.4);
        g.lineTo(0.8, 0.6);
        g.lineTo(1.4, 0.6);
        g.lineTo(1.4, 1.4);
        g.lineTo(2.0, 1.4);
        g.lineTo(2.0, 0.6);
        g.stroke();
        g.setStroke(c.ink());
    }

    private void drawConst(int width, String raw) {
        line(1.5, 1, 2, 1);
        roundBox(0.2, 0.35, 1.5, 1.65, 0.2, c.body());
        String s;
        try {
            long n = PartLibrary.parseLong(raw == null ? "0x1" : raw);
            s = width == 1 ? String.valueOf(n & 1) : "0x" + Long.toHexString(n & Value.mask(width)).toUpperCase();
        } catch (IllegalArgumentException e) {
            s = "?";
        }
        text(s, 0.85, 1, 0.85, TextAlignment.CENTER, c.text(), true);
    }

    private void drawLed(Value v, String color) {
        line(0, 1, 0.4, 1);
        Color lit = Colors.led(color == null ? "red" : color);
        Color fill;
        if (v == null) fill = c.body();
        else if (v.isOne()) fill = lit;
        else if (v.isFullyKnown()) fill = lit.deriveColor(0, 0.5, 0.35, 0.6);
        else fill = c.body();
        if (v != null && v.isOne()) {
            g.setFill(lit.deriveColor(0, 1, 1, 0.25));
            g.fillOval(0.2, -0.2, 2.4, 2.4);
        }
        g.setFill(fill);
        g.fillOval(0.4, 0.2, 1.6, 1.6);
        g.setStroke(v != null && !v.isFullyKnown() ? c.of(v) : c.ink());
        g.strokeOval(0.4, 0.2, 1.6, 1.6);
        g.setStroke(c.ink());
    }

    private void drawProbe(Value v, String radix, int w) {
        line(0, 1, 0.4, 1);
        roundBox(0.4, 0.2, w, 1.8, 0.5, c.body());
        text(v == null ? "-" : format(v, radix == null ? "hex" : radix), (0.4 + w) / 2, 1, 0.9, TextAlignment.CENTER,
                v == null || v.isFullyKnown() ? c.text() : c.of(v), true);
    }

    private void drawPort(boolean input, Value v) {
        g.beginPath();
        if (input) {
            g.moveTo(0, -0.5);
            g.lineTo(1.3, -0.5);
            g.lineTo(1.8, 0);
            g.lineTo(1.3, 0.5);
            g.lineTo(0, 0.5);
        } else {
            g.moveTo(0.2, 0);
            g.lineTo(0.7, -0.5);
            g.lineTo(2, -0.5);
            g.lineTo(2, 0.5);
            g.lineTo(0.7, 0.5);
        }
        g.closePath();
        fillStroke();
        if (input) line(1.8, 0, 2, 0);
        else line(0, 0, 0.2, 0);
        if (v != null) text(v.width() == 1 ? format(v, "bin") : format(v, "hex"), input ? 0.75 : 1.3, 0, 0.75, TextAlignment.CENTER,
                v.isFullyKnown() ? c.text() : c.of(v), true);
    }

    private void drawTunnel(String label) {
        g.beginPath();
        g.moveTo(0, 0);
        g.lineTo(0.5, -0.5);
        g.lineTo(3, -0.5);
        g.lineTo(3, 0.5);
        g.lineTo(0.5, 0.5);
        g.closePath();
        fillStroke();
        text(label, 1.75, 0, 0.75, TextAlignment.CENTER, c.text(), true);
    }

    /** Generic part: a box with its name and pin names (also used for subcircuits). */
    private void drawBox(Part p, PartType t, String title) {
        Geometry.Box b = Geometry.localBox(p, t);
        roundBox(b.x0(), b.y0(), b.x1(), b.y1(), 0.3, c.body());
        if (t == null) {
            text(title, b.x0() + b.width() / 2, b.y0() + b.height() / 2, 0.8, TextAlignment.CENTER, c.error(), true);
            return;
        }
        List<PartType.Pin> pins = t.pins(p);
        double cx = b.x0() + b.width() / 2;
        // Title in the middle unless pins would collide with it.
        text(title, cx, b.y0() + b.height() / 2, 0.8, TextAlignment.CENTER, c.text(), true);
        for (PartType.Pin pin : pins) {
            Point o = pin.offset();
            if (pin.name().equals("CLK") && o.x() == b.x0()) {
                g.strokeLine(o.x(), o.y() - 0.35, o.x() + 0.45, o.y());
                g.strokeLine(o.x() + 0.45, o.y(), o.x(), o.y() + 0.35);
            }
            if (o.x() <= b.x0()) text(pin.name(), o.x() + 0.3, o.y(), 0.65, TextAlignment.LEFT, c.text(), false);
            else if (o.x() >= b.x1()) text(pin.name(), o.x() - 0.3, o.y(), 0.65, TextAlignment.RIGHT, c.text(), false);
            else if (o.y() >= b.y1()) text(pin.name(), o.x(), o.y() - 0.5, 0.6, TextAlignment.CENTER, c.text(), false);
            else text(pin.name(), o.x(), o.y() + 0.5, 0.6, TextAlignment.CENTER, c.text(), false);
        }
    }

    /**
     * Draws upright text at a local coordinate, whatever the part's rotation, so labels stay readable.
     * {@code size} is the font height in grid units.
     */
    void text(String s, double x, double y, double size, TextAlignment align, Color color, boolean bold) {
        double pxSize = size * scale;
        if (pxSize < 6 || s == null || s.isEmpty()) return;
        Point2D at = g.getTransform().transform(x, y);
        g.save();
        g.setTransform(new Affine());
        g.setFont(Font.font(FONT, bold ? FontWeight.BOLD : FontWeight.NORMAL, pxSize));
        g.setFill(color);
        g.setTextAlign(align);
        g.setTextBaseline(VPos.CENTER);
        g.fillText(s, at.getX(), at.getY());
        g.restore();
    }

    /** Formats a value in a probe radix: bin, hex, dec or signed. Unknown bits show as binary X/Z. */
    static String format(Value v, String radix) {
        if (v.isAllZ()) return "Z";
        if (!v.isFullyKnown()) return v.width() == 1 ? "X" : v.toBinaryString();
        return switch (radix) {
            case "bin" -> v.toBinaryString();
            case "dec" -> Long.toUnsignedString(v.val());
            case "signed" -> Long.toString(v.asSigned());
            default -> v.width() == 1 ? String.valueOf(v.val()) : "0x" + Long.toHexString(v.val()).toUpperCase();
        };
    }
}
