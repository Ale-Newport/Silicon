package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.Rotation;
import io.github.alenewport.silicon.schematic.Schematic;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Property inspector. With one part selected it edits the part's properties (validated by the part
 * type, with the problem shown under the field), rotation and mirroring; with nothing selected it
 * edits the sheet's name and description.
 */
final class Inspector extends VBox {
    private final MainWindow win;
    private final Label title = new Label("Properties");
    private final GridPane grid = new GridPane();
    private Node firstField;
    /** The project the controls edit; undo, redo and open replace it, leaving the controls stale. */
    private Project builtFor;

    Inspector(MainWindow win) {
        this.win = win;
        getStyleClass().add("inspector");
        title.getStyleClass().add("panel-title");
        grid.getStyleClass().add("inspector-grid");
        grid.setHgap(8);
        grid.setVgap(4);
        ScrollPane scroll = new ScrollPane(grid);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("edge-to-edge");
        VBox.setVgrow(scroll, Priority.ALWAYS);
        getChildren().addAll(title, scroll);
    }

    void focusFirstField() {
        if (firstField != null) firstField.requestFocus();
    }

    boolean isFor(Project p) { return builtFor == p; }

    /** Rebuilds the inspector for the selection of {@code tab}. */
    void show(EditorTab tab) {
        builtFor = win.doc().project();
        grid.getChildren().clear();
        firstField = null;
        row = 0;
        if (tab == null || tab.schematic() == null) {
            title.setText("Properties");
            return;
        }
        CircuitCanvas cv = tab.canvas;
        List<Part> parts = cv.selectedParts();
        int count = parts.size() + cv.selWires.size() + cv.selNotes.size();
        if (count == 0) showSheet(tab);
        else if (parts.size() == 1 && count == 1) showPart(tab, parts.getFirst());
        else if (cv.selNotes.size() == 1 && count == 1) showNote(tab, cv.selNotes.iterator().next());
        else {
            title.setText(count + " items selected");
            info(cv.selWires.size() == count ? count + " wire segments" : "Rotate (R), mirror (M), move with the arrow keys or delete.");
        }
    }

    private int row;

    private void info(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("hint");
        grid.add(l, 0, row++, 2, 1);
    }

    private Label error() {
        Label e = new Label();
        e.getStyleClass().add("validation-error");
        e.setWrapText(true);
        e.setManaged(false);
        e.setVisible(false);
        return e;
    }

    private static void showError(Label e, String msg) {
        e.setText(msg == null ? "" : msg);
        e.setVisible(msg != null);
        e.setManaged(msg != null);
    }

    private void addRow(String label, Node field, Label error) {
        Label l = new Label(label);
        l.setLabelFor(field);
        l.setMinWidth(70);
        grid.add(l, 0, row);
        grid.add(field, 1, row++);
        GridPane.setHgrow(field, Priority.ALWAYS);
        if (error != null) grid.add(error, 1, row++);
        if (firstField == null) firstField = field;
    }

    /** A text field that applies on Enter or focus loss; {@code apply} returns an error message or null. */
    private TextField textField(String label, String value, Function<String, String> apply) {
        TextField f = new TextField(value);
        f.setAccessibleText(label);
        Label err = error();
        Runnable commit = () -> {
            if (f.getText().equals(value) && !err.isVisible()) return;
            showError(err, apply.apply(f.getText()));
        };
        f.setOnAction(e -> commit.run());
        f.focusedProperty().addListener((o, was, is) -> { if (!is) commit.run(); });
        addRow(label, f, err);
        return f;
    }

    private void showPart(EditorTab tab, Part p) {
        row = 0;
        PartType t = win.typeOf(p);
        title.setText(t == null ? p.type() : t.name());
        Label id = new Label(p.id());
        addRow("ID", id, null);
        firstField = null;
        if (t == null) {
            info("Unknown part type " + p.type() + ". It cannot be simulated.");
            return;
        }
        info(t.description());
        for (PartType.Prop prop : t.props()) {
            String current = p.get(prop.key()) == null ? prop.defaultValue() : p.get(prop.key());
            if (!prop.choices().isEmpty()) {
                ChoiceBox<String> box = new ChoiceBox<>();
                box.getItems().addAll(prop.choices());
                box.setValue(prop.choices().contains(current) ? current : prop.defaultValue());
                box.setAccessibleText(prop.label());
                box.setOnAction(e -> edit(p, prop, box.getValue()));
                addRow(prop.label(), box, null);
            } else {
                textField(prop.label(), current, text -> {
                    try {
                        edit(p, prop, prop.validate(text));
                        return null;
                    } catch (IllegalArgumentException ex) {
                        return ex.getMessage();
                    }
                });
            }
        }
        ChoiceBox<Rotation> rot = new ChoiceBox<>();
        rot.getItems().addAll(Rotation.values());
        rot.setValue(p.rotation());
        rot.setAccessibleText("Rotation");
        rot.setOnAction(e -> {
            if (rot.getValue() != p.rotation()) {
                p.rotate(rot.getValue());
                win.commit();
            }
        });
        addRow("Rotation", rot, null);
        CheckBox mirror = new CheckBox("Mirrored");
        mirror.setSelected(p.mirrored());
        mirror.setOnAction(e -> {
            p.mirror(mirror.isSelected());
            win.commit();
        });
        addRow("", mirror, null);
        if (p.type().equals(io.github.alenewport.silicon.schematic.PartLibrary.SUB)) {
            Button open = new Button("Open Subcircuit");
            open.setOnAction(e -> tab.enter(p));
            addRow("", open, null);
        }
    }

    private void edit(Part p, PartType.Prop prop, String value) {
        if (value.equals(p.get(prop.key()))) return;
        p.set(prop.key(), value);
        win.commit();
    }

    private void showNote(EditorTab tab, int index) {
        row = 0;
        title.setText("Note");
        Schematic s = tab.schematic();
        Schematic.Note n = s.notes().get(index);
        TextArea area = new TextArea(n.text());
        area.setPrefRowCount(4);
        area.setWrapText(true);
        area.setAccessibleText("Note text");
        area.focusedProperty().addListener((o, was, is) -> {
            if (!is && index < s.notes().size() && !area.getText().equals(s.notes().get(index).text())) {
                s.notes().set(index, new Schematic.Note(n.at(), area.getText()));
                win.commit();
            }
        });
        addRow("Text", area, null);
    }

    private void showSheet(EditorTab tab) {
        row = 0;
        Schematic s = tab.schematic();
        title.setText("Sheet");
        textField("Name", s.name(), name -> win.renameSheet(s, name));
        TextArea desc = new TextArea(s.description());
        desc.setPrefRowCount(3);
        desc.setWrapText(true);
        desc.setAccessibleText("Sheet description");
        Consumer<String> setDesc = text -> {
            if (!text.equals(s.description())) {
                s.setDescription(text);
                win.commit();
            }
        };
        desc.focusedProperty().addListener((o, was, is) -> { if (!is) setDesc.accept(desc.getText()); });
        addRow("Description", desc, null);
        boolean main = s.name().equals(win.doc().project().mainCircuit());
        CheckBox mainBox = new CheckBox("Main circuit");
        mainBox.setSelected(main);
        mainBox.setDisable(main);
        mainBox.setOnAction(e -> {
            win.doc().project().setMainCircuit(s.name());
            win.commit();
        });
        addRow("", mainBox, null);
        info("Sheets with input and output pins appear under \"Subcircuits\" in the palette. "
                + "Nothing selected: click a part, or drag a rectangle to select several.");
        if (win.doc().project().circuits().size() > 1) {
            Button delete = new Button("Delete Sheet...");
            delete.setOnAction(e -> win.deleteSheet(s));
            addRow("", delete, null);
        }
    }
}
