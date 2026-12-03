package io.github.alenewport.silicon.app;

import java.util.List;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;

/**
 * Compiler, assembler and Verilog messages as {@code file:line:col}. Activating one (click or
 * Enter) opens its code tab with the caret on the spot.
 */
final class BuildView extends ListView<Toolchain.Diag> {
    private final MainWindow win;
    private final Label placeholder = new Label("Build a code tab to see its errors here.");

    BuildView(MainWindow win) {
        this.win = win;
        setAccessibleText("Build messages");
        setPlaceholder(placeholder);
        setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(Toolchain.Diag d, boolean empty) {
                super.updateItem(d, empty);
                getStyleClass().removeAll("diag-error", "diag-warning");
                if (empty || d == null) {
                    setText(null);
                    setAccessibleText(null);
                    return;
                }
                setText(d.toString());
                setAccessibleText(d.toString());
                getStyleClass().add(d.error() ? "diag-error" : "diag-warning");
            }
        });
        setOnMouseClicked(e -> activate());
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) activate();
        });
    }

    private void activate() {
        Toolchain.Diag d = getSelectionModel().getSelectedItem();
        if (d != null) win.showDiag(d);
    }

    /** Shows the messages of a build of {@code file}. Returns the number of errors. */
    int show(String file, List<Toolchain.Diag> diags) {
        getItems().setAll(diags);
        placeholder.setText(file + " built without errors or warnings.");
        return (int) diags.stream().filter(Toolchain.Diag::error).count();
    }
}
