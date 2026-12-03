package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.machine.Cpu;
import javafx.beans.property.SimpleStringProperty;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * Debugger for programs started from the code workspace: registers, the disassembly around the
 * pc (click a line, or press Enter or Space, to toggle a breakpoint), a memory dump and the source
 * line the pc came from. It only renders {@link ProgramEngine.Snapshot}s and sends commands.
 */
final class CpuView extends BorderPane {
    private final MainWindow win;
    private final TableView<Cpu.Register> registers = new TableView<>();
    private final ListView<Target.Line> disassembly = new ListView<>();
    private final TextArea memory = new TextArea();
    private final TextField address = new TextField();
    private final Label state = new Label(), message = new Label();
    private final Button run, pause, step;
    private ProgramEngine.Snapshot shown = ProgramEngine.Snapshot.EMPTY;

    CpuView(MainWindow win) {
        this.win = win;
        run = button("Run", "Run or continue the program (F8)", () -> win.programs().resume());
        pause = button("Pause", "Pause the running program (F9)", () -> win.programs().pause());
        step = button("Step", "Execute one instruction (F10)", () -> win.programs().step());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        state.getStyleClass().add("cpu-state");
        message.getStyleClass().add("hint");
        ToolBar bar = new ToolBar(run, pause, step, state, spacer, message);
        bar.getStyleClass().add("tool-strip");
        setTop(bar);

        TableColumn<Cpu.Register, String> name = new TableColumn<>("Register");
        name.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().name()));
        name.setPrefWidth(70);
        TableColumn<Cpu.Register, String> hex = new TableColumn<>("Hex");
        hex.setCellValueFactory(c -> new SimpleStringProperty(hex(c.getValue().value(), c.getValue().width())));
        hex.setPrefWidth(130);
        TableColumn<Cpu.Register, String> dec = new TableColumn<>("Signed");
        dec.setCellValueFactory(c -> new SimpleStringProperty(signed(c.getValue())));
        dec.setPrefWidth(100);
        registers.getColumns().add(name);
        registers.getColumns().add(hex);
        registers.getColumns().add(dec);
        registers.setPlaceholder(new Label("No program"));
        registers.setAccessibleText("Registers");
        registers.getStyleClass().add("mono");

        disassembly.setAccessibleText("Disassembly around the program counter. Enter or Space toggles a breakpoint.");
        disassembly.setPlaceholder(new Label("Build and run (or Debug) a program from a code tab."));
        disassembly.getStyleClass().add("mono");
        disassembly.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(Target.Line l, boolean empty) {
                super.updateItem(l, empty);
                getStyleClass().removeAll("pc-line", "breakpoint-line");
                if (empty || l == null) {
                    setText(null);
                    setAccessibleText(null);
                    return;
                }
                boolean bp = shown.breakpoints().contains(l.address()), here = l.address() == shown.pc();
                String text = (bp ? "● " : "  ") + (here ? "▶ " : "  ") + String.format("%08x  ", l.address())
                        + (l.label() == null ? "" : l.label() + ": ") + l.text()
                        + (l.source() == null ? "" : "    ; " + l.source().file() + ":" + l.source().line());
                setText(text);
                setAccessibleText((here ? "Current instruction. " : "") + (bp ? "Breakpoint. " : "") + text.strip());
                if (here) getStyleClass().add("pc-line");
                if (bp) getStyleClass().add("breakpoint-line");
            }
        });
        disassembly.setOnMouseClicked(e -> toggleSelected());
        disassembly.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER || e.getCode() == KeyCode.SPACE) {
                toggleSelected();
                e.consume();
            }
        });

        address.setPromptText("Address (hex), empty follows sp");
        address.setAccessibleText("Memory address");
        address.setPrefColumnCount(14);
        address.setOnAction(e -> goToAddress());
        Button go = button("Go", "Show memory at this address", this::goToAddress);
        memory.setEditable(false);
        memory.getStyleClass().add("mono");
        memory.setAccessibleText("Memory dump");
        HBox memBar = new HBox(6, new Label("Memory"), address, go);
        memBar.getStyleClass().add("console-bar");
        VBox mem = new VBox(memBar, memory);
        VBox.setVgrow(memory, Priority.ALWAYS);

        SplitPane split = new SplitPane(registers, disassembly, mem);
        split.setDividerPositions(0.24, 0.62);
        setCenter(split);
        update(ProgramEngine.Snapshot.EMPTY);
    }

    private static Button button(String text, String help, Runnable action) {
        Button b = new Button(text);
        b.setTooltip(new Tooltip(help));
        b.setAccessibleHelp(help);
        b.setOnAction(e -> action.run());
        return b;
    }

    private void toggleSelected() {
        Target.Line l = disassembly.getSelectionModel().getSelectedItem();
        if (l != null) win.programs().toggleBreakpoint(l.address());
    }

    private void goToAddress() {
        String s = address.getText().strip().replaceFirst("^0[xX]", "");
        if (s.isEmpty()) {
            win.programs().showMemory(-1);
            return;
        }
        try {
            win.programs().showMemory(Long.parseUnsignedLong(s, 16));
        } catch (NumberFormatException e) {
            win.status("\"" + address.getText() + "\" is not a hexadecimal address.");
        }
    }

    ListView<Target.Line> disassembly() { return disassembly; }
    TableView<Cpu.Register> registers() { return registers; }
    String memoryText() { return memory.getText(); }

    /** Shows a snapshot if it is newer than the one on screen. */
    void update(ProgramEngine.Snapshot s) {
        if (s.serial() == shown.serial() && s != ProgramEngine.Snapshot.EMPTY) return;
        shown = s;
        state.setText(s.loaded() ? s.title() + ": " + s.state().text : s.state().text);
        state.getStyleClass().removeAll("state-running", "state-error", "state-paused");
        state.getStyleClass().add(s.state() == ProgramEngine.State.FAULT ? "state-error" : s.state() == ProgramEngine.State.RUNNING ? "state-running" : "state-paused");
        message.setText(s.message());
        boolean active = s.state() == ProgramEngine.State.RUNNING || s.state() == ProgramEngine.State.WAITING_INPUT;
        boolean over = s.state() == ProgramEngine.State.HALTED || s.state() == ProgramEngine.State.FAULT || !s.loaded();
        run.setDisable(active || over);
        pause.setDisable(!active);
        step.setDisable(active || over);
        registers.getItems().setAll(s.registers());
        int sel = disassembly.getSelectionModel().getSelectedIndex();
        disassembly.getItems().setAll(s.disassembly());
        if (sel >= 0 && sel < s.disassembly().size()) disassembly.getSelectionModel().select(sel);
        for (int i = 0; i < s.disassembly().size(); i++)
            if (s.disassembly().get(i).address() == s.pc()) {
                disassembly.scrollTo(Math.max(0, i - 3));
                break;
            }
        memory.setText(dump(s));
    }

    private static String dump(ProgramEngine.Snapshot s) {
        StringBuilder sb = new StringBuilder();
        int digits = (s.cellBits() + 3) / 4;
        long[] m = s.memory();
        for (int row = 0; row < m.length; row += 16) {
            sb.append(String.format("%08x ", s.memoryAddress() + row));
            StringBuilder ascii = new StringBuilder();
            for (int i = row; i < Math.min(m.length, row + 16); i++) {
                sb.append(' ').append(m[i] < 0 ? "-".repeat(digits) : String.format("%0" + digits + "x", m[i]));
                ascii.append(m[i] >= 0x20 && m[i] < 0x7F ? (char) m[i] : '.');
            }
            if (s.cellBits() == 8) sb.append("  ").append(ascii);
            sb.append('\n');
        }
        return sb.toString();
    }

    static String hex(long v, int width) {
        int digits = Math.max(1, (Math.min(width, 64) + 3) / 4);
        String h = Long.toHexString(width >= 64 ? v : v & ((1L << width) - 1));
        return "0x" + "0".repeat(Math.max(0, digits - h.length())) + h;
    }

    private static String signed(Cpu.Register r) {
        int w = r.width();
        if (w >= 64 || w <= 1) return Long.toString(r.value());
        long v = r.value() & ((1L << w) - 1);
        return Long.toString(v >= 1L << (w - 1) ? v - (1L << w) : v);
    }
}
