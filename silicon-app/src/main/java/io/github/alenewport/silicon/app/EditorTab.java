package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.Schematic;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;

/**
 * One editor tab: a root sheet and, while browsing the hierarchy, the chain of subcircuit instances
 * below it. The root is simulated as the top level; inner sheets show the values of that instance.
 */
final class EditorTab {
    private final MainWindow win;
    private String root;
    private final List<String> stack = new ArrayList<>();
    final Tab tab = new Tab();
    final CircuitCanvas canvas;
    private final HBox breadcrumb = new HBox(4);

    EditorTab(MainWindow win, String root) {
        this.win = win;
        this.root = root;
        this.canvas = new CircuitCanvas(win, this);
        breadcrumb.getStyleClass().add("breadcrumb");
        BorderPane content = new BorderPane(canvas);
        content.setTop(breadcrumb);
        tab.setContent(content);
        tab.setUserData(this);
        refresh();
    }

    String root() { return root; }

    void renameRoot(String newName) {
        root = newName;
        refresh();
    }

    /** Instance path of the sheet being shown: "" at the root, "u1/u3/" inside subcircuits. */
    String path() {
        StringBuilder sb = new StringBuilder();
        for (String id : stack) sb.append(id).append('/');
        return sb.toString();
    }

    Schematic schematic() { return SimEngine.sheetAt(win.doc().project(), root, path()); }

    String circuitName() {
        Schematic s = schematic();
        return s == null ? root : s.name();
    }

    void enter(Part sub) {
        if (!PartLibrary.SUB.equals(sub.type()) || win.doc().project().circuit(PartLibrary.CIRCUIT.value(sub)) == null) return;
        stack.add(sub.id());
        navigated();
    }

    /** Goes up to {@code depth} levels below the root (0 = the root sheet). */
    void up(int depth) {
        while (stack.size() > depth) stack.removeLast();
        navigated();
    }

    /** Opens the sheet instance at {@code path} (as reported by diagnostics); returns false if it does not exist. */
    boolean navigate(String path) {
        List<String> old = new ArrayList<>(stack);
        stack.clear();
        for (String id : path.split("/")) if (!id.isEmpty()) stack.add(id);
        if (schematic() == null) {
            stack.clear();
            stack.addAll(old);
            return false;
        }
        navigated();
        return true;
    }

    private void navigated() {
        canvas.clearSelection();
        canvas.armPlacement(null);
        canvas.modelChanged();
        refresh();
        canvas.fit();
        win.palette().refresh();
        win.selectionChanged(this);
    }

    /** Repairs the view after undo or a rename and redraws the breadcrumb. Returns false if the root is gone. */
    boolean refresh() {
        if (win.doc().project().circuit(root) == null) return false;
        while (schematic() == null && !stack.isEmpty()) stack.removeLast();
        tab.setText(root);
        breadcrumb.getChildren().clear();
        Schematic s = win.doc().project().circuit(root);
        Button top = crumb(root, 0);
        breadcrumb.getChildren().add(top);
        for (int i = 0; i < stack.size(); i++) {
            Part p = s == null ? null : s.part(stack.get(i));
            s = p == null ? null : win.doc().project().circuit(PartLibrary.CIRCUIT.value(p));
            Label sep = new Label("›");
            sep.getStyleClass().add("breadcrumb-separator");
            breadcrumb.getChildren().addAll(sep, crumb(stack.get(i) + " (" + (s == null ? "?" : s.name()) + ")", i + 1));
        }
        breadcrumb.setVisible(!stack.isEmpty());
        breadcrumb.setManaged(!stack.isEmpty());
        canvas.setAccessibleText("Circuit editor: " + circuitName());
        return true;
    }

    private Button crumb(String text, int depth) {
        Button b = new Button(text);
        b.getStyleClass().add("crumb");
        b.setDisable(depth == stack.size());
        b.setOnAction(e -> up(depth));
        b.setAccessibleHelp("Go to this level of the hierarchy");
        return b;
    }
}
