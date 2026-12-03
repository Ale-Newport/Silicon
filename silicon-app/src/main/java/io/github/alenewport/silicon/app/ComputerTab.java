package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.dev.Keyboard;
import io.github.alenewport.silicon.dev.Mouse;
import java.util.HashSet;
import java.util.Set;
import javafx.animation.AnimationTimer;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Separator;
import javafx.scene.control.Slider;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;

/**
 * The Computer tab: SiliconOS running on the reference RISC-V computer. Shows the framebuffer and a
 * serial terminal, forwards keyboard and mouse input to the guest, and offers time travel while
 * paused. All machine work happens in {@link ComputerEngine}; this class only draws its frames.
 */
final class ComputerTab {
    final Tab tab = new Tab("Computer");
    private final MainWindow win;
    private final ComputerEngine engine = new ComputerEngine();
    private final Screen screen = new Screen();
    private final TextArea terminal = new TextArea();
    private final ToggleButton runButton = new ToggleButton("Run");
    private final Slider speed = new Slider(3, 7.3, Math.log10(ComputerEngine.REAL_TIME_SPEED));
    private final Label speedLabel = new Label(), state = new Label(), counters = new Label(), message = new Label();
    private final Button step = new Button("Step"), reverseStep = new Button("Reverse Step"), reverseContinue = new Button("Reverse Continue");
    private final TextField breakpoints = new TextField();
    private final Label breakpointError = new Label(), position = new Label(), instruction = new Label(), memory = new Label();
    private final Slider timeline = new Slider(0, 1, 0);
    private final ListView<String> recent = new ListView<>();
    private final AnimationTimer timer;
    private ComputerEngine.Frame last;
    private boolean updatingTimeline;

    ComputerTab(MainWindow win) {
        this.win = win;
        tab.setTooltip(new Tooltip("SiliconOS on the simulated RISC-V computer"));

        terminal.setEditable(false);
        terminal.setWrapText(true);
        terminal.getStyleClass().add("terminal");
        terminal.setAccessibleText("Serial terminal");
        terminal.setAccessibleHelp("Output of the guest's serial port. Type here to send text to it.");
        terminal.setPromptText("Serial output appears here. Click here and type to send text to the guest.");
        terminal.addEventFilter(KeyEvent.KEY_TYPED, this::terminalTyped);
        terminal.addEventFilter(KeyEvent.KEY_PRESSED, this::terminalPressed);

        VBox.setVgrow(terminal, Priority.ALWAYS);
        SplitPane center = new SplitPane(screen, new VBox(terminal, buildTimeTravel()));
        center.setDividerPositions(0.52);
        message.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(message, Priority.ALWAYS);
        HBox status = new HBox(16, state, counters, message);
        status.getStyleClass().add("status-bar");
        BorderPane content = new BorderPane(center, buildToolBar(), null, status, null);
        tab.setContent(content);

        timer = new AnimationTimer() {
            @Override
            public void handle(long now) { pulse(); }
        };
        timer.start();
        updateSpeed();
        pulse();
    }

    ComputerEngine engine() { return engine; }
    ToggleButton runButton() { return runButton; }
    Button reverseStepButton() { return reverseStep; }
    TextArea terminal() { return terminal; }
    Region screen() { return screen; }

    /** Sets the speed slider to {@code cycles} per frame. */
    void setSpeed(long cycles) { speed.setValue(Math.log10(cycles)); }

    void powerOn() {
        engine.powerOn();
        screen.requestFocus();
    }

    void dispose() {
        timer.stop();
        engine.close();
    }

    // ---- layout ------------------------------------------------------------------------------

    private static Button button(String text, String help, Runnable action) {
        Button b = new Button(text);
        b.setTooltip(new Tooltip(help));
        b.setAccessibleHelp(help);
        b.setOnAction(e -> action.run());
        return b;
    }

    private ToolBar buildToolBar() {
        runButton.setTooltip(new Tooltip("Run or pause the computer"));
        runButton.setAccessibleText("Run or pause the computer");
        runButton.getStyleClass().add("run-button");
        runButton.setOnAction(e -> {
            boolean on = !last.running();
            runButton.setSelected(last.running());
            engine.setRunning(on);
        });
        speed.setPrefWidth(120);
        speed.setAccessibleText("Computer speed");
        speed.setTooltip(new Tooltip("Guest cycles simulated per screen frame (logarithmic)"));
        speed.valueProperty().addListener((o, a, b) -> updateSpeed());
        speedLabel.setMinWidth(190);
        return new ToolBar(
                button("Power On", "Boot the bundled SiliconOS disk from scratch", this::powerOn),
                button("Reset", "Reboot, keeping what the guest wrote to its disk", () -> {
                    engine.reset();
                    screen.requestFocus();
                }),
                runButton,
                new Label("Speed"), speed, speedLabel,
                new Separator(),
                button("Boot Disk Image...", "Boot SiliconOS from a disk image file", this::bootFile),
                button("Save Disk Image...", "Save the disk as it is at the current point to a file", this::saveDisk));
    }

    private VBox buildTimeTravel() {
        String help = " (only while paused)";
        step.setTooltip(new Tooltip("Run one instruction" + help));
        reverseStep.setTooltip(new Tooltip("Go back one instruction" + help));
        reverseContinue.setTooltip(new Tooltip("Go back to the previous breakpoint hit, or to the start of the history" + help));
        step.setOnAction(e -> engine.step());
        reverseStep.setOnAction(e -> engine.reverseStep());
        reverseContinue.setOnAction(e -> engine.reverseContinue());
        breakpoints.setPromptText("hex pcs, e.g. 10074, 80101a2c");
        breakpoints.setPrefColumnCount(22);
        breakpoints.setAccessibleText("Breakpoints");
        breakpoints.setAccessibleHelp("Program counter values in hexadecimal, separated by commas or spaces. Press Enter to apply.");
        breakpoints.setOnAction(e -> applyBreakpoints());
        breakpoints.focusedProperty().addListener((o, a, b) -> { if (!b) applyBreakpoints(); });
        breakpointError.getStyleClass().add("validation-error");
        breakpointError.managedProperty().bind(breakpointError.textProperty().isNotEmpty());
        Label bpLabel = new Label("Breakpoints");
        bpLabel.setLabelFor(breakpoints);
        HBox.setHgrow(breakpoints, Priority.ALWAYS);
        HBox buttons = new HBox(8, step, reverseStep, reverseContinue);
        HBox bpRow = new HBox(8, bpLabel, breakpoints);
        bpRow.setAlignment(Pos.CENTER_LEFT);

        timeline.setAccessibleText("Timeline of recorded history");
        timeline.setAccessibleHelp("Move to jump to any recorded instruction (only while paused)");
        timeline.setTooltip(new Tooltip("Recorded history: drag to jump to any instruction (only while paused)"));
        timeline.valueChangingProperty().addListener((o, a, b) -> { if (!b) jump(); });
        timeline.valueProperty().addListener((o, a, b) -> { if (!timeline.isValueChanging()) jump(); });
        HBox.setHgrow(timeline, Priority.ALWAYS);
        Label tlLabel = new Label("Timeline");
        tlLabel.setLabelFor(timeline);
        HBox line = new HBox(8, tlLabel, timeline);
        line.setAlignment(Pos.CENTER_LEFT);

        instruction.getStyleClass().add("mono");
        memory.getStyleClass().add("hint");
        position.getStyleClass().add("hint");
        recent.setPrefHeight(150);
        recent.setAccessibleText("Recently executed instructions");
        recent.getStyleClass().add("mono");
        Label recentTitle = new Label("Recent instructions (instruction number, pc, instruction)");
        recentTitle.setLabelFor(recent);
        Label title = new Label("Time travel");
        title.getStyleClass().add("panel-title");
        VBox box = new VBox(6, title, buttons, bpRow, breakpointError, line, position, instruction, memory, recentTitle, recent);
        box.setPadding(new Insets(0, 10, 8, 10));
        return box;
    }

    // ---- actions -----------------------------------------------------------------------------

    private void updateSpeed() {
        long cycles = Math.round(Math.pow(10, speed.getValue()));
        engine.setSpeed(cycles);
        speedLabel.setText(String.format("%,d cycles/frame (%.2gx real time)", cycles, (double) cycles / ComputerEngine.REAL_TIME_SPEED));
    }

    private void applyBreakpoints() {
        Set<Long> pcs = new HashSet<>();
        for (String s : breakpoints.getText().split("[,\\s]+")) {
            if (s.isEmpty()) continue;
            try {
                long pc = Long.parseUnsignedLong(s.replaceFirst("^0[xX]", "").replace("_", ""), 16);
                if (pc > 0xFFFF_FFFFL) throw new NumberFormatException();
                pcs.add(pc);
            } catch (NumberFormatException e) {
                breakpointError.setText("\"" + s + "\" is not a 32-bit hex address");
                return;
            }
        }
        breakpointError.setText("");
        engine.setBreakpoints(pcs);
    }

    private void jump() {
        if (!updatingTimeline && last != null && last.powered() && !last.running()) engine.goTo(Math.round(timeline.getValue()));
    }

    private void bootFile() {
        FileChooser fc = diskChooser("Boot Disk Image");
        java.io.File f = fc.showOpenDialog(win.stage());
        if (f != null) {
            engine.bootFile(f.toPath());
            screen.requestFocus();
        }
    }

    private void saveDisk() {
        FileChooser fc = diskChooser("Save Disk Image");
        fc.setInitialFileName("siliconos.img");
        java.io.File f = fc.showSaveDialog(win.stage());
        if (f != null) engine.saveDisk(f.toPath());
    }

    private static FileChooser diskChooser(String title) {
        FileChooser fc = new FileChooser();
        fc.setTitle(title);
        fc.getExtensionFilters().addAll(new FileChooser.ExtensionFilter("Disk images", "*.img", "*.sfs"),
                new FileChooser.ExtensionFilter("All files", "*.*"));
        return fc;
    }

    /** Typing in the terminal sends bytes to the guest's serial port. */
    private void terminalTyped(KeyEvent e) {
        if (e.isShortcutDown()) return;
        String ch = e.getCharacter();
        if (ch.length() == 1 && ch.charAt(0) >= 0x20 && ch.charAt(0) < 0x7F) engine.serial(ch);
        e.consume();
    }

    private void terminalPressed(KeyEvent e) {
        if (e.isShortcutDown() || e.getCode() == KeyCode.TAB) return;
        switch (e.getCode()) {
            case ENTER -> engine.serial("\n");
            case BACK_SPACE -> engine.serial("\b");
            case ESCAPE -> engine.serial("\u001b");
            default -> { return; }
        }
        e.consume();
    }

    // ---- frames ------------------------------------------------------------------------------

    private void pulse() {
        ComputerEngine.Frame f = engine.frame();
        if (f == last) return;
        ComputerEngine.Frame prev = last;
        last = f;
        screen.show(f);
        if (prev == null || !f.terminal().equals(prev.terminal())) {
            terminal.setText(f.terminal());
            terminal.positionCaret(f.terminal().length());
            terminal.setScrollTop(Double.MAX_VALUE);
        }
        runButton.setSelected(f.running());
        runButton.setText(f.running() ? "Pause" : "Run");
        runButton.setDisable(!f.powered() || f.halted() && !f.running());
        String st = !f.powered() ? "Off" : f.halted() ? "Powered off (exit code " + f.exitCode() + ")" : f.running() ? "Running" : "Paused";
        state.setText(st);
        state.getStyleClass().setAll("label", f.error() != null ? "state-error" : f.running() ? "state-running" : "state-paused");
        counters.setText(String.format("%,d cycles   %,d instructions   guest time %.3f s", f.cycles(), f.instret(), f.guestSeconds()));
        message.setText(f.error() != null ? f.error() : f.message());
        message.getStyleClass().setAll("label", f.error() != null ? "validation-error" : "hint");

        boolean travel = f.powered() && !f.running();
        for (javafx.scene.Node n : new javafx.scene.Node[]{step, reverseStep, reverseContinue, timeline}) n.setDisable(!travel);
        updatingTimeline = true;
        timeline.setMin(f.historyStart());
        timeline.setMax(Math.max(f.historyStart() + 1, f.historyEnd()));
        timeline.setBlockIncrement(Math.max(1, (f.historyEnd() - f.historyStart()) / 100.0));
        timeline.setValue(f.instret());
        updatingTimeline = false;
        position.setText(String.format("instruction %,d of %,d to %,d", f.instret(), f.historyStart(), f.historyEnd()));
        instruction.setText(!f.powered() ? "" : f.running() ? String.format("pc %08x   (pause to see the instruction)", f.pc())
                : String.format("pc %08x   next: %s", f.pc(), f.instruction()));
        memory.setText(String.format("History memory: %.1f MiB of %d MiB", f.memoryUsed() / 1048576.0, ComputerEngine.MEMORY_BUDGET >> 20));
        if (prev == null || !f.recent().equals(prev.recent())) {
            recent.getItems().setAll(f.recent());
            if (!f.recent().isEmpty()) recent.scrollTo(f.recent().size() - 1);
        }
    }

    /**
     * The framebuffer, scaled by a whole factor when it fits (crisp pixels). When focused it sends
     * keys to the guest keyboard; mouse moves and clicks go to the guest mouse. F6 moves the focus to
     * the terminal; keys with the platform shortcut modifier stay with the application.
     */
    private final class Screen extends Region {
        private final Canvas canvas = new Canvas();
        private WritableImage image = new WritableImage(320, 240);
        private int[] shown;
        private double scale = 1, ox, oy;

        Screen() {
            getStyleClass().add("screen");
            getChildren().add(canvas);
            setFocusTraversable(true);
            setMinSize(160, 120);
            setCursor(Cursor.CROSSHAIR);
            setAccessibleRole(AccessibleRole.IMAGE_VIEW);
            setAccessibleText("SiliconOS screen");
            setAccessibleHelp("When focused, keys go to the guest keyboard and the mouse to the guest mouse. Press F6 to move to the terminal.");
            focusedProperty().addListener((o, a, b) -> draw());
            addEventHandler(KeyEvent.KEY_PRESSED, e -> key(e, true));
            addEventHandler(KeyEvent.KEY_RELEASED, e -> key(e, false));
            addEventHandler(KeyEvent.KEY_TYPED, e -> {
                String ch = e.getCharacter();
                if (e.isShortcutDown()) return;
                if (ch.length() == 1 && ch.charAt(0) >= 0x20 && ch.charAt(0) < 0x7F) {
                    engine.key(true, ch.charAt(0));
                    engine.key(false, ch.charAt(0));
                }
                e.consume();
            });
            addEventHandler(MouseEvent.MOUSE_MOVED, this::move);
            addEventHandler(MouseEvent.MOUSE_DRAGGED, this::move);
            addEventHandler(MouseEvent.MOUSE_PRESSED, e -> {
                requestFocus();
                move(e);
                int b = button(e.getButton());
                if (b >= 0) engine.mouseButton(true, b);
            });
            addEventHandler(MouseEvent.MOUSE_RELEASED, e -> {
                int b = button(e.getButton());
                if (b >= 0) engine.mouseButton(false, b);
            });
        }

        private void key(KeyEvent e, boolean press) {
            if (e.getCode() == KeyCode.F6) {
                if (press) terminal.requestFocus();
                e.consume();
                return;
            }
            int code = keyCode(e.getCode());
            if (code == 0 && e.isShortcutDown()) return; // menu accelerators
            if (code != 0) engine.key(press, code);
            e.consume();
        }

        private void move(MouseEvent e) {
            int w = last == null ? 320 : last.width(), h = last == null ? 240 : last.height();
            int x = (int) Math.floor((e.getX() - ox) / scale), y = (int) Math.floor((e.getY() - oy) / scale);
            engine.mouseMove(Math.clamp(x, 0, w - 1), Math.clamp(y, 0, h - 1));
        }

        void show(ComputerEngine.Frame f) {
            if (f.pixels() == shown) return;
            shown = f.pixels();
            if (image.getWidth() != f.width() || image.getHeight() != f.height()) image = new WritableImage(f.width(), f.height());
            image.getPixelWriter().setPixels(0, 0, f.width(), f.height(), PixelFormat.getIntArgbInstance(), f.pixels(), 0, f.width());
            draw();
        }

        @Override
        protected void layoutChildren() {
            canvas.setWidth(getWidth());
            canvas.setHeight(getHeight());
            draw();
        }

        private void draw() {
            double w = canvas.getWidth(), h = canvas.getHeight(), iw = image.getWidth(), ih = image.getHeight();
            GraphicsContext g = canvas.getGraphicsContext2D();
            g.setFill(Color.web("#111316"));
            g.fillRect(0, 0, w, h);
            double fit = Math.min((w - 8) / iw, (h - 8) / ih);
            scale = fit >= 1 ? Math.floor(fit) : Math.max(0.1, fit);
            ox = Math.floor((w - iw * scale) / 2);
            oy = Math.floor((h - ih * scale) / 2);
            g.setImageSmoothing(false);
            g.drawImage(image, ox, oy, iw * scale, ih * scale);
            if (isFocused()) {
                g.setStroke(Color.web(win.isDark() ? "#4aa3ff" : "#1f6fd6"));
                g.setLineWidth(3);
                g.strokeRect(1.5, 1.5, w - 3, h - 3);
            }
        }
    }

    private static int button(MouseButton b) {
        return switch (b) {
            case PRIMARY -> Mouse.LEFT;
            case SECONDARY -> Mouse.RIGHT;
            case MIDDLE -> Mouse.MIDDLE;
            default -> -1;
        };
    }

    /** The guest keyboard code of a non-printing key, or 0 (printable keys arrive as typed characters). */
    static int keyCode(KeyCode k) {
        return switch (k) {
            case ENTER -> Keyboard.ENTER;
            case BACK_SPACE -> Keyboard.BACKSPACE;
            case TAB -> Keyboard.TAB;
            case ESCAPE -> Keyboard.ESCAPE;
            case DELETE -> Keyboard.DELETE;
            case UP -> Keyboard.UP;
            case DOWN -> Keyboard.DOWN;
            case LEFT -> Keyboard.LEFT;
            case RIGHT -> Keyboard.RIGHT;
            case HOME -> Keyboard.HOME;
            case END -> Keyboard.END;
            case PAGE_UP -> Keyboard.PAGE_UP;
            case PAGE_DOWN -> Keyboard.PAGE_DOWN;
            case INSERT -> Keyboard.INSERT;
            case SHIFT -> Keyboard.SHIFT;
            case CONTROL -> Keyboard.CTRL_KEY;
            case ALT -> Keyboard.ALT;
            case META, COMMAND, WINDOWS -> Keyboard.META;
            case F1, F2, F3, F4, F5, F7, F8, F9, F10, F11, F12 -> Keyboard.F1 + k.ordinal() - KeyCode.F1.ordinal();
            default -> 0;
        };
    }
}
