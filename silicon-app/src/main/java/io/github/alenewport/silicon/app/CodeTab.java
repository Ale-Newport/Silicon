package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.isa.IsaLoader;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javafx.animation.PauseTransition;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.Tab;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.util.Duration;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;

/**
 * A code editor tab for one source: RISC-V assembly, SiliconC, Verilog or ISA assembly. The text
 * lives either in the project's {@code sources} (copied back on save and autosave) or in a plain
 * file; an untitled tab (an example) is saved with Save As. The toolbar builds and runs it.
 */
final class CodeTab {
    /** Longer texts stay plain: re-highlighting them after every typing pause would stall the UI thread. */
    static final int MAX_HIGHLIGHT = 512 * 1024;

    private final MainWindow win;
    final Tab tab = new Tab();
    final CodeArea area = new CodeArea();
    private final SourceLang lang;
    private final String name;
    private Path file;
    private final boolean inProject;
    private String savedText;
    private String isa;
    private final ComboBox<String> cpuBox = new ComboBox<>(), topBox = new ComboBox<>();
    private final Label info = new Label();
    private final Button build;
    private final PauseTransition rehighlight = new PauseTransition(Duration.millis(120));
    private final Set<Integer> marked = new HashSet<>();
    private boolean plain;

    /**
     * @param inProject the text is the project source called {@code name}
     * @param file      the plain file holding the text, or null
     */
    CodeTab(MainWindow win, String name, SourceLang lang, String text, Path file, boolean inProject, String isa) {
        this.win = win;
        this.name = name;
        this.lang = lang;
        this.file = file;
        this.inProject = inProject;
        this.isa = isa;
        this.savedText = text;
        area.getStyleClass().add("code-editor");
        area.setParagraphGraphicFactory(LineNumberFactory.get(area));
        area.replaceText(text);
        area.getUndoManager().forgetHistory();
        area.moveTo(0);
        area.setAccessibleText("Code editor: " + name);
        area.setAccessibleHelp(lang.title + ". Escape moves focus to the Build button.");
        rehighlight.setOnFinished(e -> highlight());
        area.textProperty().addListener((o, a, b) -> {
            clearMarks();
            updateTitle();
            rehighlight.playFromStart();
        });

        build = button("Build", "Check for errors without running (" + MainWindow.MOD + "+B)", () -> win.buildCode(this));
        ToolBar bar = new ToolBar(build);
        if (lang == SourceLang.VERILOG) {
            topBox.setAccessibleText("Top module to simulate");
            topBox.setTooltip(new Tooltip("Module to simulate: normally the testbench"));
            bar.getItems().addAll(button("Run Testbench", "Simulate the top module, print its output and plot its signals (F5)", () -> win.runCode(this, false)),
                    new Label("Top"), topBox, new Separator(),
                    button("Open as Schematic...", "Translate a module into an auto-laid-out schematic", () -> win.openAsSchematic(this)));
        } else {
            bar.getItems().addAll(button("Run", "Build and run on the CPU; output appears in the Console (F5)", () -> win.runCode(this, false)),
                    button("Debug", "Build and stop at main in the CPU view (F6)", () -> win.runCode(this, true)));
        }
        if (lang == SourceLang.ISA_ASM) {
            cpuBox.getItems().addAll(IsaLoader.BUNDLED);
            cpuBox.setValue(isa);
            cpuBox.setAccessibleText("CPU to assemble for");
            cpuBox.setTooltip(new Tooltip("Bundled ISA-designer CPU"));
            cpuBox.valueProperty().addListener((o, a, b) -> {
                this.isa = b;
                updateTitle();
            });
            bar.getItems().addAll(new Separator(), new Label("CPU"), cpuBox);
        }
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        info.getStyleClass().add("hint");
        bar.getItems().addAll(spacer, info);
        bar.getStyleClass().add("tool-strip");
        area.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                build.requestFocus();
                e.consume();
            }
        });

        BorderPane content = new BorderPane(new VirtualizedScrollPane<>(area));
        content.setTop(bar);
        tab.setContent(content);
        tab.setUserData(this);
        tab.setTooltip(new Tooltip(file != null ? file.toString() : inProject ? name + " (project source)" : name + " (not saved)"));
        highlight();
        updateTitle();
    }

    private static Button button(String text, String help, Runnable action) {
        Button b = new Button(text);
        b.setTooltip(new Tooltip(help));
        b.setAccessibleHelp(help);
        b.setOnAction(e -> action.run());
        return b;
    }

    String name() { return name; }
    SourceLang lang() { return lang; }
    Path file() { return file; }
    boolean inProject() { return inProject; }
    String isa() { return isa; }
    String text() { return area.getText(); }
    boolean isDirty() { return !area.getText().equals(savedText); }

    /** The {@code language} id to store in the project. */
    String languageId() { return lang.languageId(isa); }

    /** The text was written to {@code to} (a plain file, or null for the project). */
    void markSaved(Path to) {
        if (to != null) {
            file = to;
            tab.setTooltip(new Tooltip(to.toString()));
        }
        savedText = area.getText();
        updateTitle();
    }

    /** Marks text restored after a crash as unsaved, so closing it asks first. */
    void markRecovered() {
        savedText = null;
        updateTitle();
    }

    Toolchain.SourceFile source() {
        String target = lang == SourceLang.ISA_ASM ? isa : lang == SourceLang.VERILOG ? topBox.getValue() : null;
        return new Toolchain.SourceFile(name, lang, area.getText(), target);
    }

    private void updateTitle() {
        tab.setText((isDirty() ? "*" : "") + name);
        info.setText(lang.title + (lang == SourceLang.ISA_ASM ? " (" + isa + ")" : "") + (inProject ? " · project source" : file == null ? " · not saved" : "")
                + (area.getLength() > MAX_HIGHLIGHT ? " · too large to highlight" : ""));
    }

    private void highlight() {
        String text = area.getText();
        if (text.length() > MAX_HIGHLIGHT) {
            if (!plain) area.clearStyle(0, text.length());
            plain = true;
        } else {
            plain = false;
            if (!text.isEmpty()) area.setStyleSpans(0, Highlighter.spans(lang, text));
        }
        if (lang == SourceLang.VERILOG) {
            List<String> modules = Toolchain.modules(text);
            String keep = topBox.getValue();
            if (!topBox.getItems().equals(modules)) topBox.getItems().setAll(modules);
            topBox.setValue(keep != null && modules.contains(keep) ? keep : Toolchain.defaultTop(text));
        }
    }

    /** Marks the lines of errors (1-based) until the text changes. */
    void showDiagnostics(List<Toolchain.Diag> diags) {
        clearMarks();
        for (Toolchain.Diag d : diags) if (d.file().equals(name) && d.line() > 0) mark(d.line() - 1, d.error() ? "error-line" : "warning-line");
    }

    /** Highlights the line the CPU is at (1-based), or clears it with 0. */
    void showCurrentLine(int line) {
        for (int p : Set.copyOf(marked))
            if (p < area.getParagraphs().size() && area.getParagraph(p).getParagraphStyle().contains("current-line")) {
                area.setParagraphStyle(p, List.of());
                marked.remove(p);
            }
        if (line > 0 && line <= area.getParagraphs().size()) {
            mark(line - 1, "current-line");
            area.showParagraphInViewport(line - 1);
        }
    }

    private void mark(int par, String style) {
        if (par >= area.getParagraphs().size()) return;
        area.setParagraphStyle(par, List.of(style));
        marked.add(par);
    }

    private void clearMarks() {
        for (int p : marked) if (p < area.getParagraphs().size()) area.setParagraphStyle(p, List.of());
        marked.clear();
    }

    /** Selects this tab and puts the caret at a 1-based line and column. */
    void jumpTo(int line, int column) {
        win.selectTab(tab);
        int par = Math.clamp(line - 1, 0, area.getParagraphs().size() - 1);
        int col = Math.clamp(column - 1, 0, area.getParagraph(par).length());
        area.moveTo(par, col);
        area.requestFollowCaret();
        area.requestFocus();
    }

    /** Starter text for a new source. */
    static String template(SourceLang lang, String isa) {
        return switch (lang) {
            case RISCV_ASM -> """
                    # RISC-V assembly (RV32IM). The runtime calls main and exits with a0.
                    # putchar(a0) writes to the console, getchar() reads from it.
                        .text
                        .globl main
                    main:
                        addi sp, sp, -16
                        sw ra, 12(sp)
                        la s0, message
                    1:  lbu a0, 0(s0)
                        beqz a0, 2f
                        call putchar
                        addi s0, s0, 1
                        j 1b
                    2:  lw ra, 12(sp)
                        addi sp, sp, 16
                        li a0, 0
                        ret

                        .data
                    message:
                        .string "Hello from RISC-V!\\n"
                    """;
            case SILICONC -> """
                    // SiliconC: the runtime calls main and exits with its result.
                    extern int putchar(int c);
                    extern int getchar();

                    void print(char* s) {
                        while (*s) putchar(*s++);
                    }

                    int main() {
                        print("Hello from SiliconC!\\n");
                        return 0;
                    }
                    """;
            case VERILOG -> """
                    // A module and a self-checking testbench. Run Testbench simulates tb_and2.
                    module and2(input a, input b, output y);
                      assign y = a & b;
                    endmodule

                    module tb_and2;
                      reg a, b;
                      wire y;
                      and2 dut(.a(a), .b(b), .y(y));
                      initial begin
                        a = 0; b = 0;
                        #10 a = 1;
                        #10 b = 1;
                        #10 $display("a=%b b=%b y=%b", a, b, y);
                        $finish;
                      end
                    endmodule
                    """;
            case ISA_ASM -> switch (isa) {
                case "byte8" -> """
                        ; Byte-8: add 5 + 4 + 3 + 2 + 1 into r0, then halt.
                                LD r0, #0
                                LD r1, #5
                        loop:   ADD r0, r1
                                DEC r1
                                JNZ loop
                                HLT
                        """;
                case "word16" -> """
                        ; Word-16: r1 = 6 * 7 by repeated addition, then halt.
                                LI r1, 0
                                LI r2, 7
                                LI r3, 6
                                LI r4, 0
                        loop:   ADD r1, r1, r2
                                ADDI r3, r3, -1
                                BNE r3, r4, loop
                                HLT
                        """;
                default -> """
                        ; Nibble-4: count A up from 0 until it wraps to 0, then halt.
                                LDI 0
                        loop:   ADDI 1
                                JZ done
                                JMP loop
                        done:   HLT
                        """;
            };
        };
    }
}
