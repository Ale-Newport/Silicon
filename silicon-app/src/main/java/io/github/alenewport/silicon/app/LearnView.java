package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.app.Challenges.Challenge;
import io.github.alenewport.silicon.app.Challenges.CircuitChallenge;
import io.github.alenewport.silicon.app.Challenges.ProgramChallenge;
import io.github.alenewport.silicon.app.Challenges.Result;
import io.github.alenewport.silicon.schematic.ProjectIO;
import java.util.function.Supplier;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/**
 * The learning path: the list of challenges with their progress, and for the selected one its
 * task, Start (open the starting circuit or file), Check (validate on a worker thread) and the
 * reference solution. Progress is kept in {@link Settings}.
 */
final class LearnView extends SplitPane {
    private final MainWindow win;
    private final ListView<Challenge> list = new ListView<>();
    private final Label title = new Label(), description = new Label(), result = new Label(), progress = new Label();
    private final Button start, check, solution, next;

    LearnView(MainWindow win) {
        this.win = win;
        list.getItems().setAll(Challenges.all());
        list.setAccessibleText("Challenges");
        list.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(Challenge c, boolean empty) {
                super.updateItem(c, empty);
                if (empty || c == null) {
                    setText(null);
                    setAccessibleText(null);
                    return;
                }
                boolean done = win.settings().challengeDone(c.id());
                int n = Challenges.all().indexOf(c) + 1;
                setText((done ? "✓ " : "   ") + n + ". " + c.title());
                setAccessibleText(n + ". " + c.title() + (done ? ", completed" : ""));
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> show(b));

        title.getStyleClass().add("learn-title");
        description.setWrapText(true);
        result.setWrapText(true);
        result.getStyleClass().add("learn-result");
        progress.getStyleClass().add("hint");
        start = button("Start", "Open this challenge's starting circuit or file", () -> win.startChallenge(selected()));
        check = button("Check", "Test your circuit or program against this challenge", this::check);
        solution = button("Show Solution", "Open the reference solution", () -> win.showSolution(selected()));
        next = button("Next", "Go to the next challenge", () -> list.getSelectionModel().selectNext());
        check.getStyleClass().add("accent");
        HBox buttons = new HBox(8, start, check, solution, next);
        // Buttons and the verdict come first: the tool pane is short and the description may scroll.
        VBox details = new VBox(8, title, buttons, result, description, progress);
        details.setPadding(new Insets(10, 14, 10, 14));
        ScrollPane scroll = new ScrollPane(details);
        scroll.setFitToWidth(true);
        getItems().addAll(list, scroll);
        setDividerPositions(0.3);
        updateProgress();
        list.getSelectionModel().select(firstOpen());
    }

    private static Button button(String text, String help, Runnable action) {
        Button b = new Button(text);
        b.setTooltip(new Tooltip(help));
        b.setAccessibleHelp(help);
        b.setOnAction(e -> action.run());
        return b;
    }

    ListView<Challenge> list() { return list; }
    String resultText() { return result.getText(); }

    Challenge selected() { return list.getSelectionModel().getSelectedItem(); }

    void select(Challenge c) { list.getSelectionModel().select(c); }

    private Challenge firstOpen() {
        return Challenges.all().stream().filter(c -> !win.settings().challengeDone(c.id())).findFirst().orElse(Challenges.all().getFirst());
    }

    private void show(Challenge c) {
        boolean none = c == null;
        title.setText(none ? "" : c.title());
        description.setText(none ? "" : c.description() + "\n\n" + (c instanceof ProgramChallenge p
                ? "Start opens " + p.file() + "; edit it there, then press Check."
                : "Start opens a new project with the input and output pins; wire your circuit between them, then press Check."));
        setResult(null);
        for (Button b : new Button[]{start, check, solution}) b.setDisable(none);
        next.setDisable(none || Challenges.all().indexOf(c) == Challenges.all().size() - 1);
    }

    private void setResult(Result r) {
        result.getStyleClass().removeAll("learn-pass", "learn-fail");
        if (r == null) {
            result.setText("");
            return;
        }
        result.setText((r.passed() ? "Passed. " : "Not yet. ") + r.message());
        result.getStyleClass().add(r.passed() ? "learn-pass" : "learn-fail");
    }

    private void updateProgress() {
        long done = Challenges.all().stream().filter(c -> win.settings().challengeDone(c.id())).count();
        progress.setText(done + " of " + Challenges.all().size() + " challenges completed.");
    }

    /** Checks the current project (circuits) or the challenge's code tab (programs) off the UI thread. */
    void check() {
        Challenge c = selected();
        if (c == null) return;
        Supplier<Result> work;
        switch (c) {
            case CircuitChallenge cc -> {
                String json = win.doc().json();
                work = () -> Challenges.check(cc, ProjectIO.fromJson(json));
            }
            case ProgramChallenge pc -> {
                CodeTab tab = win.codeTabs().stream().filter(t -> t.name().equals(pc.file())).findFirst().orElse(null);
                if (tab == null) {
                    finished(c, Result.fail("Press Start to open " + pc.file() + ", write your program there, then press Check."));
                    return;
                }
                String text = tab.text();
                work = () -> Challenges.check(pc, text);
            }
        }
        check.setDisable(true);
        result.getStyleClass().removeAll("learn-pass", "learn-fail");
        result.setText("Checking...");
        win.programs().background(work, r -> finished(c, r), e -> finished(c, Result.fail("The check failed: " + e.getMessage())));
    }

    private void finished(Challenge c, Result r) {
        check.setDisable(false);
        win.status(c.title() + ": " + (r.passed() ? "passed." : "not yet."));
        if (r.passed()) {
            win.settings().setChallengeDone(c.id());
            list.refresh();
            updateProgress();
        }
        if (c == selected()) setResult(r);
    }
}
