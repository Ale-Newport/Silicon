package io.github.alenewport.silicon.app;

import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.geometry.Bounds;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.control.TreeCell;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javax.imageio.ImageIO;

/**
 * Scripted demos for README recordings: real UI actions (palette clicks, mouse events on the canvas,
 * toolbar buttons) on the real window, saved as numbered PNG frames of the scene at 1280x800. Frames
 * come from {@code Scene.snapshot}, so nothing outside the window can appear. A drawn arrow shows
 * where the scripted pointer is.
 */
final class Demo {
    static final List<String> SCRIPTS = List.of("gates", "full-adder", "counter", "computer", "perf-lab", "code", "learn");
    static final int WIDTH = 1280, HEIGHT = 800, FPS = 15;

    private final MainWindow win;
    private final String script;
    private final Path out;
    private final Runnable cleanup;
    private int frameNo;
    private Point2D pointer = new Point2D(WIDTH / 2.0, HEIGHT / 2.0);
    private boolean buttonDown;

    Demo(MainWindow win, String script, Path out, Runnable cleanup) {
        this.win = win;
        this.script = script;
        this.out = out;
        this.cleanup = cleanup;
    }

    void start() {
        Thread t = new Thread(this::run, "silicon-demo");
        t.setDaemon(true);
        t.start();
    }

    private void run() {
        int status = 0;
        try {
            Files.createDirectories(out);
            try (var old = Files.newDirectoryStream(out, "frame-*.png")) {
                for (Path p : old) Files.delete(p);
            }
            fx(() -> {
                win.stage().setWidth(WIDTH + 1);
                win.stage().setWidth(WIDTH);
                win.stage().getScene().getWindow().sizeToScene();
                return null;
            });
            Thread.sleep(500);
            switch (script) {
                case "gates" -> gates();
                case "full-adder" -> fullAdder();
                case "counter" -> counter();
                case "computer" -> computer();
                case "perf-lab" -> perfLab();
                case "code" -> code();
                case "learn" -> learn();
                default -> throw new IllegalArgumentException(script);
            }
            System.out.println("Wrote " + frameNo + " frames to " + out.toAbsolutePath());
        } catch (Exception e) {
            e.printStackTrace();
            status = 1;
        }
        int exit = status;
        try {
            fx(() -> {
                win.doc().markSaved(null);
                win.dispose();
                cleanup.run();
                return null;
            });
        } catch (Exception e) {
            e.printStackTrace();
        }
        Platform.exit();
        if (exit != 0) System.exit(exit);
    }

    // ---- scripts -------------------------------------------------------------------------------

    /** Builds a half adder from scratch: place parts, wire them, run, toggle inputs. */
    private void gates() throws Exception {
        hold(1.2);
        fx(() -> {
            win.newProject();
            return null;
        });
        hold(0.6);
        fx(() -> {
            win.activeTab().canvas.setView(26, 11, 4);
            return null;
        });
        hold(0.3);
        place("switch", "Switch", 0, -1);
        place("switch", "Switch", 0, 3);
        place("xor", "XOR gate", 12, 0);
        place("and", "AND gate", 12, 8);
        place("led", "LED", 22, 0);
        place("led", "LED", 22, 8);
        fx(() -> {
            win.activeTab().canvas.clearSelection();
            return null;
        });
        wire(3, 0, 12, 0);
        wire(6, 0, 6, 4, 12, 8);
        wire(3, 4, 9, 4, 12, 2);
        wire(9, 4, 9, 7, 12, 10);
        wire(16, 1, 22, 1);
        wire(16, 9, 22, 9);
        fx(() -> {
            win.activeTab().canvas.clearSelection();
            return null;
        });
        hold(0.5);
        clickNode(win.runButton());
        hold(1);
        toggleAt(1, 0);
        hold(1.2);
        toggleAt(1, 4);
        hold(1.2);
        toggleAt(1, 0);
        hold(1.2);
        toggleAt(1, 4);
        hold(1);
    }

    private void fullAdder() throws Exception {
        openExample("full-adder.silicon");
        hold(1);
        clickNode(win.runButton());
        hold(0.5);
        fx(() -> {
            CircuitCanvas c = win.activeTab().canvas;
            c.selParts.addAll(List.of("A", "B", "CI", "S", "CO"));
            c.markDirty();
            win.selectionChanged(win.activeTab());
            return null;
        });
        hold(0.4);
        fx(() -> {
            win.watchSelection();
            win.activeTab().canvas.clearSelection();
            return null;
        });
        for (String[] step : new String[][]{{"1", "1"}, {"1", "5"}, {"1", "13"}, {"1", "1"}, {"1", "5"}}) {
            toggleAt(Integer.parseInt(step[0]), Integer.parseInt(step[1]));
            hold(1.0);
        }
        Point2D h1 = scene(13, 2);
        movePointer(h1, 10);
        canvasEvent(MouseEvent.MOUSE_PRESSED, 13, 2, 1);
        canvasEvent(MouseEvent.MOUSE_RELEASED, 13, 2, 1);
        canvasEvent(MouseEvent.MOUSE_CLICKED, 13, 2, 2);
        hold(2.5);
        fx(() -> {
            win.activeTab().up(0);
            return null;
        });
        hold(1);
    }

    private void counter() throws Exception {
        openExample("counter.silicon");
        hold(0.8);
        fx(() -> {
            CircuitCanvas c = win.activeTab().canvas;
            c.selParts.addAll(List.of("clk", "q0", "q1", "q2", "q3"));
            win.watchSelection();
            c.clearSelection();
            win.setSpeedExponent(0.3);
            return null;
        });
        clickNode(win.runButton());
        hold(8);
    }

    private static final String FIB = """
            // Prints Fibonacci numbers below 1000.
            extern int putchar(int c);

            void print_int(int n) {
                if (n >= 10) print_int(n / 10);
                putchar('0' + n % 10);
            }

            int main() {
                int a = 0, b = 1;
                while (a < 1000) {
                    print_int(a);
                    putchar(' ');
                    int t = a + b;
                    a = b;
                    b = t;
                }
                putchar('\\n');
                return a;
            }
            """;

    /** The code workspace: a build error and the jump to it, the fix, a run with console output, then stepping in the CPU view. */
    private void code() throws Exception {
        fx(() -> {
            win.newProject();
            win.openUntitledCode("fib.sc", FIB.replace("int t = a + b;", "int t = a + c;"));
            return null;
        });
        hold(1.2);
        clickNode(toolButton("Build"));
        hold(1.5);
        fx(() -> {
            win.buildView().getSelectionModel().select(0);
            win.showDiag(win.buildView().getItems().getFirst());
            return null;
        });
        hold(1.2);
        fx(() -> {
            CodeTab c = win.activeCode();
            int at = c.text().indexOf("a + c");
            c.area.replaceText(at, at + 5, "a + b");
            return null;
        });
        hold(0.8);
        clickNode(toolButton("Run"));
        hold(2);
        clickNode(toolButton("Debug"));
        hold(1.2);
        for (int i = 0; i < 8; i++) {
            fx(() -> {
                win.programs().step();
                return null;
            });
            hold(0.35);
        }
        hold(1.5);
    }

    /** The learning path: open it from the welcome page, start a challenge, check it, open the solution and pass. */
    private void learn() throws Exception {
        fx(() -> {
            win.showWelcome(true);
            return null;
        });
        hold(1.5);
        clickNode(fx(() -> button(win.welcome(), "Start Learning")));
        hold(0.6);
        fx(() -> {
            win.learn().select(Challenges.byId("half-adder"));
            return null;
        });
        hold(1);
        clickNode(fx(() -> button(win.learn(), "Start")));
        hold(1);
        clickNode(fx(() -> button(win.learn(), "Check")));
        hold(1.5);
        clickNode(fx(() -> button(win.learn(), "Show Solution")));
        hold(1);
        clickNode(fx(() -> button(win.learn(), "Check")));
        hold(2);
    }

    private static javafx.scene.control.Button button(Node parent, String text) {
        return parent.lookupAll(".button").stream().map(n -> (javafx.scene.control.Button) n)
                .filter(b -> text.equals(b.getText())).findFirst().orElseThrow();
    }

    private javafx.scene.control.Button toolButton(String text) throws Exception {
        return fx(() -> win.activeCode().tab.getContent().lookupAll(".button").stream()
                .map(n -> (javafx.scene.control.Button) n).filter(b -> text.equals(b.getText())).findFirst().orElseThrow());
    }

    /** Boots SiliconOS in the Computer tab, runs hello and the GUI, then steps back in time. */
    private void computer() throws Exception {
        ComputerTab c = fx(() -> win.pages().openComputer());
        fx(() -> {
            c.setSpeed(3_000_000);
            return null;
        });
        for (int i = 0; i < 20 * FPS && !fx(() -> c.engine().frame().terminal().endsWith("$ ")); i++) hold(0.1);
        hold(0.5);
        movePointer(fx(() -> center(c.terminal())), 10);
        for (String line : List.of("hello time travel\n", "gui\n")) {
            for (char ch : line.toCharArray()) {
                c.engine().serial(String.valueOf(ch));
                hold(0.08);
            }
            hold(1.2);
        }
        Bounds b = fx(() -> c.screen().localToScene(c.screen().getBoundsInLocal()));
        for (double[] p : new double[][]{{0.3, 0.3}, {0.6, 0.45}, {0.45, 0.7}}) {
            Point2D to = new Point2D(b.getMinX() + p[0] * b.getWidth(), b.getMinY() + p[1] * b.getHeight());
            Point2D from = pointer;
            for (int i = 1; i <= 10; i++) {
                pointer = from.add(to.subtract(from).multiply(i / 10.0));
                Point2D at = pointer;
                fx(() -> {
                    Event.fireEvent(c.screen(), mouse(MouseEvent.MOUSE_MOVED, at, 0, false));
                    return null;
                });
                frame();
            }
        }
        for (char ch : "Hi!".toCharArray()) {
            c.engine().key(true, ch);
            c.engine().key(false, ch);
            hold(0.2);
        }
        hold(1);
        clickNode(c.runButton());
        hold(0.6);
        for (int i = 0; i < 3; i++) {
            clickNode(c.reverseStepButton());
            hold(0.4);
        }
        hold(1.5);
    }

    /** Runs a workload in the Performance Lab, shows its pipeline diagram and caches, then sweeps the L1D size. */
    private void perfLab() throws Exception {
        PerfLabTab lab = fx(() -> win.pages().openLab());
        hold(0.8);
        clickNode(lab.runButton());
        for (int i = 0; i < 30 * FPS && fx(() -> lab.lab().state().busy()); i++) hold(0.1);
        hold(1);
        for (String page : List.of("Pipeline Diagram", "Cache State", "Results")) {
            fx(() -> {
                lab.showPage(page);
                return null;
            });
            hold(1.2);
        }
        fx(() -> {
            lab.selectSweep("L1D size");
            return null;
        });
        clickNode(lab.sweepButton());
        for (int i = 0; i < 60 * FPS && fx(() -> lab.lab().state().busy()); i++) hold(0.1);
        hold(2);
    }

    // ---- actions -------------------------------------------------------------------------------

    private void openExample(String file) throws Exception {
        Examples.Example ex = Examples.all().stream().filter(e -> e.file().equals(file)).findFirst().orElseThrow();
        fx(() -> {
            win.openExample(ex);
            return null;
        });
        Thread.sleep(300);
    }

    /** Types a search, clicks the palette entry, then clicks the sheet so the part lands at (gx, gy). */
    private void place(String search, String name, int gx, int gy) throws Exception {
        for (int i = 1; i <= search.length(); i++) {
            String s = search.substring(0, i);
            fx(() -> {
                win.palette().searchField().setText(s);
                return null;
            });
            frame();
        }
        Node cell = fx(() -> win.palette().lookupAll(".tree-cell").stream()
                .filter(n -> n instanceof TreeCell<?> c && name.equals(c.getText())).findFirst().orElseThrow());
        Point2D at = fx(() -> center(cell));
        movePointer(at, 8);
        fx(() -> {
            Event.fireEvent(cell, mouse(MouseEvent.MOUSE_CLICKED, at, 1, false));
            return null;
        });
        frame();
        Palette.Item item = Palette.items(win.library(), win.doc().project(), null).values().stream().flatMap(List::stream)
                .filter(i -> i.name().equals(name)).findFirst().orElseThrow();
        io.github.alenewport.silicon.schematic.Point k = fx(() -> item.originFor(new io.github.alenewport.silicon.schematic.Point(0, 0), win));
        double cx = gx - k.x(), cy = gy - k.y();
        movePointer(scene(cx, cy), 10);
        canvasEvent(MouseEvent.MOUSE_PRESSED, cx, cy, 1);
        canvasEvent(MouseEvent.MOUSE_RELEASED, cx, cy, 1);
        fx(() -> {
            win.palette().searchField().setText("");
            return null;
        });
        hold(0.2);
    }

    /** Drags a wire through grid way points (the first move decides which leg comes first). */
    private void wire(int... pts) throws Exception {
        movePointer(scene(pts[0], pts[1]), 8);
        canvasEvent(MouseEvent.MOUSE_PRESSED, pts[0], pts[1], 1);
        buttonDown = true;
        for (int i = 2; i < pts.length; i += 2) movePointer(scene(pts[i], pts[i + 1]), 8);
        buttonDown = false;
        canvasEvent(MouseEvent.MOUSE_RELEASED, pts[pts.length - 2], pts[pts.length - 1], 1);
        frame();
    }

    private void toggleAt(double gx, double gy) throws Exception {
        movePointer(scene(gx, gy), 8);
        canvasEvent(MouseEvent.MOUSE_PRESSED, gx, gy, 1);
        canvasEvent(MouseEvent.MOUSE_RELEASED, gx, gy, 1);
        frame();
    }

    private void clickNode(javafx.scene.control.ButtonBase b) throws Exception {
        movePointer(fx(() -> center(b)), 10);
        fx(() -> {
            b.fire();
            return null;
        });
        frame();
    }

    private Point2D center(Node n) {
        Bounds b = n.localToScene(n.getBoundsInLocal());
        return new Point2D(b.getCenterX(), b.getCenterY());
    }

    private Point2D scene(double gx, double gy) throws Exception {
        return fx(() -> {
            CircuitCanvas c = win.activeTab().canvas;
            Point2D local = c.toScreen(gx, gy);
            return c.localToScene(local);
        });
    }

    /** Animates the pointer; while the button is held it also drags on the canvas. */
    private void movePointer(Point2D to, int steps) throws Exception {
        Point2D from = pointer;
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps, e = t * t * (3 - 2 * t);
            pointer = from.add(to.subtract(from).multiply(e));
            if (buttonDown) {
                Point2D p = pointer;
                fx(() -> {
                    Event.fireEvent(win.activeTab().canvas, mouse(MouseEvent.MOUSE_DRAGGED, p, 0, true));
                    return null;
                });
            }
            frame();
        }
    }

    private void canvasEvent(EventType<MouseEvent> type, double gx, double gy, int clicks) throws Exception {
        fx(() -> {
            CircuitCanvas c = win.activeTab().canvas;
            Event.fireEvent(c, mouse(type, c.localToScene(c.toScreen(gx, gy)), clicks, type == MouseEvent.MOUSE_PRESSED));
            return null;
        });
    }

    /** A mouse event at a scene position (JavaFX converts it to the target's local coordinates). */
    private MouseEvent mouse(EventType<MouseEvent> type, Point2D scenePt, int clicks, boolean down) {
        Point2D screen = win.stage().getScene().getRoot().localToScreen(scenePt);
        double sx = screen == null ? scenePt.getX() : screen.getX(), sy = screen == null ? scenePt.getY() : screen.getY();
        return new MouseEvent(type, scenePt.getX(), scenePt.getY(), sx, sy, MouseButton.PRIMARY, clicks, false, false, false, false,
                down, false, false, false, false, type == MouseEvent.MOUSE_CLICKED, null);
    }

    // ---- frames --------------------------------------------------------------------------------

    private void hold(double seconds) throws Exception {
        int n = (int) Math.round(seconds * FPS);
        for (int i = 0; i < n; i++) {
            Thread.sleep(1000 / FPS);
            frame();
        }
    }

    private void frame() throws Exception {
        Thread.sleep(20);
        WritableImage img = fx(() -> win.stage().getScene().snapshot(new WritableImage(WIDTH, HEIGHT)));
        BufferedImage bi = SwingFXUtils.fromFXImage(img, null);
        drawPointer(bi, pointer);
        Path f = out.resolve(String.format("frame-%05d.png", ++frameNo));
        if (!ImageIO.write(bi, "png", f.toFile())) throw new IOException("no PNG writer");
    }

    private static void drawPointer(BufferedImage bi, Point2D p) {
        Graphics2D g = bi.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int x = (int) p.getX(), y = (int) p.getY();
        Polygon arrow = new Polygon(new int[]{x, x, x + 4, x + 7, x + 9, x + 6, x + 11}, new int[]{y, y + 16, y + 12, y + 18, y + 17, y + 11, y + 11}, 7);
        g.setColor(java.awt.Color.WHITE);
        g.fill(arrow);
        g.setColor(java.awt.Color.BLACK);
        g.setStroke(new BasicStroke(1.2f));
        g.draw(arrow);
        g.dispose();
    }

    /** Runs on the FX thread and waits for the result. */
    private static <T> T fx(Callable<T> c) throws Exception {
        CompletableFuture<T> f = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                f.complete(c.call());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        return f.get();
    }
}
