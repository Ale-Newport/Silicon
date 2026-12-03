package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javafx.scene.control.Button;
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

/** The learning path in the real window: start a challenge, fail the check, solve it, pass, keep the progress. */
@ExtendWith(ApplicationExtension.class)
class LearnTest {
    private MainWindow win;
    private Settings settings;

    @Start
    void start(Stage stage) throws Exception {
        System.setProperty("silicon.inWindowMenu", "true");
        Path dir = Files.createTempDirectory("silicon-learn-test");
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

    private Button button(FxRobot r, String text) {
        Button b = fx(r, () -> win.learn().lookupAll(".button").stream().map(n -> (Button) n)
                .filter(x -> text.equals(x.getText())).findFirst().orElseThrow());
        // The Learn tab may have just been selected: wait until its layout has settled where it will be clicked.
        Object[] last = {null};
        waitFor(text + " on screen", () -> {
            Object at = fx(r, () -> b.getScene() != null && b.isVisible() && !b.isDisabled() && b.getWidth() > 0 ? b.localToScreen(b.getLayoutBounds()) : null);
            boolean stable = at != null && at.equals(last[0]);
            last[0] = at;
            WaitForAsyncUtils.sleep(50, TimeUnit.MILLISECONDS);
            return stable;
        });
        return b;
    }

    private String checkResult(FxRobot r) {
        r.interact(() -> win.status(""));
        r.clickOn(button(r, "Check"));
        waitFor("a check result", () -> fx(r, () -> win.statusText().endsWith("passed.") || win.statusText().endsWith("not yet.")));
        return fx(r, () -> win.learn().resultText());
    }

    @Test
    void completeACircuitChallengeWithTheReferenceSolution(FxRobot r) {
        Challenges.Challenge ha = Challenges.byId("half-adder");
        r.interact(() -> win.showLearn(ha));
        assertEquals("not-from-nand", Challenges.all().getFirst().id());
        r.clickOn(button(r, "Start"));
        assertEquals("half-adder", fx(r, () -> win.doc().project().mainCircuit()), "the starter sheet is open");
        String fail = checkResult(r);
        assertTrue(fail.startsWith("Not yet. Output \"sum\" is not driven"), fail);
        assertFalse(settings.challengeDone("half-adder"));

        r.clickOn(button(r, "Show Solution"));
        assertEquals("half_adder", fx(r, () -> win.doc().project().mainCircuit()));
        String pass = checkResult(r);
        assertEquals("Passed. Correct! All 4 checks passed.", pass);
        assertTrue(settings.challengeDone("half-adder"), "progress is saved in the settings");
        waitFor("the list marks it done", () -> fx(r, () -> win.learn().list().lookupAll(".list-cell").stream()
                .anyMatch(n -> n instanceof ListCell<?> c && c.getText() != null && c.getText().startsWith("✓ 3. Half adder"))));

        // A new window with the same settings remembers the progress and starts at the first open challenge.
        r.interact(() -> assertEquals("not-from-nand", new LearnView(win).selected().id()));
    }

    @Test
    void completeAProgramChallengeInItsCodeTab(FxRobot r) {
        Challenges.ProgramChallenge fib = (Challenges.ProgramChallenge) Challenges.byId("fibonacci");
        r.interact(() -> win.showLearn(fib));
        String missing = checkResult(r);
        assertTrue(missing.contains("Press Start to open fib.sc"), missing);
        r.clickOn(button(r, "Start"));
        CodeTab tab = fx(r, () -> win.activeCode());
        assertEquals("fib.sc", tab.name());
        assertTrue(checkResult(r).startsWith("Not yet. With n = 1, main returned 0 instead of 1."));
        r.interact(() -> tab.area.replaceText(fib.reference()));
        assertEquals("Passed. Correct! fib(n) is right for n = [0, 1, 2, 3, 10, 20, 23].", checkResult(r));
        assertTrue(settings.challengeDone("fibonacci"));
        r.clickOn(button(r, "Next"));
        assertEquals("reverse", fx(r, () -> win.learn().selected().id()));
    }

    @Test
    void theWelcomePageOpensTheLearningPathAndExamplePrograms(FxRobot r) {
        r.interact(() -> win.showWelcome(true));
        Button learn = fx(r, () -> win.welcome().lookupAll(".button").stream().map(n -> (Button) n)
                .filter(b -> "Start Learning".equals(b.getText())).findFirst().orElseThrow());
        r.interact(learn::fire);
        assertFalse(fx(r, () -> win.welcomeVisible()));
        assertTrue(fx(r, () -> win.learnShowing()), "the Learn tab is selected");

        r.interact(() -> win.showWelcome(true));
        Button primes = fx(r, () -> win.welcome().lookupAll(".button").stream().map(n -> (Button) n)
                .filter(b -> b.getAccessibleText() != null && b.getAccessibleText().startsWith("Open example program Prime numbers")).findFirst().orElseThrow());
        r.interact(primes::fire);
        assertEquals("primes.sc", fx(r, () -> win.activeCode().name()));
        assertFalse(fx(r, () -> win.welcomeVisible()));
    }
}
