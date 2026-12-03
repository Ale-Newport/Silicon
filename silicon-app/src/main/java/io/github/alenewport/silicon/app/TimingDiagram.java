package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.logic.Value;
import java.util.List;
import javafx.geometry.Orientation;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

/**
 * Logic analyzer: waveforms of watched wires and pins. 1-bit signals draw as high/low lines, buses
 * as value cells; X is red and Z blue. Zoom and scroll through time; the mouse cursor shows the
 * time and every signal's value there. "Follow" keeps the latest time in view while running.
 */
final class TimingDiagram extends BorderPane {
    static final double NAME_W = 150, ROW_H = 26, HEADER_H = 20;

    private final MainWindow win;
    private final Canvas canvas = new Canvas();
    private final ScrollBar scroll = new ScrollBar();
    private final CheckBox follow = new CheckBox("Follow");
    private double pxPerUnit = 4;
    private double t0;
    private long now;
    private double cursorX = -1;
    private int selectedRow = -1;
    private long seenMod = -1;
    private boolean dirty = true;
    private boolean updatingScroll;
    private final ScrollBar rows = new ScrollBar();
    private int firstRow;
    /** A finished recording (a Verilog testbench) shown instead of the circuit's live signals, or null. */
    private Recorder fixed;
    private long fixedEnd;
    private final Label source = new Label("Circuit");

    private int visibleRows() { return Math.max(1, (int) ((canvas.getHeight() - HEADER_H) / ROW_H)); }

    private int maxFirstRow() { return Math.max(0, recorder().size() - visibleRows()); }

    private Recorder recorder() { return fixed != null ? fixed : win.engine().recorder(); }

    TimingDiagram(MainWindow win) {
        this.win = win;
        Button watch = button("Watch Selection", "Add the selected wires and part pins", win::watchSelection);
        Button remove = button("Remove", "Remove the highlighted signal (Delete)", this::removeSelected);
        Button clear = button("Clear", "Stop watching all signals (or close a testbench recording)", () -> {
            if (fixed != null) showLive();
            else win.engine().unwatchAll();
        });
        Button in = button("Zoom In", "Show less time", () -> zoom(2));
        Button out = button("Zoom Out", "Show more time", () -> zoom(0.5));
        follow.setSelected(true);
        follow.setTooltip(new Tooltip("Keep the latest simulation time in view"));
        follow.setOnAction(e -> dirty = true);
        source.getStyleClass().add("hint");
        ToolBar bar = new ToolBar(watch, remove, clear, new Label("  "), in, out, follow, new Label("  "), source);
        bar.getStyleClass().add("tool-strip");
        setTop(bar);
        Pane holder = new Pane(canvas);
        holder.setMinSize(100, 60);
        canvas.widthProperty().bind(holder.widthProperty());
        canvas.heightProperty().bind(holder.heightProperty());
        canvas.widthProperty().addListener(o -> dirty = true);
        canvas.heightProperty().addListener(o -> dirty = true);
        setCenter(holder);
        scroll.setOrientation(Orientation.HORIZONTAL);
        scroll.valueProperty().addListener((o, a, b) -> {
            if (updatingScroll) return;
            t0 = b.doubleValue();
            follow.setSelected(false);
            dirty = true;
        });
        setBottom(scroll);
        rows.setOrientation(Orientation.VERTICAL);
        rows.setMin(0);
        rows.setUnitIncrement(1);
        rows.setAccessibleText("Scroll signals");
        rows.valueProperty().addListener((o, a, b) -> {
            firstRow = (int) Math.round(b.doubleValue());
            dirty = true;
        });
        setRight(rows);
        canvas.setFocusTraversable(true);
        canvas.setAccessibleText("Timing diagram");
        canvas.setOnMouseMoved(e -> {
            cursorX = e.getX();
            dirty = true;
        });
        canvas.setOnMouseExited(e -> {
            cursorX = -1;
            dirty = true;
        });
        canvas.setOnMousePressed(e -> {
            canvas.requestFocus();
            int r = firstRow + (int) ((e.getY() - HEADER_H) / ROW_H);
            selectedRow = e.getY() > HEADER_H && r < recorder().size() ? r : -1;
            dirty = true;
        });
        canvas.setOnScroll(e -> {
            if (e.isShortcutDown() || e.isControlDown()) zoom(e.getDeltaY() > 0 ? 1.25 : 0.8);
            else if (e.getDeltaX() == 0 && !e.isShiftDown() && maxFirstRow() > 0) {
                rows.setValue(Math.max(0, Math.min(maxFirstRow(), firstRow - Math.signum(e.getDeltaY()))));
            } else {
                double d = e.getDeltaX() != 0 ? e.getDeltaX() : e.getDeltaY();
                t0 = Math.max(0, t0 - d / pxPerUnit);
                follow.setSelected(false);
            }
            dirty = true;
            e.consume();
        });
        canvas.setOnKeyPressed(e -> {
            int n = recorder().size();
            switch (e.getCode()) {
                case DELETE, BACK_SPACE -> removeSelected();
                case UP -> selectedRow = Math.max(0, selectedRow - 1);
                case DOWN -> selectedRow = Math.min(n - 1, selectedRow + 1);
                case PLUS, EQUALS, ADD -> zoom(2);
                case MINUS, SUBTRACT -> zoom(0.5);
                default -> { return; }
            }
            dirty = true;
            e.consume();
        });
        canvas.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.LEFT || e.getCode() == KeyCode.RIGHT) {
                t0 = Math.max(0, t0 + (e.getCode() == KeyCode.LEFT ? -1 : 1) * 50 / pxPerUnit);
                follow.setSelected(false);
                dirty = true;
                e.consume();
            }
        });
    }

    private static Button button(String text, String tip, Runnable r) {
        Button b = new Button(text);
        b.setTooltip(new Tooltip(tip));
        b.setAccessibleHelp(tip);
        b.setOnAction(e -> r.run());
        return b;
    }

    private void removeSelected() {
        if (selectedRow >= 0) {
            if (fixed != null) fixed.remove(selectedRow);
            else win.engine().unwatch(selectedRow);
        }
        selectedRow = -1;
        dirty = true;
    }

    /** Shows a finished recording that ends at time {@code end}, fitted to the view. */
    void showRecording(Recorder r, long end, String title) {
        fixed = r;
        fixedEnd = end;
        source.setText(title);
        selectedRow = -1;
        seenMod = -1;
        follow.setSelected(false);
        t0 = 0;
        pxPerUnit = Math.max(0.001, Math.min(200, (Math.max(canvas.getWidth(), 600) - NAME_W - 20) / Math.max(1, end)));
        dirty = true;
    }

    /** Back to the circuit's watched signals. */
    void showLive() {
        if (fixed == null) return;
        fixed = null;
        source.setText("Circuit");
        selectedRow = -1;
        seenMod = -1;
        follow.setSelected(true);
        dirty = true;
    }

    boolean showingRecording() { return fixed != null; }

    void zoom(double f) {
        double span = span();
        double centre = t0 + span / 2;
        pxPerUnit = Math.max(0.001, Math.min(200, pxPerUnit * f));
        if (!follow.isSelected()) t0 = Math.max(0, centre - span() / 2);
        dirty = true;
    }

    double pxPerUnit() { return pxPerUnit; }

    private double span() { return Math.max(1, (canvas.getWidth() - NAME_W) / pxPerUnit); }

    /** Called every animation pulse; redraws when new samples arrived or the view changed. */
    void pulse(SimEngine.Frame f) {
        Recorder rec = recorder();
        long time = fixed != null ? fixedEnd : f.time();
        if (rec.modCount() != seenMod || time != now) {
            seenMod = rec.modCount();
            if (time < now && fixed == null) t0 = 0;
            now = time;
            dirty = true;
        }
        if (!dirty || !isVisible() || canvas.getWidth() <= NAME_W) return;
        dirty = false;
        if (follow.isSelected()) t0 = Math.max(0, now - span() * 0.9);
        updatingScroll = true;
        scroll.setMin(0);
        scroll.setMax(Math.max(now, t0 + span()));
        scroll.setVisibleAmount(span());
        scroll.setValue(t0);
        updatingScroll = false;
        int max = maxFirstRow();
        rows.setMax(max);
        rows.setVisibleAmount(Math.max(1, visibleRows()));
        rows.setVisible(max > 0);
        rows.setManaged(max > 0);
        if (firstRow > max) rows.setValue(max);
        draw(rec.snapshot((long) Math.floor(t0), (long) Math.ceil(t0 + span()), firstRow, firstRow + visibleRows() + 1));
    }

    private double x(double t) { return NAME_W + (t - t0) * pxPerUnit; }

    private void draw(List<Recorder.Series> series) {
        GraphicsContext g = canvas.getGraphicsContext2D();
        Colors c = win.colors();
        double w = canvas.getWidth(), h = canvas.getHeight();
        g.setFill(c.background());
        g.fillRect(0, 0, w, h);
        g.setFont(Font.font(PartPainter.FONT, 12));
        g.setTextBaseline(VPos.CENTER);
        // Time axis.
        double step = niceStep(80 / pxPerUnit);
        g.setStroke(c.grid());
        g.setFill(c.floating());
        g.setTextAlign(TextAlignment.LEFT);
        for (double t = Math.ceil(t0 / step) * step; x(t) < w; t += step) {
            g.strokeLine(x(t) + 0.5, HEADER_H, x(t) + 0.5, h);
            g.fillText(Long.toString((long) t), x(t) + 3, HEADER_H / 2);
        }
        if (series.isEmpty()) {
            g.setFill(c.floating());
            g.fillText("Select wires or parts on the sheet and press \"Watch Selection\" to record their signals.", 12, HEADER_H + ROW_H);
        }
        double tEnd = Math.min(now, t0 + span());
        for (int r = firstRow; r < series.size(); r++) {
            Recorder.Series s = series.get(r);
            double top = HEADER_H + (r - firstRow) * ROW_H, y0 = top + 5, y1 = top + ROW_H - 5, ym = (y0 + y1) / 2;
            if (top > h) break;
            if (r == selectedRow) {
                g.setFill(c.selection().deriveColor(0, 1, 1, 0.15));
                g.fillRect(0, top, w, ROW_H);
            }
            g.save();
            g.beginPath();
            g.rect(NAME_W, top, w - NAME_W, ROW_H);
            g.clip();
            for (int k = 0; k < s.count(); k++) {
                double a = Math.max(t0, s.times()[k]), b = k + 1 < s.count() ? s.times()[k + 1] : tEnd;
                b = Math.min(b, tEnd);
                if (b < a) continue;
                double xa = x(a), xb = x(b);
                int j = s.lastInPixel(k, a, tEnd, pxPerUnit);
                if (j > k) {
                    // More transitions than pixels (zoomed out): one busy bar instead of sub-pixel segments.
                    g.setStroke(c.of(s.values()[j]));
                    g.setLineWidth(1);
                    g.strokeLine(xa + 0.5, y0, xa + 0.5, y1);
                    k = j;
                    continue;
                }
                Value v = s.values()[k];
                Color col = c.of(v);
                g.setStroke(col);
                g.setLineWidth(1.6);
                if (v.width() == 1 && v.isFullyKnown()) {
                    double y = v.isOne() ? y0 : y1;
                    g.strokeLine(xa, y, xb, y);
                    if (k > 0 && s.times()[k] >= t0) {
                        Value prev = s.values()[k - 1];
                        double py = prev.width() == 1 && prev.isFullyKnown() ? (prev.isOne() ? y0 : y1) : ym;
                        g.strokeLine(xa, py, xa, y);
                    }
                } else if (v.isAllZ()) {
                    g.strokeLine(xa, ym, xb, ym);
                } else {
                    double e = Math.min(3, (xb - xa) / 2);
                    g.beginPath();
                    g.moveTo(xa, ym);
                    g.lineTo(xa + e, y0);
                    g.lineTo(xb - e, y0);
                    g.lineTo(xb, ym);
                    g.lineTo(xb - e, y1);
                    g.lineTo(xa + e, y1);
                    g.closePath();
                    if (!v.isFullyKnown()) {
                        g.setFill(col.deriveColor(0, 1, 1, 0.3));
                        g.fill();
                    }
                    g.stroke();
                    String text = PartPainter.format(v, "hex");
                    if (xb - xa > text.length() * 7 + 8) {
                        g.setFill(c.text());
                        g.setTextAlign(TextAlignment.CENTER);
                        g.fillText(text, (Math.max(xa, NAME_W) + xb) / 2, ym);
                    }
                }
            }
            g.restore();
            g.setTextAlign(TextAlignment.LEFT);
            g.setFill(s.connected() ? c.text() : c.floating());
            String name = s.label() + (s.connected() ? "" : " (not connected)");
            if (cursorX > NAME_W) {
                Value v = s.at((long) Math.floor(t0 + (cursorX - NAME_W) / pxPerUnit));
                if (v != null) name += " = " + PartPainter.format(v, "hex");
            }
            g.fillText(name, 8, ym, NAME_W - 12);
            g.setStroke(c.grid());
            g.setLineWidth(1);
            g.strokeLine(0, top + ROW_H + 0.5, w, top + ROW_H + 0.5);
        }
        g.setStroke(c.gridMajor());
        g.strokeLine(NAME_W - 0.5, 0, NAME_W - 0.5, h);
        if (cursorX > NAME_W) {
            long t = (long) Math.floor(t0 + (cursorX - NAME_W) / pxPerUnit);
            g.setStroke(c.selection());
            g.setLineWidth(1);
            g.strokeLine(cursorX + 0.5, HEADER_H, cursorX + 0.5, h);
            g.setFill(c.selection());
            g.setFont(Font.font(PartPainter.FONT, FontWeight.BOLD, 12));
            g.fillText("t = " + t, Math.min(cursorX + 4, w - 70), HEADER_H / 2);
        }
        canvas.setAccessibleText("Timing diagram with " + series.size() + " signals, time " + (long) t0 + " to " + (long) tEnd);
    }

    private static double niceStep(double raw) {
        double p = Math.pow(10, Math.floor(Math.log10(Math.max(raw, 1e-9))));
        for (double m : new double[]{1, 2, 5, 10}) if (m * p >= raw) return Math.max(1, m * p);
        return Math.max(1, 10 * p);
    }
}
