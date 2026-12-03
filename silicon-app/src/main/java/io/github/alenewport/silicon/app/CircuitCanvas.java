package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import io.github.alenewport.silicon.schematic.Schematic;
import io.github.alenewport.silicon.schematic.Wire;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javafx.geometry.Point2D;
import javafx.geometry.VPos;
import javafx.scene.AccessibleRole;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.input.DragEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.input.ZoomEvent;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

/**
 * The schematic editor for one sheet instance: drawing (only when something changed), zoom and pan,
 * selection, moving, wiring, placement and live simulation values.
 */
final class CircuitCanvas extends Region {
    static final double BASE = 12, MIN_SCALE = 2, MAX_SCALE = 80;

    private final MainWindow win;
    private final EditorTab tab;
    private final Canvas canvas = new Canvas();
    private double scale = BASE, offX = 60, offY = 80;
    private boolean dirty = true;
    private SimEngine.Frame frame;
    private long seenVersion = -1;
    private Set<Point> junctions = Set.of();
    private boolean geometryChanged = true;

    final Set<String> selParts = new LinkedHashSet<>();
    final Set<Integer> selWires = new TreeSet<>();
    final Set<Integer> selNotes = new TreeSet<>();

    private enum Mode { NONE, MOVE, WIRE, WIRE_OR_SELECT, RUBBER, PAN }

    private Mode mode = Mode.NONE;
    private double pressX, pressY, lastX, lastY;
    private Point pressGrid;
    private boolean dragged;
    private final Map<String, Point> origParts = new HashMap<>();
    private final Map<Integer, Wire> origWires = new HashMap<>();
    private final Map<Integer, Schematic.Note> origNotes = new HashMap<>();
    private int pressedWire = -1;
    private Point wireStart;
    private List<Point> wirePreview;
    private Boolean horizontalFirst;
    /** The grid point and mode the wire preview was last computed for, so drags within a cell skip routing. */
    private Point previewTarget;
    private boolean previewRouted;
    private Palette.Item placing;
    private Point ghostAt;
    private Part pendingToggle;
    private String heldButton;
    private boolean spaceDown;
    private Point hoverPin;
    private int pasteCount;
    private String lastPaste;

    CircuitCanvas(MainWindow win, EditorTab tab) {
        this.win = win;
        this.tab = tab;
        getChildren().add(canvas);
        setFocusTraversable(true);
        setAccessibleRole(AccessibleRole.NODE);
        setAccessibleHelp("Circuit editor. Arrow keys move the selection, R rotates, M mirrors, Delete removes, Escape cancels.");
        setMinSize(100, 100);
        focusedProperty().addListener((o, a, b) -> dirty = true);
        addEventHandler(MouseEvent.MOUSE_PRESSED, this::pressed);
        addEventHandler(MouseEvent.MOUSE_DRAGGED, this::dragged);
        addEventHandler(MouseEvent.MOUSE_RELEASED, this::released);
        addEventHandler(MouseEvent.MOUSE_MOVED, this::moved);
        addEventHandler(MouseEvent.MOUSE_CLICKED, this::clicked);
        addEventHandler(MouseEvent.MOUSE_EXITED, e -> { ghostAt = null; hoverPin = null; dirty = true; });
        addEventHandler(ScrollEvent.SCROLL, this::scrolled);
        addEventHandler(ZoomEvent.ZOOM, e -> zoomAt(e.getZoomFactor(), e.getX(), e.getY()));
        addEventHandler(KeyEvent.KEY_PRESSED, this::keyPressed);
        addEventHandler(KeyEvent.KEY_RELEASED, e -> { if (e.getCode() == KeyCode.SPACE) spaceDown = false; });
        setOnDragOver(e -> {
            if (e.getDragboard().hasString() && Palette.Item.parse(e.getDragboard().getString()) != null) {
                e.acceptTransferModes(TransferMode.COPY);
                ghostAt = null;
            }
            e.consume();
        });
        setOnDragDropped(this::dropped);
    }

    @Override
    protected void layoutChildren() {
        if (canvas.getWidth() != getWidth() || canvas.getHeight() != getHeight()) {
            canvas.setWidth(getWidth());
            canvas.setHeight(getHeight());
            dirty = true;
            paintIfDirty();
        }
    }

    // ---- model access -------------------------------------------------------------------------

    Schematic sheet() { return tab.schematic(); }

    private PartType type(Part p) { return win.typeOf(p); }

    List<Part> selectedParts() {
        Schematic s = sheet();
        List<Part> out = new ArrayList<>();
        if (s == null) return out;
        for (String id : selParts) {
            Part p = s.part(id);
            if (p != null) out.add(p);
        }
        return out;
    }

    boolean hasSelection() { return !selParts.isEmpty() || !selWires.isEmpty() || !selNotes.isEmpty(); }

    void clearSelection() {
        if (!hasSelection()) return;
        selParts.clear();
        selWires.clear();
        selNotes.clear();
        selectionChanged();
    }

    void select(String partId) {
        selParts.clear();
        selWires.clear();
        selNotes.clear();
        if (partId != null) selParts.add(partId);
        selectionChanged();
    }

    private void selectionChanged() {
        dirty = true;
        win.selectionChanged(tab);
    }

    /** Called after any model change (edit, undo) so caches and stale selections are dropped. */
    void modelChanged() {
        Schematic s = sheet();
        if (s != null) {
            selParts.removeIf(id -> s.part(id) == null);
            selWires.removeIf(i -> i >= s.wires().size());
            selNotes.removeIf(i -> i >= s.notes().size());
        }
        geometryChanged = true;
        dirty = true;
    }

    void markDirty() { dirty = true; }

    // ---- view transform ----------------------------------------------------------------------

    double scale() { return scale; }

    Point2D toWorld(double sx, double sy) { return new Point2D((sx - offX) / scale, (sy - offY) / scale); }

    Point2D toScreen(double gx, double gy) { return new Point2D(offX + gx * scale, offY + gy * scale); }

    /** Screen position of a grid point, for tests and scripted demos. */
    Point2D screenPoint(double gx, double gy) { return localToScreen(offX + gx * scale, offY + gy * scale); }

    void zoomAt(double factor, double sx, double sy) {
        double ns = Math.max(MIN_SCALE, Math.min(MAX_SCALE, scale * factor));
        Point2D w = toWorld(sx, sy);
        scale = ns;
        offX = sx - w.getX() * scale;
        offY = sy - w.getY() * scale;
        dirty = true;
        win.zoomChanged(this);
    }

    void zoom(double factor) { zoomAt(factor, getWidth() / 2, getHeight() / 2); }

    void resetZoom() { zoom(BASE / scale); }

    /** Fits the whole sheet in view (or centres the origin when empty). */
    void fit() {
        Schematic s = sheet();
        Geometry.Box b = s == null ? null : Geometry.contentBounds(s, this::type);
        double w = Math.max(getWidth(), 400), h = Math.max(getHeight(), 300);
        if (b == null) {
            scale = BASE;
            offX = w / 2;
            offY = h / 2;
        } else {
            b = b.grow(3);
            scale = Math.max(MIN_SCALE, Math.min(BASE * 2.5, Math.min(w / b.width(), h / b.height())));
            offX = (w - b.width() * scale) / 2 - b.x0() * scale;
            offY = (h - b.height() * scale) / 2 - b.y0() * scale;
        }
        dirty = true;
        win.zoomChanged(this);
    }

    /** Sets the zoom (pixels per grid unit) and centres grid point ({@code gx}, {@code gy}). */
    void setView(double pixelsPerUnit, double gx, double gy) {
        scale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, pixelsPerUnit));
        offX = getWidth() / 2 - gx * scale;
        offY = getHeight() / 2 - gy * scale;
        dirty = true;
        win.zoomChanged(this);
    }

    /** Scrolls so that grid point {@code p} is in the middle of the view. */
    void centerOn(Point p) {
        offX = getWidth() / 2 - p.x() * scale;
        offY = getHeight() / 2 - p.y() * scale;
        dirty = true;
    }

    private Point center() {
        return Geometry.snap((getWidth() / 2 - offX) / scale, (getHeight() / 2 - offY) / scale);
    }

    // ---- live values -------------------------------------------------------------------------

    /** Called every animation pulse with the latest simulation frame; repaints only when needed. */
    void pulse(SimEngine.Frame f) {
        if (f != frame) {
            frame = f;
            dirty = true;
        }
        if (win.doc().version() != seenVersion) {
            seenVersion = win.doc().version();
            geometryChanged = true;
            dirty = true;
        }
        paintIfDirty();
    }

    private boolean live() {
        return frame != null && frame.elab() != null && frame.version() == win.doc().version() && tab.root().equals(frame.root());
    }

    private Net wireNet(int i) {
        if (!live()) return null;
        Net[] nets = frame.elab().wireNets().get(tab.path());
        return nets == null || i >= nets.length ? null : nets[i];
    }

    /** Current value on pin {@code index} of {@code p}, or null when unknown or not simulating. */
    Value pinValue(Part p, int index) {
        if (!live()) return null;
        Component comp = frame.elab().component(tab.path() + p.id());
        Net n = SimEngine.pinNet(comp, index);
        if (n == null) {
            PartType t = type(p);
            if (t == null || index >= t.pins(p).size()) return null;
            Point at = p.pinPosition(t.pins(p).get(index).offset());
            List<Wire> ws = sheet().wires();
            for (int i = 0; i < ws.size() && n == null; i++) if (ws.get(i).contains(at)) n = wireNet(i);
        }
        return frame.value(n);
    }

    /** Value of a part's first pin: the LED, probe or switch state. */
    Value liveValue(String partId) {
        Part p = sheet() == null ? null : sheet().part(partId);
        return p == null ? null : pinValue(p, 0);
    }

    private boolean isPokable(Part p) {
        String t = p.type();
        return (t.equals("SWITCH") || t.equals("BUTTON") || t.equals(PartLibrary.PIN_IN)) && live() && frame.running()
                && frame.elab().inputs().containsKey(tab.path() + p.id());
    }

    // ---- painting ----------------------------------------------------------------------------

    void paintIfDirty() {
        if (!dirty || getWidth() <= 0 || getHeight() <= 0) return;
        dirty = false;
        Schematic s = sheet();
        if (s != null && geometryChanged) {
            junctions = Geometry.junctions(s, this::type);
            geometryChanged = false;
        }
        paint(canvas.getGraphicsContext2D(), getWidth(), getHeight(), scale, offX, offY, true);
    }

    /** Paints the sheet; {@code interactive} adds the grid, selection, previews and focus ring. */
    void paint(GraphicsContext g, double w, double h, double sc, double ox, double oy, boolean interactive) {
        Colors c = win.colors();
        Schematic s = sheet();
        g.save();
        g.setFill(c.background());
        g.fillRect(0, 0, w, h);
        if (interactive) drawGrid(g, c, w, h, sc, ox, oy);
        if (s == null) {
            g.restore();
            return;
        }
        Geometry.Box view = new Geometry.Box(-ox / sc - 2, -oy / sc - 2, (w - ox) / sc + 2, (h - oy) / sc + 2);
        g.translate(ox, oy);
        g.scale(sc, sc);
        PartPainter painter = new PartPainter(g, c, sc);
        Set<String> problems = interactive ? win.problemParts(tab) : Set.of();
        Set<String> errors = interactive ? win.errorParts(tab) : Set.of();

        // Wires.
        g.setLineCap(StrokeLineCap.ROUND);
        List<Wire> wires = s.wires();
        for (int i = 0; i < wires.size(); i++) {
            Wire wire = wires.get(i);
            if (!view.intersects(Geometry.Box.of(wire.a().x(), wire.a().y(), wire.b().x(), wire.b().y()))) continue;
            Net n = wireNet(i);
            boolean bus = n != null && n.width() > 1;
            if (interactive && selWires.contains(i)) {
                g.setStroke(c.selection().deriveColor(0, 1, 1, 0.45));
                g.setLineWidth(painter.px(bus ? 10 : 8));
                g.strokeLine(wire.a().x(), wire.a().y(), wire.b().x(), wire.b().y());
            }
            Value v = n == null ? null : frame.value(n);
            g.setStroke(live() ? c.of(v) : c.ink());
            g.setLineWidth(painter.px(bus ? 4 : 2));
            g.strokeLine(wire.a().x(), wire.a().y(), wire.b().x(), wire.b().y());
            if (bus && v != null && painter.detailed() && wireLength(wire) * sc > 48) {
                double mx = (wire.a().x() + wire.b().x()) / 2.0, my = (wire.a().y() + wire.b().y()) / 2.0;
                boolean horiz = wire.a().y() == wire.b().y();
                painter.text(PartPainter.format(v, "hex"), mx + (horiz ? 0 : 0.4), my - (horiz ? 0.6 : 0), 0.7,
                        horiz ? TextAlignment.CENTER : TextAlignment.LEFT, c.of(v), true);
            }
        }
        for (Point j : junctions) {
            if (!view.contains(j.x(), j.y())) continue;
            Color col = c.ink();
            if (live()) for (int i = 0; i < wires.size(); i++) if (wires.get(i).contains(j)) { col = c.of(frame.value(wireNet(i))); break; }
            double r = Math.max(0.22, painter.px(3));
            g.setFill(col);
            g.fillOval(j.x() - r, j.y() - r, 2 * r, 2 * r);
        }

        // Parts.
        for (Part p : s.parts()) {
            PartType t = type(p);
            Geometry.Box b = Geometry.bounds(p, t);
            if (!view.intersects(b)) continue;
            boolean selected = interactive && selParts.contains(p.id());
            if (selected) {
                g.setFill(c.selection().deriveColor(0, 1, 1, 0.12));
                g.fillRoundRect(b.x0() - 0.3, b.y0() - 0.3, b.width() + 0.6, b.height() + 0.6, 0.6, 0.6);
            }
            painter.draw(p, t, i -> pinValue(p, i));
            String label = PartLibrary.LABEL.value(p);
            if (!label.isEmpty() && !p.type().equals(PartLibrary.TUNNEL))
                painter.text(label, (b.x0() + b.x1()) / 2, b.y0() - 0.55, 0.75, TextAlignment.CENTER, c.text(), false);
            if (p.type().equals(PartLibrary.SUB) && painter.detailed())
                painter.text(p.id(), b.x1(), b.y1() + 0.6, 0.6, TextAlignment.RIGHT, c.floating(), false);
            if (problems.contains(p.id()) || selected) {
                g.setStroke(selected ? c.selection() : errors.contains(p.id()) ? c.error() : c.warning());
                g.setLineWidth(painter.px(selected ? 1.5 : 2));
                g.setLineDashes(selected ? null : new double[]{painter.px(5), painter.px(3)});
                g.strokeRoundRect(b.x0() - 0.3, b.y0() - 0.3, b.width() + 0.6, b.height() + 0.6, 0.6, 0.6);
                g.setLineDashes((double[]) null);
            }
        }

        // Notes.
        for (int i = 0; i < s.notes().size(); i++) {
            Schematic.Note n = s.notes().get(i);
            Geometry.Box b = Geometry.noteBox(n);
            if (!view.intersects(b)) continue;
            if (interactive && selNotes.contains(i)) {
                g.setFill(c.selection().deriveColor(0, 1, 1, 0.15));
                g.fillRect(b.x0() - 0.2, b.y0() - 0.2, b.width() + 0.4, b.height() + 0.4);
            }
            String[] lines = n.text().split("\n", -1);
            for (int k = 0; k < lines.length; k++)
                painter.text(lines[k], n.at().x(), n.at().y() - 0.4 + k * 1.2, 0.9, TextAlignment.LEFT, c.text(), false);
        }

        if (interactive) drawOverlays(g, c, painter);
        g.restore();
        if (interactive && isFocused()) {
            g.setStroke(c.selection().deriveColor(0, 1, 1, 0.6));
            g.setLineWidth(2);
            g.strokeRect(1, 1, w - 2, h - 2);
        }
    }

    private static double wireLength(Wire w) {
        return Math.abs(w.a().x() - w.b().x()) + Math.abs(w.a().y() - w.b().y());
    }

    private void drawGrid(GraphicsContext g, Colors c, double w, double h, double sc, double ox, double oy) {
        int step = sc >= 6 ? 1 : sc >= 3 ? 5 : 10;
        double x0 = Math.floor(-ox / sc / step) * step, y0 = Math.floor(-oy / sc / step) * step;
        g.setLineWidth(1);
        for (double x = x0; ox + x * sc <= w; x += step) {
            g.setStroke(Math.round(x) % 10 == 0 ? c.gridMajor() : c.grid());
            double sx = Math.round(ox + x * sc) + 0.5;
            g.strokeLine(sx, 0, sx, h);
        }
        for (double y = y0; oy + y * sc <= h; y += step) {
            g.setStroke(Math.round(y) % 10 == 0 ? c.gridMajor() : c.grid());
            double sy = Math.round(oy + y * sc) + 0.5;
            g.strokeLine(0, sy, w, sy);
        }
    }

    private void drawOverlays(GraphicsContext g, Colors c, PartPainter painter) {
        if (hoverPin != null && mode == Mode.NONE || mode == Mode.WIRE && hoverPin != null) {
            g.setStroke(c.selection());
            g.setLineWidth(painter.px(2));
            g.strokeOval(hoverPin.x() - 0.4, hoverPin.y() - 0.4, 0.8, 0.8);
        }
        if (mode == Mode.WIRE && wirePreview != null) {
            g.setStroke(c.selection());
            g.setLineWidth(painter.px(2.5));
            g.setLineDashes(painter.px(6), painter.px(4));
            for (int i = 1; i < wirePreview.size(); i++) {
                Point a = wirePreview.get(i - 1), b = wirePreview.get(i);
                g.strokeLine(a.x(), a.y(), b.x(), b.y());
            }
            g.setLineDashes((double[]) null);
        }
        if (mode == Mode.RUBBER && dragged) {
            Point2D a = toWorld(pressX, pressY), b = toWorld(lastX, lastY);
            Geometry.Box r = Geometry.Box.of(a.getX(), a.getY(), b.getX(), b.getY());
            g.setFill(c.selection().deriveColor(0, 1, 1, 0.1));
            g.fillRect(r.x0(), r.y0(), r.width(), r.height());
            g.setStroke(c.selection());
            g.setLineWidth(painter.px(1));
            g.strokeRect(r.x0(), r.y0(), r.width(), r.height());
        }
        if (placing != null && ghostAt != null) {
            Part ghost = placing.create("ghost", ghostAt);
            g.save();
            g.setGlobalAlpha(0.55);
            painter.draw(ghost, win.typeOf(ghost), i -> null);
            g.restore();
        }
        if (sheet() != null && sheet().parts().isEmpty() && sheet().wires().isEmpty() && placing == null) {
            g.save();
            g.setTransform(new javafx.scene.transform.Affine());
            g.setFill(c.floating());
            g.setFont(Font.font(PartPainter.FONT, FontWeight.NORMAL, 15));
            g.setTextAlign(TextAlignment.CENTER);
            g.setTextBaseline(VPos.CENTER);
            g.fillText("Click a part in the palette, then click here to place it. Drag from a pin to draw a wire.", getWidth() / 2, getHeight() / 2);
            g.restore();
        }
    }

    // ---- mouse -------------------------------------------------------------------------------

    private double pinTolerance() { return Math.max(0.35, 7 / scale); }

    private double wireTolerance() { return Math.max(0.25, 5 / scale); }

    private void pressed(MouseEvent e) {
        requestFocus();
        Schematic s = sheet();
        if (s == null) return;
        pressX = lastX = e.getX();
        pressY = lastY = e.getY();
        dragged = false;
        Point2D w = toWorld(e.getX(), e.getY());
        pressGrid = Geometry.snap(w.getX(), w.getY());
        pendingToggle = null;
        if (e.getButton() == MouseButton.MIDDLE || e.getButton() == MouseButton.PRIMARY && spaceDown) {
            mode = Mode.PAN;
            setCursor(Cursor.CLOSED_HAND);
            return;
        }
        if (e.getButton() == MouseButton.SECONDARY) {
            contextMenu(e, w);
            return;
        }
        if (e.getButton() != MouseButton.PRIMARY) return;
        if (placing != null) {
            place(placing, placing.originFor(pressGrid, win), !e.isShiftDown());
            return;
        }
        Geometry.PinHit pin = Geometry.pinAt(s, this::type, w.getX(), w.getY(), pinTolerance());
        Part part = Geometry.partAt(s, this::type, w.getX(), w.getY());
        int note = noteAt(w);
        int wire = Geometry.wireAt(s, w.getX(), w.getY(), wireTolerance());
        boolean shift = e.isShiftDown();
        if (part != null && isPokable(part) && !shift) {
            if (part.type().equals("BUTTON")) {
                heldButton = tab.path() + part.id();
                win.engine().setInput(heldButton, Value.ONE);
            } else pendingToggle = part;
        }
        if (pin != null && pendingToggle == null && heldButton == null) {
            startWire(pin.at());
            mode = Mode.WIRE;
        } else if (part != null) {
            if (shift) toggle(selParts, part.id());
            else if (!selParts.contains(part.id())) select(part.id());
            startMove();
        } else if (note >= 0) {
            if (shift) toggle(selNotes, note);
            else if (!selNotes.contains(note)) {
                selParts.clear();
                selWires.clear();
                selNotes.clear();
                selNotes.add(note);
                selectionChanged();
            }
            startMove();
        } else if (wire >= 0) {
            if (shift) {
                toggle(selWires, wire);
                mode = Mode.NONE;
            } else if (selWires.contains(wire)) startMove();
            else {
                pressedWire = wire;
                startWire(nearestOnWire(s.wires().get(wire), w));
                mode = Mode.WIRE_OR_SELECT;
            }
        } else {
            if (!shift) clearSelection();
            mode = Mode.RUBBER;
        }
        dirty = true;
    }

    private static <T> void toggle(Set<T> set, T v) {
        if (!set.remove(v)) set.add(v);
    }

    private Point nearestOnWire(Wire wire, Point2D w) {
        Point p = Geometry.snap(w.getX(), w.getY());
        return wire.a().x() == wire.b().x() ? new Point(wire.a().x(), p.y()) : new Point(p.x(), wire.a().y());
    }

    private void startWire(Point from) {
        wireStart = from;
        wirePreview = List.of(from);
        horizontalFirst = null;
        previewTarget = null;
    }

    private void startMove() {
        mode = Mode.MOVE;
        if (!selParts.isEmpty() || !selWires.isEmpty() || !selNotes.isEmpty()) selectionChanged();
        origParts.clear();
        origWires.clear();
        origNotes.clear();
        for (Part p : selectedParts()) origParts.put(p.id(), p.position());
        for (int i : selWires) origWires.put(i, sheet().wires().get(i));
        for (int i : selNotes) origNotes.put(i, sheet().notes().get(i));
    }

    private void dragged(MouseEvent e) {
        double dx = e.getX() - lastX, dy = e.getY() - lastY;
        lastX = e.getX();
        lastY = e.getY();
        if (Math.hypot(e.getX() - pressX, e.getY() - pressY) > 3) dragged = true;
        Point2D w = toWorld(e.getX(), e.getY());
        Point at = Geometry.snap(w.getX(), w.getY());
        switch (mode) {
            case PAN -> {
                offX += dx;
                offY += dy;
            }
            case MOVE -> {
                if (!dragged) return;
                pendingToggle = null;
                moveSelection(at.x() - pressGrid.x(), at.y() - pressGrid.y());
            }
            case WIRE_OR_SELECT, WIRE -> {
                if (!dragged) return;
                mode = Mode.WIRE;
                updateWirePreview(at, e.isAltDown() || win.autoRoute());
                updateHover(w);
            }
            default -> { }
        }
        dirty = true;
    }

    private void moveSelection(int dx, int dy) {
        Schematic s = sheet();
        for (Map.Entry<String, Point> en : origParts.entrySet()) {
            Part p = s.part(en.getKey());
            if (p != null) p.moveTo(new Point(en.getValue().x() + dx, en.getValue().y() + dy));
        }
        for (Map.Entry<Integer, Wire> en : origWires.entrySet()) {
            Wire o = en.getValue();
            s.wires().set(en.getKey(), new Wire(new Point(o.a().x() + dx, o.a().y() + dy), new Point(o.b().x() + dx, o.b().y() + dy)));
        }
        for (Map.Entry<Integer, Schematic.Note> en : origNotes.entrySet()) {
            Schematic.Note o = en.getValue();
            s.notes().set(en.getKey(), new Schematic.Note(new Point(o.at().x() + dx, o.at().y() + dy), o.text()));
        }
        geometryChanged = true;
    }

    private void updateWirePreview(Point to, boolean route) {
        if (to.equals(previewTarget) && route == previewRouted) return;
        previewTarget = to;
        previewRouted = route;
        if (horizontalFirst == null && !to.equals(wireStart))
            horizontalFirst = Math.abs(to.x() - wireStart.x()) >= Math.abs(to.y() - wireStart.y());
        List<Point> r = route ? Router.route(wireStart, to, obstacles(), sheet().wires()) : null;
        wirePreview = r != null ? r : Router.lShape(wireStart, to, horizontalFirst == null || horizontalFirst);
    }

    private List<Geometry.Box> obstacles() {
        List<Geometry.Box> out = new ArrayList<>();
        for (Part p : sheet().parts()) out.add(Geometry.bounds(p, type(p)));
        return out;
    }

    private void released(MouseEvent e) {
        if (heldButton != null) {
            win.engine().setInput(heldButton, Value.ZERO);
            heldButton = null;
        }
        switch (mode) {
            case PAN -> setCursor(Cursor.DEFAULT);
            case MOVE -> {
                if (dragged) win.commit();
                else if (pendingToggle != null) win.engine().toggle(tab.path() + pendingToggle.id());
            }
            case WIRE -> {
                List<Wire> ws = Router.wires(wirePreview);
                if (!ws.isEmpty()) {
                    // New wires stay unselected so the next drag from them starts a branch, not a move.
                    sheet().wires().addAll(ws);
                    selParts.clear();
                    selNotes.clear();
                    selWires.clear();
                    win.commit();
                    selectionChanged();
                }
            }
            case WIRE_OR_SELECT -> {
                selParts.clear();
                selNotes.clear();
                selWires.clear();
                selWires.add(pressedWire);
                selectionChanged();
            }
            case RUBBER -> {
                if (dragged) rubberSelect(e.isShiftDown());
            }
            default -> { }
        }
        pendingToggle = null;
        mode = Mode.NONE;
        wirePreview = null;
        hoverPin = null;
        dirty = true;
    }

    private void rubberSelect(boolean add) {
        Point2D a = toWorld(pressX, pressY), b = toWorld(lastX, lastY);
        Geometry.Box r = Geometry.Box.of(a.getX(), a.getY(), b.getX(), b.getY());
        Schematic s = sheet();
        if (!add) {
            selParts.clear();
            selWires.clear();
            selNotes.clear();
        }
        for (Part p : s.parts()) if (r.intersects(Geometry.bounds(p, type(p)))) selParts.add(p.id());
        for (int i = 0; i < s.wires().size(); i++) {
            Wire w = s.wires().get(i);
            if (r.contains(w.a().x(), w.a().y()) && r.contains(w.b().x(), w.b().y())) selWires.add(i);
        }
        for (int i = 0; i < s.notes().size(); i++) if (r.intersects(Geometry.noteBox(s.notes().get(i)))) selNotes.add(i);
        selectionChanged();
    }

    private void moved(MouseEvent e) {
        Point2D w = toWorld(e.getX(), e.getY());
        if (placing != null) {
            Point g = placing.originFor(Geometry.snap(w.getX(), w.getY()), win);
            if (!g.equals(ghostAt)) {
                ghostAt = g;
                dirty = true;
            }
            return;
        }
        updateHover(w);
    }

    private void updateHover(Point2D w) {
        Schematic s = sheet();
        if (s == null) return;
        Geometry.PinHit pin = Geometry.pinAt(s, this::type, w.getX(), w.getY(), pinTolerance());
        Point p = pin == null ? null : pin.at();
        if (p == null ? hoverPin != null : !p.equals(hoverPin)) {
            hoverPin = p;
            setCursor(p != null ? Cursor.CROSSHAIR : Cursor.DEFAULT);
            dirty = true;
        }
    }

    private void clicked(MouseEvent e) {
        if (e.getButton() != MouseButton.PRIMARY || e.getClickCount() != 2 || dragged) return;
        Schematic s = sheet();
        Point2D w = toWorld(e.getX(), e.getY());
        Part part = Geometry.partAt(s, this::type, w.getX(), w.getY());
        if (part != null && part.type().equals(PartLibrary.SUB)) tab.enter(part);
        else if (part != null) win.focusInspector();
        else {
            int note = noteAt(w);
            if (note >= 0) win.editNote(tab, note);
        }
    }

    private int noteAt(Point2D w) {
        Schematic s = sheet();
        for (int i = s.notes().size() - 1; i >= 0; i--) if (Geometry.noteBox(s.notes().get(i)).contains(w.getX(), w.getY())) return i;
        return -1;
    }

    private void scrolled(ScrollEvent e) {
        if (e.getDeltaX() == 0 && e.getDeltaY() == 0) return;
        boolean trackpad = e.getTouchCount() > 0 || e.isInertia() || e.getDeltaX() != 0;
        if (e.isShortcutDown() || e.isControlDown() || !trackpad && !e.isShiftDown()) {
            zoomAt(Math.pow(1.0015, e.getDeltaY()), e.getX(), e.getY());
        } else {
            offX += e.getDeltaX();
            offY += e.getDeltaY();
            dirty = true;
        }
        e.consume();
    }

    private void contextMenu(MouseEvent e, Point2D w) {
        Schematic s = sheet();
        Part part = Geometry.partAt(s, this::type, w.getX(), w.getY());
        int wire = Geometry.wireAt(s, w.getX(), w.getY(), wireTolerance());
        if (part != null && !selParts.contains(part.id())) select(part.id());
        else if (part == null && wire >= 0 && !selWires.contains(wire)) {
            selParts.clear();
            selNotes.clear();
            selWires.clear();
            selWires.add(wire);
            selectionChanged();
        }
        ContextMenu menu = new ContextMenu();
        if (part != null && part.type().equals(PartLibrary.SUB)) menu.getItems().add(item("Open Subcircuit", () -> tab.enter(part)));
        if (hasSelection()) {
            menu.getItems().addAll(item("Watch in Timing Diagram", win::watchSelection), new SeparatorMenuItem(),
                    item("Rotate", this::rotateSelection), item("Mirror", this::mirrorSelection),
                    item("Duplicate", this::duplicate), item("Delete", this::deleteSelection));
        } else {
            Point at = Geometry.snap(w.getX(), w.getY());
            menu.getItems().addAll(item("Add Note Here...", () -> win.addNote(tab, at)), item("Paste", this::paste));
        }
        menu.show(this, e.getScreenX(), e.getScreenY());
    }

    private static MenuItem item(String text, Runnable r) {
        MenuItem m = new MenuItem(text);
        m.setOnAction(ev -> r.run());
        return m;
    }

    private void dropped(DragEvent e) {
        Palette.Item item = e.getDragboard().hasString() ? Palette.Item.parse(e.getDragboard().getString()) : null;
        if (item != null) {
            Point2D w = toWorld(e.getX(), e.getY());
            place(item, item.originFor(Geometry.snap(w.getX(), w.getY()), win), true);
            requestFocus();
        }
        e.setDropCompleted(item != null);
        e.consume();
    }

    private void keyPressed(KeyEvent e) {
        switch (e.getCode()) {
            case SPACE -> spaceDown = true;
            case ESCAPE -> {
                if (placing != null) armPlacement(null);
                else if (mode != Mode.NONE) {
                    if (mode == Mode.MOVE && dragged) {
                        win.doc().revert();
                        win.modelReverted();
                    }
                    mode = Mode.NONE;
                    wirePreview = null;
                } else clearSelection();
            }
            case BACK_SPACE -> deleteSelection();
            case LEFT, RIGHT, UP, DOWN -> {
                int dx = e.getCode() == KeyCode.LEFT ? -1 : e.getCode() == KeyCode.RIGHT ? 1 : 0;
                int dy = e.getCode() == KeyCode.UP ? -1 : e.getCode() == KeyCode.DOWN ? 1 : 0;
                if (hasSelection()) {
                    startMove();
                    moveSelection(dx, dy);
                    mode = Mode.NONE;
                    win.commit();
                } else {
                    offX -= dx * scale * 4;
                    offY -= dy * scale * 4;
                }
            }
            case PLUS, EQUALS, ADD -> { if (!e.isShortcutDown()) zoom(1.25); else return; }
            case MINUS, SUBTRACT -> { if (!e.isShortcutDown()) zoom(0.8); else return; }
            case ENTER -> {
                List<Part> sel = selectedParts();
                if (sel.size() == 1 && sel.getFirst().type().equals(PartLibrary.SUB)) tab.enter(sel.getFirst());
                else if (sel.size() == 1 && isPokable(sel.getFirst())) win.engine().toggle(tab.path() + sel.getFirst().id());
                else return;
            }
            default -> { return; }
        }
        dirty = true;
        e.consume();
    }

    // ---- editing commands ----------------------------------------------------------------------

    /** Arms click-to-place for a palette item (null cancels). */
    void armPlacement(Palette.Item item) {
        placing = item;
        ghostAt = null;
        setCursor(item == null ? Cursor.DEFAULT : Cursor.CROSSHAIR);
        dirty = true;
        win.status(item == null ? "" : "Click on the sheet to place " + item.name() + " (Shift-click to place several, Escape to stop).");
    }

    boolean isPlacing() { return placing != null; }

    /** Places an item in the middle of the view (keyboard placement). */
    void placeAtCenter(Palette.Item item) {
        place(item, item.originFor(center(), win), true);
        requestFocus();
    }

    /** Adds a new part at {@code origin}, selects it and records the edit. */
    Part place(Palette.Item item, Point origin, boolean finish) {
        Schematic s = sheet();
        if (s == null) return null;
        Part p = item.create(s.newId(item.idPrefix()), origin);
        s.add(p);
        if (finish) armPlacement(null);
        win.commit();
        select(p.id());
        return p;
    }

    void deleteSelection() {
        Schematic s = sheet();
        if (s == null || !hasSelection()) return;
        s.parts().removeIf(p -> selParts.contains(p.id()));
        for (int i : new TreeSet<>(selWires).descendingSet()) s.wires().remove(i);
        for (int i : new TreeSet<>(selNotes).descendingSet()) s.notes().remove(i);
        selParts.clear();
        selWires.clear();
        selNotes.clear();
        win.commit();
        selectionChanged();
    }

    void rotateSelection() { transformSelection(p -> p.rotate(p.rotation().next())); }

    void mirrorSelection() { transformSelection(p -> p.mirror(!p.mirrored())); }

    /** Rotates or mirrors each selected part about its own centre, keeping it on the grid. */
    private void transformSelection(java.util.function.Consumer<Part> f) {
        List<Part> sel = selectedParts();
        if (sel.isEmpty()) return;
        for (Part p : sel) {
            Geometry.Box before = Geometry.bounds(p, type(p));
            f.accept(p);
            Geometry.Box after = Geometry.bounds(p, type(p));
            int dx = (int) Math.round((before.x0() + before.x1() - after.x0() - after.x1()) / 2);
            int dy = (int) Math.round((before.y0() + before.y1() - after.y0() - after.y1()) / 2);
            p.moveTo(new Point(p.position().x() + dx, p.position().y() + dy));
        }
        win.commit();
        selectionChanged();
    }

    void selectAll() {
        Schematic s = sheet();
        if (s == null) return;
        for (Part p : s.parts()) selParts.add(p.id());
        for (int i = 0; i < s.wires().size(); i++) selWires.add(i);
        for (int i = 0; i < s.notes().size(); i++) selNotes.add(i);
        selectionChanged();
    }

    /** Serializes the selection as a one-sheet project (the clipboard format). */
    String copySelection() {
        Schematic s = sheet();
        if (s == null || !hasSelection()) return null;
        Project clip = new Project("clipboard");
        Schematic c = clip.addCircuit(new Schematic("clip"));
        for (Part p : selectedParts()) c.add(p.copy(p.id()));
        for (int i : selWires) c.wires().add(s.wires().get(i));
        for (int i : selNotes) c.notes().add(s.notes().get(i));
        return ProjectIO.toJson(clip);
    }

    /** Pastes clipboard JSON, offset so repeated pastes do not stack. Returns false if it is not a selection. */
    boolean paste(String json) {
        Schematic s = sheet();
        if (s == null || json == null) return false;
        Schematic clip;
        try {
            Project p = ProjectIO.fromJson(json);
            clip = p.circuits().values().iterator().next();
        } catch (RuntimeException e) {
            return false;
        }
        pasteCount = json.equals(lastPaste) ? pasteCount + 1 : 1;
        lastPaste = json;
        int d = 2 * pasteCount;
        selParts.clear();
        selWires.clear();
        selNotes.clear();
        for (Part p : clip.parts()) {
            Part q = p.copy(s.newId(Palette.Item.prefixFor(p.type())));
            q.moveTo(new Point(p.position().x() + d, p.position().y() + d));
            s.add(q);
            selParts.add(q.id());
        }
        for (Wire w : clip.wires()) {
            selWires.add(s.wires().size());
            s.wires().add(new Wire(new Point(w.a().x() + d, w.a().y() + d), new Point(w.b().x() + d, w.b().y() + d)));
        }
        for (Schematic.Note n : clip.notes()) {
            selNotes.add(s.notes().size());
            s.notes().add(new Schematic.Note(new Point(n.at().x() + d, n.at().y() + d), n.text()));
        }
        win.commit();
        selectionChanged();
        return true;
    }

    void paste() { win.paste(); }

    void duplicate() {
        String json = copySelection();
        if (json != null) paste(json);
    }

    /** Points to watch for the current selection: wire ends and part pins, with labels. */
    List<Recorder.Watch> selectionWatches() {
        List<Recorder.Watch> out = new ArrayList<>();
        Schematic s = sheet();
        if (s == null) return out;
        Set<Point> seen = new HashSet<>();
        for (int i : selWires) {
            Point a = s.wires().get(i).a();
            if (seen.add(a)) out.add(new Recorder.Watch(null, tab.path(), a));
        }
        for (Part p : selectedParts()) {
            PartType t = type(p);
            if (t == null) continue;
            String name = PartLibrary.LABEL.value(p).isEmpty() ? p.id() : PartLibrary.LABEL.value(p);
            List<PartType.Pin> pins = t.pins(p);
            for (PartType.Pin pin : pins) {
                Point at = p.pinPosition(pin.offset());
                if (seen.add(at)) out.add(new Recorder.Watch(pins.size() == 1 ? name : name + "." + pin.name(), tab.path(), at));
            }
        }
        return out;
    }

    /** Draws the whole sheet at 1:1 for image export. */
    javafx.scene.image.WritableImage snapshotSheet(double pixelsPerUnit) {
        Schematic s = sheet();
        Geometry.Box b = s == null ? null : Geometry.contentBounds(s, this::type);
        if (b == null) b = new Geometry.Box(0, 0, 20, 10);
        b = b.grow(2);
        double sc = Math.min(pixelsPerUnit, 8000 / Math.max(b.width(), b.height()));
        Canvas off = new Canvas(Math.ceil(b.width() * sc), Math.ceil(b.height() * sc));
        paint(off.getGraphicsContext2D(), off.getWidth(), off.getHeight(), sc, -b.x0() * sc, -b.y0() * sc, false);
        return off.snapshot(null, null);
    }
}
