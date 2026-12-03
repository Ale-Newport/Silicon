package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.Schematic;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * The component palette: every registered part type grouped by category, plus the project's
 * subcircuits (sheets with input/output pins). Click an item then the sheet to place it, drag it
 * onto the sheet, or press Enter to drop it in the middle of the view.
 */
final class Palette extends VBox {
    static final String SUBCIRCUITS = "Subcircuits";

    /** Something that can be placed: a library type, or a subcircuit of the project. */
    record Item(String type, String circuit, String name, String category, String description) {
        private static final String PREFIX = "silicon-part:";

        String encode() { return PREFIX + type + ":" + (circuit == null ? "" : circuit); }

        static Item parse(String s) {
            if (s == null || !s.startsWith(PREFIX)) return null;
            String rest = s.substring(PREFIX.length());
            int colon = rest.indexOf(':');
            if (colon < 0) return null;
            String type = rest.substring(0, colon), circuit = rest.substring(colon + 1);
            return new Item(type, circuit.isEmpty() ? null : circuit, circuit.isEmpty() ? type : circuit, "", "");
        }

        Part create(String id, Point origin) {
            Part p = new Part(id, type, origin);
            if (circuit != null) p.set(PartLibrary.CIRCUIT.key(), circuit);
            return p;
        }

        /** Part position that puts the part's centre under {@code cursor}. */
        Point originFor(Point cursor, MainWindow win) {
            Part probe = create("probe", new Point(0, 0));
            Geometry.Box b = Geometry.localBox(probe, win.typeOf(probe));
            return new Point(cursor.x() - (int) Math.floor((b.x0() + b.x1()) / 2), cursor.y() - (int) Math.floor((b.y0() + b.y1()) / 2));
        }

        String idPrefix() { return prefixFor(type); }

        static String prefixFor(String type) {
            return switch (type) {
                case PartLibrary.SUB -> "u";
                case PartLibrary.PIN_IN -> "in";
                case PartLibrary.PIN_OUT -> "out";
                case PartLibrary.TUNNEL -> "t";
                case "SWITCH" -> "sw";
                case "BUTTON" -> "btn";
                case "CLOCK" -> "clk";
                case "CONST" -> "k";
                default -> {
                    String s = type.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
                    yield s.isEmpty() ? "p" : s.substring(0, Math.min(6, s.length()));
                }
            };
        }
    }

    private final MainWindow win;
    private final TextField search = new TextField();
    private final TreeView<Object> tree = new TreeView<>();

    Palette(MainWindow win) {
        this.win = win;
        getStyleClass().add("palette");
        Label title = new Label("Components");
        title.getStyleClass().add("panel-title");
        search.setPromptText("Search parts");
        search.setAccessibleText("Search components");
        search.textProperty().addListener((o, a, b) -> refresh());
        search.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.DOWN) {
                tree.requestFocus();
                if (tree.getSelectionModel().isEmpty()) selectFirstLeaf();
                e.consume();
            } else if (e.getCode() == KeyCode.ENTER) {
                selectFirstLeaf();
                Item item = selected();
                if (item != null) win.placeAtCenter(item);
                e.consume();
            }
        });
        tree.setShowRoot(false);
        tree.setAccessibleText("Component palette");
        tree.setCellFactory(t -> new Cell());
        tree.setOnKeyPressed(e -> {
            Item item = selected();
            if (e.getCode() == KeyCode.ENTER && item != null) {
                win.placeAtCenter(item);
                e.consume();
            }
        });
        VBox.setVgrow(tree, Priority.ALWAYS);
        getChildren().addAll(title, search, tree);
        refresh();
    }

    TextField searchField() { return search; }

    private Item selected() {
        TreeItem<Object> ti = tree.getSelectionModel().getSelectedItem();
        return ti != null && ti.getValue() instanceof Item i ? i : null;
    }

    private void selectFirstLeaf() {
        for (TreeItem<Object> cat : tree.getRoot().getChildren())
            if (!cat.getChildren().isEmpty()) {
                tree.getSelectionModel().select(cat.getChildren().getFirst());
                return;
            }
    }

    /** All placeable items: library types by category, then subcircuits of the project. */
    static Map<String, List<Item>> items(PartLibrary lib, Project project, String currentCircuit) {
        Map<String, List<Item>> out = new LinkedHashMap<>();
        for (PartType t : lib.all()) {
            if (t.id().equals(PartLibrary.SUB)) continue;
            out.computeIfAbsent(t.category(), k -> new java.util.ArrayList<>())
                    .add(new Item(t.id(), null, t.name(), t.category(), t.description()));
        }
        for (Schematic s : project.circuits().values()) {
            if (s.name().equals(currentCircuit)) continue;
            if (Project.ports(s, PartLibrary.PIN_IN).isEmpty() && Project.ports(s, PartLibrary.PIN_OUT).isEmpty()) continue;
            String desc = s.description().isEmpty() ? "Subcircuit " + s.name() : s.description();
            out.computeIfAbsent(SUBCIRCUITS, k -> new java.util.ArrayList<>()).add(new Item(PartLibrary.SUB, s.name(), s.name(), SUBCIRCUITS, desc));
        }
        return out;
    }

    /** Rebuilds the tree (after a search change, a new sheet, or switching sheets). */
    void refresh() {
        String q = search.getText() == null ? "" : search.getText().strip().toLowerCase(Locale.ROOT);
        TreeItem<Object> root = new TreeItem<>();
        EditorTab tab = win.activeTab();
        for (Map.Entry<String, List<Item>> e : items(win.library(), win.doc().project(), tab == null ? null : tab.circuitName()).entrySet()) {
            TreeItem<Object> cat = new TreeItem<>(e.getKey());
            for (Item i : e.getValue())
                if (q.isEmpty() || (i.name() + " " + i.type() + " " + i.category()).toLowerCase(Locale.ROOT).contains(q))
                    cat.getChildren().add(new TreeItem<>(i));
            if (cat.getChildren().isEmpty()) continue;
            cat.setExpanded(true);
            root.getChildren().add(cat);
        }
        tree.setRoot(root);
    }

    private final class Cell extends TreeCell<Object> {
        Cell() {
            setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && getItem() instanceof Item i) win.armPlacement(i);
            });
            setOnDragDetected(e -> {
                if (!(getItem() instanceof Item i)) return;
                ClipboardContent cc = new ClipboardContent();
                cc.putString(i.encode());
                startDragAndDrop(TransferMode.COPY).setContent(cc);
                e.consume();
            });
        }

        @Override
        protected void updateItem(Object item, boolean empty) {
            super.updateItem(item, empty);
            getStyleClass().remove("palette-category");
            if (empty || item == null) {
                setText(null);
                setTooltip(null);
                setAccessibleText(null);
            } else if (item instanceof Item i) {
                setText(i.name());
                Tooltip tip = new Tooltip(i.name() + "\n" + i.description() + "\nClick, then click the sheet to place. Or drag it there.");
                tip.setShowDelay(Duration.millis(400));
                tip.setWrapText(true);
                tip.setMaxWidth(320);
                setTooltip(tip);
                setAccessibleText(i.name() + ". " + i.description());
            } else {
                setText(item.toString());
                getStyleClass().add("palette-category");
                setTooltip(null);
                setAccessibleText(item + " category");
            }
        }
    }
}
