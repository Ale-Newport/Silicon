package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.ListCell;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

/** Drives the code workspace in the real window: open, build, jump to errors, run, console, CPU view. */
@ExtendWith(ApplicationExtension.class)
class CodeWorkspaceTest {
    private MainWindow win;
    private Settings settings;
    private Path dir;

    @Start
    void start(Stage stage) throws Exception {
        System.setProperty("silicon.inWindowMenu", "true");
        dir = Files.createTempDirectory("silicon-code-test");
        settings = Settings.isolated(dir.resolve("data"));
        win = new MainWindow(stage, settings);
        UiTestSupport.show(win);
    }

    @AfterEach
    void stop(FxRobot r) {
        r.interact(() -> {
            for (Window w : List.copyOf(Window.getWindows())) if (w != win.stage() && w instanceof Stage s) s.close();
            win.doc().markSaved(win.doc().file());
            win.dispose();
        });
        settings.discard();
    }

    private <T> T fx(FxRobot r, Supplier<T> s) {
        Object[] out = new Object[1];
        r.interact(() -> out[0] = s.get());
        @SuppressWarnings("unchecked") T t = (T) out[0];
        return t;
    }

    private static void waitFor(String what, Supplier<Boolean> cond) {
        try {
            WaitForAsyncUtils.waitFor(UiTestSupport.TIMEOUT_SECONDS, TimeUnit.SECONDS, () -> cond.get());
        } catch (Exception e) {
            fail("timed out waiting for " + what);
        }
    }

    /** A toolbar button of a code tab, once it is laid out on screen. */
    private Button toolButton(FxRobot r, CodeTab c, String text) {
        Button b = fx(r, () -> c.tab.getContent().lookupAll(".button").stream().map(n -> (Button) n)
                .filter(x -> text.equals(x.getText())).findFirst().orElseThrow());
        waitFor(text + " on screen", () -> fx(r, () -> b.getScene() != null && b.isVisible() && b.getWidth() > 0 && b.localToScreen(0, 0) != null));
        return b;
    }

    /**
     * A screen point on the list cell showing {@code text}, once one is rendered there. The point is near the cell's
     * left end and inside the list's viewport (not under a scroll bar), since a long cell may be wider than a narrow list.
     */
    private Point2D cellWithText(FxRobot r, Node list, String text) {
        Point2D[] found = new Point2D[1];
        waitFor("a cell with " + text, () -> (found[0] = fx(r, () -> {
            Node view = list.lookup(".clipped-container");
            Bounds visible = view.localToScreen(view.getLayoutBounds());
            return list.lookupAll(".list-cell").stream()
                    .filter(n -> n instanceof ListCell<?> c && c.getText() != null && c.getText().contains(text) && c.getWidth() > 0 && c.isVisible())
                    .map(n -> n.localToScreen(Math.min(30, n.getLayoutBounds().getWidth() / 2), n.getLayoutBounds().getHeight() / 2))
                    .filter(p -> p != null && visible.contains(p))
                    .findFirst().orElse(null);
        })) != null);
        return found[0];
    }

    @Test
    void openASourceFileBuildWithAnErrorAndJumpToIt(FxRobot r) throws Exception {
        Path file = dir.resolve("broken.sc");
        Files.writeString(file, "extern int putchar(int c);\n\nint main() {\n    putchar('A');\n    return missing;\n}\n");
        CodeTab c = fx(r, () -> win.openCodeFile(file));
        assertNotNull(c);
        assertEquals(SourceLang.SILICONC, c.lang());
        assertSame(c, fx(r, () -> win.activeCode()));
        assertTrue(fx(r, () -> c.area.getStyleSpans(0, 6).getStyleSpan(0).getStyle().contains("keyword")), "extern is highlighted");

        r.clickOn(toolButton(r, c, "Build"));
        waitFor("the build error", () -> fx(r, () -> win.buildView().getItems().size()) == 1);
        Toolchain.Diag d = fx(r, () -> win.buildView().getItems().getFirst());
        assertEquals("broken.sc:5:12: error: undeclared identifier 'missing'", d.toString());
        waitFor("the line is marked", () -> fx(r, () -> c.area.getParagraph(4).getParagraphStyle().contains("error-line")));

        r.interact(() -> c.area.moveTo(0));
        r.clickOn(cellWithText(r, win.buildView(), "broken.sc:5:12"));
        waitFor("caret on the error", () -> fx(r, () -> c.area.getCurrentParagraph()) == 4);
        assertEquals(11, (int) fx(r, () -> c.area.getCaretColumn()));
        assertSame(c.area, fx(r, () -> win.stage().getScene().getFocusOwner()), "the editor has the focus within the window");

        // Fix it by typing, then save the plain file.
        r.interact(() -> {
            c.area.selectRange(4, 11, 4, 18);
            UiTestSupport.typeOn(c.area, "0");
        });
        assertTrue(fx(r, c::isDirty));
        assertTrue(fx(r, () -> win.save()));
        assertEquals(fx(r, c::text), Files.readString(file));
        assertFalse(fx(r, c::isDirty));
    }

    @Test
    void runAProgramAndUseTheConsole(FxRobot r) {
        CodeTab c = fx(r, () -> win.openUntitledCode("greet.sc", """
                extern int putchar(int c);
                extern int getchar();
                void print(char* s) { while (*s) putchar(*s++); }
                int main() {
                    print("Name? ");
                    int n = 0;
                    while (1) { int ch = getchar(); if (ch == '\\n') break; if (n == 0) print("Hello, "); putchar(ch); n++; }
                    print("!\\n");
                    return n;
                }
                """));
        r.clickOn(toolButton(r, c, "Run"));
        waitFor("the prompt", () -> fx(r, () -> win.console().text()).contains("Name? "));
        waitFor("waiting for input", () -> win.programs().snapshot().state() == ProgramEngine.State.WAITING_INPUT);
        r.clickOn(win.console().input());
        r.interact(() -> UiTestSupport.typeOn(win.console().input(), "Ada\n"));
        waitFor("the greeting", () -> fx(r, () -> win.console().text()).contains("Hello, Ada!"));
        waitFor("exit", () -> fx(r, () -> win.console().text()).contains("exit code 3"));
        assertEquals(ProgramEngine.State.HALTED, win.programs().snapshot().state());
    }

    @Test
    void debugInTheCpuViewWithABreakpoint(FxRobot r) {
        CodeTab c = fx(r, () -> win.openUntitledCode("count.s", """
                    .globl main
                main:
                    li a0, 0
                loop:
                    addi a0, a0, 1
                    li t0, 5
                    blt a0, t0, loop
                    ret
                """));
        r.clickOn(toolButton(r, c, "Debug"));
        waitFor("stopped at main", () -> win.programs().snapshot().state() == ProgramEngine.State.PAUSED);
        waitFor("CPU view shows it", () -> fx(r, () -> win.cpuView().disassembly().getItems().size()) > 0);
        waitFor("the editor to show the pc's line", () -> fx(r, () -> c.area.getParagraph(2).getParagraphStyle().contains("current-line")));

        r.interact(() -> {
            var list = win.cpuView().disassembly();
            for (int i = 0; i < list.getItems().size(); i++)
                if ("loop".equals(list.getItems().get(i).label())) list.scrollTo(i);
        });
        r.clickOn(cellWithText(r, win.cpuView().disassembly(), "loop: addi"));
        waitFor("breakpoint set", () -> win.programs().snapshot().breakpoints().size() == 1);
        long bp = win.programs().snapshot().breakpoints().iterator().next();
        r.clickOn(fx(r, () -> win.cpuView().lookupAll(".button").stream().filter(b -> "Run".equals(((Button) b).getText())).findFirst().orElseThrow()));
        waitFor("hit the breakpoint", () -> win.programs().snapshot().pc() == bp && win.programs().snapshot().state() == ProgramEngine.State.PAUSED);
        r.interact(win.programs()::step);
        waitFor("a0 is 1 after one step", () -> win.programs().snapshot().registers().stream().anyMatch(x -> x.name().equals("a0") && x.value() == 1));
        waitFor("line 6 (li t0, 5) to be current", () -> fx(r, () -> c.area.getParagraph(5).getParagraphStyle().contains("current-line")));
        r.interact(() -> win.programs().toggleBreakpoint(bp));
        r.interact(win.programs()::resume);
        waitFor("finished", () -> win.programs().snapshot().state() == ProgramEngine.State.HALTED);
        assertTrue(win.programs().snapshot().message().contains("exit code 5"), win.programs().snapshot().message());
        waitFor("the memory dump at the stack", () -> fx(r, () -> win.cpuView().memoryText()).startsWith("800fff00"));
    }

    @Test
    void verilogTestbenchOutputAndWaveforms(FxRobot r) {
        CodeTab c = fx(r, () -> win.openUntitledCode("and2.v", CodeTab.template(SourceLang.VERILOG, null)));
        assertEquals("tb_and2", fx(r, () -> c.source().target()));
        r.clickOn(toolButton(r, c, "Run Testbench"));
        waitFor("$display output", () -> fx(r, () -> win.console().text()).contains("a=1 b=1 y=1"));
        waitFor("$finish", () -> fx(r, () -> win.console().text()).contains("$finish at time 30"));
        assertTrue(fx(r, () -> win.timing().showingRecording()));
    }

    @Test
    void projectSourcesAreSavedInTheProject(FxRobot r) throws Exception {
        r.interact(() -> win.newProject());
        assertNull(fx(r, () -> win.newSource("prog.asm")));
        assertNotNull(fx(r, () -> win.newSource("prog.asm")), "duplicate names are refused");
        assertNotNull(fx(r, () -> win.newSource("notes.txt")), "unknown extensions are refused");
        CodeTab c = fx(r, () -> win.activeCode());
        assertTrue(c.inProject());
        r.interact(() -> c.area.appendText("; more\n"));
        Path file = dir.resolve("with-source.silicon");
        assertTrue(fx(r, () -> win.saveTo(file)));
        var saved = ProjectIO.load(file).sources();
        assertEquals(1, saved.size());
        assertEquals("prog.asm", saved.getFirst().name());
        assertEquals("isa-asm:nibble4", saved.getFirst().language());
        assertTrue(saved.getFirst().text().endsWith("; more\n"));

        r.interact(() -> {
            win.newProject();
            assertTrue(win.load(file));
        });
        assertTrue(fx(r, () -> win.codeTabs().isEmpty()), "sources open on demand");
        CodeTab reopened = fx(r, () -> win.openProjectSource("prog.asm"));
        assertEquals(fx(r, c::text), fx(r, reopened::text));
        r.clickOn(toolButton(r, reopened, "Run"));
        waitFor("halted", () -> win.programs().snapshot().state() == ProgramEngine.State.HALTED);
        assertEquals("prog.asm on nibble4", win.programs().snapshot().title());
    }

    @Test
    void savingFromTheDiscardPromptSavesTheProjectNotTheSelectedFile(FxRobot r) throws Exception {
        Path project = dir.resolve("p.silicon");
        r.interact(() -> {
            win.newProject();
            assertTrue(win.saveTo(project));
            assertNull(win.newSource("prog.s"));
        });
        Path plain = dir.resolve("plain.sc");
        Files.writeString(plain, "int main() { return 0; }\n");
        CodeTab c = fx(r, () -> win.openCodeFile(plain));
        r.interact(() -> c.area.appendText("// edited\n"));
        assertSame(c, fx(r, () -> win.activeCode()));
        AtomicReference<Boolean> ok = new AtomicReference<>();
        Platform.runLater(() -> ok.set(win.confirmDiscard()));
        DialogPane[] pane = new DialogPane[1];
        waitFor("the unsaved-changes prompt", () -> (pane[0] = fx(r, () -> Window.getWindows().stream()
                .map(w -> w.getScene() == null ? null : w.getScene().getRoot()).filter(n -> n instanceof DialogPane).map(n -> (DialogPane) n)
                .findFirst().orElse(null))) != null);
        r.interact(() -> {
            ButtonType save = pane[0].getButtonTypes().stream().filter(b -> b.getButtonData() == ButtonBar.ButtonData.YES).findFirst().orElseThrow();
            ((Button) pane[0].lookupButton(save)).fire();
        });
        waitFor("the prompt to finish", () -> ok.get() != null);
        assertTrue(ok.get());
        assertEquals(List.of("prog.s"), ProjectIO.load(project).sources().stream().map(s -> s.name()).toList(), "the project was saved");
        assertFalse(fx(r, () -> win.doc().isDirty()));
    }

    @Test
    void undoAndRedoKeepTypingInProjectSources(FxRobot r) {
        r.interact(() -> {
            win.newProject();
            assertNull(win.newSource("prog.s"));
        });
        CodeTab c = fx(r, () -> win.activeCode());
        String template = fx(r, c::text);
        r.interact(() -> c.area.appendText("# typed\n"));
        Button build = toolButton(r, c, "Build");
        r.interact(build::requestFocus);
        r.interact(win::undo);
        assertEquals(template, fx(r, () -> win.doc().project().sources().getFirst().text()));
        assertTrue(fx(r, () -> win.codeTabs().contains(c)), "the source still exists, so its tab stays");
        assertEquals(template, fx(r, c::text), "the tab shows the restored text");
        r.interact(win::redo);
        assertEquals(template + "# typed\n", fx(r, () -> win.doc().project().sources().getFirst().text()));
        assertEquals(template + "# typed\n", fx(r, c::text));
        assertFalse(fx(r, c::isDirty));
    }

    @Test
    void veryLargeFilesAreNotHighlighted(FxRobot r) {
        String big = "int x;\n".repeat(CodeTab.MAX_HIGHLIGHT / 7 + 1);
        CodeTab c = fx(r, () -> win.openUntitledCode("big.sc", big));
        assertTrue(fx(r, () -> c.area.getStyleSpans(0, 3).getStyleSpan(0).getStyle().isEmpty()), "plain text above the limit");
        r.interact(() -> c.area.deleteText(7, c.area.getLength()));
        waitFor("highlighting once it is small again", () -> fx(r, () -> c.area.getStyleSpans(0, 3).getStyleSpan(0).getStyle().contains("keyword")));
    }

    @Test
    void unsavedCodeTabsAreAutosaved(FxRobot r) throws Exception {
        CodeTab c = fx(r, () -> win.openUntitledCode("sum.sc", "int main() { return 0; }\n"));
        r.interact(() -> c.area.appendText("// mine\n"));
        r.interact(win::autosaveNow);
        win.flushAutosave();
        List<Project.Source> code = new Recovery.Candidate(win.recovery().file(), null, null).code();
        assertEquals(List.of(new Project.Source("sum.sc", "siliconc", "int main() { return 0; }\n// mine\n")), code);
    }
}
