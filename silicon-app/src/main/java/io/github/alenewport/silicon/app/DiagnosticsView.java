package io.github.alenewport.silicon.app;

import java.util.ArrayList;
import java.util.List;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;

/**
 * Lists elaboration problems, undriven inputs and simulation errors. Activating an entry (click or
 * Enter) opens the sheet instance and selects the offending part.
 */
final class DiagnosticsView extends ListView<SimEngine.Problem> {
    private final MainWindow win;
    private List<SimEngine.Problem> shown = List.of();
    private String shownError;

    DiagnosticsView(MainWindow win) {
        this.win = win;
        setAccessibleText("Diagnostics");
        setPlaceholder(new Label("No problems found."));
        setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(SimEngine.Problem p, boolean empty) {
                super.updateItem(p, empty);
                getStyleClass().removeAll("diag-error", "diag-warning");
                if (empty || p == null) {
                    setText(null);
                    setAccessibleText(null);
                    return;
                }
                String where = p.partId() == null ? (p.path().isEmpty() ? "" : p.path()) : p.path() + p.partId();
                String text = (p.error() ? "Error" : "Warning") + (where.isEmpty() ? "" : "  " + where) + ":  " + p.message();
                setText(text);
                setAccessibleText(text);
                getStyleClass().add(p.error() ? "diag-error" : "diag-warning");
            }
        });
        setOnMouseClicked(e -> activate());
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) activate();
        });
    }

    private void activate() {
        SimEngine.Problem p = getSelectionModel().getSelectedItem();
        if (p != null) win.showProblem(p);
    }

    /** Updates the list when the frame's diagnostics or error changed. Returns the problem count. */
    int update(SimEngine.Frame f) {
        if (f.diagnostics() == shown && java.util.Objects.equals(f.error(), shownError)) return getItems().size();
        shown = f.diagnostics();
        shownError = f.error();
        List<SimEngine.Problem> items = new ArrayList<>();
        if (f.error() != null) items.add(new SimEngine.Problem(true, "", null, "Simulation stopped: " + f.error()));
        items.addAll(f.diagnostics());
        getItems().setAll(items);
        return items.size();
    }
}
