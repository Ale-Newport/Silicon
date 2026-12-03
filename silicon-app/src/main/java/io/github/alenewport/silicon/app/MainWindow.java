package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import io.github.alenewport.silicon.schematic.Schematic;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javafx.animation.AnimationTimer;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Separator;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Slider;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import javax.imageio.ImageIO;

/**
 * The application window: menus, toolbar, palette, editor tabs, inspector, tool tabs and status bar.
 * It owns the open {@link Document} and the {@link SimEngine}, and routes every edit through
 * {@link #commit()} so undo, autosave and re-elaboration stay in step.
 *
 * <p>More tool tabs (code editor, CPU debugger...) plug in with {@link #addTool}.
 */
final class MainWindow {
    static final Duration AUTOSAVE_EVERY = Duration.seconds(30);

    private final Stage stage;
    private final Settings settings;
    private final Recovery recovery;
    private final SimEngine engine = new SimEngine();
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "silicon-autosave");
        t.setDaemon(true);
        return t;
    });
    private final PartLibrary library = PartLibrary.standard();
    private Document doc = Document.blank();
    private boolean dark;

    private final BorderPane root = new BorderPane();
    private final StackPane center = new StackPane();
    private final TabPane editors = new TabPane();
    private final Tab plusTab = new Tab("+");
    private final TabPane tools = new TabPane();
    private final Pages pages = new Pages(this, root, center); // the Computer tab and other full-size pages
    private final Palette palette;
    private final Inspector inspector;
    private final DiagnosticsView diagnostics;
    private final TimingDiagram timing;
    private final WelcomePage welcome;
    private final SplitPane workspace;
    private final Tab diagnosticsTab;
    private final MenuBar menuBar = new MenuBar();
    private final Menu recentMenu = new Menu("Open Recent");
    private final CheckMenuItem autoRouteItem = new CheckMenuItem("Auto-route Wires");
    private final ToggleButton runButton = new ToggleButton("Run");
    private final Slider speed = new Slider(0, 5, 0);
    private final Label speedLabel = new Label();
    private final Label stateLabel = new Label(), timeLabel = new Label(), rateLabel = new Label(), zoomLabel = new Label(), message = new Label();
    private final AnimationTimer timer;
    private final Timeline autosave;
    private SimEngine.Frame lastFrame;
    private String lastAutosaved;
    private String lastError;
    private String clipboardFallback;
    private Tab previousEditorTab;

    MainWindow(Stage stage, Settings settings) {
        this.stage = stage;
        this.settings = settings;
        this.recovery = new Recovery(settings.dataDir());
        palette = new Palette(this);
        inspector = new Inspector(this);
        diagnostics = new DiagnosticsView(this);
        timing = new TimingDiagram(this);
        welcome = new WelcomePage(this);

        editors.getStyleClass().add("editor-tabs");
        editors.setTabClosingPolicy(TabPane.TabClosingPolicy.ALL_TABS);
        plusTab.setClosable(false);
        plusTab.setTooltip(new Tooltip("Add a sheet or open an existing one"));
        editors.getTabs().add(plusTab);
        editors.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> editorTabChanged(a, b));

        diagnosticsTab = addTool("Diagnostics", diagnostics);
        addTool("Timing Diagram", timing);
        tools.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);

        SplitPane middle = new SplitPane(editors, tools);
        middle.setOrientation(Orientation.VERTICAL);
        middle.setDividerPositions(0.72);
        palette.setMinWidth(150);
        inspector.setMinWidth(200);
        workspace = new SplitPane(palette, middle, inspector);
        workspace.setDividerPositions(0.15, 0.8);
        SplitPane.setResizableWithParent(palette, false);
        SplitPane.setResizableWithParent(inspector, false);
        center.getChildren().addAll(workspace, welcome);

        buildMenus();
        root.setTop(new VBox(menuBar, buildToolBar()));
        root.setCenter(center);
        root.setBottom(buildStatusBar());

        Scene scene = new Scene(root, 1280, 800);
        scene.getStylesheets().add(MainWindow.class.getResource("silicon.css").toExternalForm());
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.Y, KeyCombination.SHORTCUT_DOWN), this::redo);
        stage.setScene(scene);
        stage.setMinWidth(800);
        stage.setMinHeight(500);
        stage.setOnCloseRequest(e -> {
            if (!confirmDiscard()) e.consume();
            else dispose();
        });
        String theme = settings.theme();
        applyTheme(theme != null ? theme.equals("dark") : Platform.getPreferences().getColorScheme() == javafx.application.ColorScheme.DARK);

        timer = new AnimationTimer() {
            @Override
            public void handle(long now) { pulse(); }
        };
        autosave = new Timeline(new KeyFrame(AUTOSAVE_EVERY, e -> autosaveNow()));
        autosave.setCycleCount(Timeline.INDEFINITE);
        setDocument(doc);
        showWelcome(true);
        updateSpeed();
    }

    void show() {
        stage.show();
        timer.start();
        autosave.play();
    }

    /** Stops timers and threads, and removes this session's autosave (the user chose to close). */
    void dispose() {
        timer.stop();
        autosave.stop();
        engine.close();
        pages.dispose();
        io.execute(() -> {
            try {
                recovery.clear();
            } catch (IOException e) {
                // Nothing to recover from a clean exit; a stale file is merely offered again.
            }
        });
        io.shutdown();
    }

    // ---- accessors used by the parts of the window --------------------------------------------

    Stage stage() { return stage; }
    Settings settings() { return settings; }
    Document doc() { return doc; }
    SimEngine engine() { return engine; }
    PartLibrary library() { return library; }
    Colors colors() { return dark ? Colors.DARK : Colors.LIGHT; }
    Palette palette() { return palette; }
    TimingDiagram timing() { return timing; }
    ToggleButton runButton() { return runButton; }
    boolean autoRoute() { return autoRouteItem.isSelected(); }
    boolean isDark() { return dark; }
    String lastError() { return lastError; }
    boolean welcomeVisible() { return welcome.isVisible(); }
    Pages pages() { return pages; }

    PartType typeOf(Part p) { return doc.project().typeOf(p, library); }

    EditorTab activeTab() {
        Tab t = editors.getSelectionModel().getSelectedItem();
        return t != null && t.getUserData() instanceof EditorTab e ? e : null;
    }

    List<EditorTab> editorTabs() {
        List<EditorTab> out = new ArrayList<>();
        for (Tab t : editors.getTabs()) if (t.getUserData() instanceof EditorTab e) out.add(e);
        return out;
    }

    /** Adds a tool tab to the bottom area (and a View menu entry for it). */
    Tab addTool(String title, Node content) {
        Tab t = new Tab(title, content);
        t.setClosable(false);
        tools.getTabs().add(t);
        return t;
    }

    void showTool(String title) {
        for (Tab t : tools.getTabs()) if (t.getText().startsWith(title)) tools.getSelectionModel().select(t);
    }

    void status(String text) { message.setText(text); }

    String statusText() { return message.getText(); }

    // ---- document lifecycle ------------------------------------------------------------------

    private void setDocument(Document d) {
        doc = d;
        lastAutosaved = null;
        previousEditorTab = null;
        editors.getTabs().removeIf(t -> t != plusTab);
        String main = d.project().mainCircuit();
        if (main != null) openSheet(main);
        afterChange();
        EditorTab t = activeTab();
        if (t != null) Platform.runLater(t.canvas::fit);
    }

    void newProject() {
        if (!confirmDiscard()) return;
        setDocument(Document.blank());
        clearRecoveryFile();
        showWelcome(false);
        status("New project. Pick a part in the palette to start.");
    }

    void open() {
        if (!confirmDiscard()) return;
        FileChooser fc = chooser("Open Project");
        java.io.File f = fc.showOpenDialog(stage);
        if (f != null) load(f.toPath());
    }

    /** Opens a file after asking about unsaved changes. */
    void openFile(Path file) {
        if (confirmDiscard()) load(file);
    }

    /** Loads a file without asking (the caller already did). Returns false and explains on failure. */
    boolean load(Path file) {
        try {
            Project p = ProjectIO.load(file);
            Document d = new Document(p, file);
            setDocument(d);
            settings.addRecent(file);
            clearRecoveryFile();
            refreshRecent();
            showWelcome(false);
            status("Opened " + file.getFileName());
            return true;
        } catch (NoSuchFileException e) {
            settings.removeRecent(file);
            refreshRecent();
            showError("Could not open project", file + " no longer exists.");
        } catch (IOException e) {
            showError("Could not open project", e.getMessage());
        }
        return false;
    }

    void openExample(Examples.Example ex) {
        if (!confirmDiscard()) return;
        try {
            setDocument(new Document(ex.load(), null));
            showWelcome(false);
            status("Opened example \"" + ex.title() + "\". Press Run, then click the switches.");
        } catch (IOException | IllegalArgumentException e) {
            showError("Could not open example", e.getMessage());
        }
    }

    boolean save() {
        if (doc.file() == null) return saveAs();
        return saveTo(doc.file());
    }

    boolean saveAs() {
        FileChooser fc = chooser("Save Project As");
        fc.setInitialFileName((doc.file() == null ? doc.project().name() : doc.file().getFileName().toString().replaceAll("\\.silicon$", "")) + ".silicon");
        java.io.File f = fc.showSaveDialog(stage);
        if (f == null) return false;
        Path p = f.toPath();
        if (!p.getFileName().toString().endsWith(".silicon")) p = p.resolveSibling(p.getFileName() + ".silicon");
        return saveTo(p);
    }

    boolean saveTo(Path file) {
        try {
            ProjectIO.save(doc.project(), file);
            doc.markSaved(file);
            settings.addRecent(file);
            refreshRecent();
            clearRecoveryFile();
            updateTitle();
            status("Saved " + file.getFileName());
            return true;
        } catch (IOException e) {
            showError("Could not save project", file + ": " + e.getMessage());
            return false;
        }
    }

    void exportPng() {
        EditorTab t = activeTab();
        if (t == null) return;
        FileChooser fc = new FileChooser();
        fc.setTitle("Export Sheet as PNG");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("PNG image", "*.png"));
        fc.setInitialFileName(t.circuitName() + ".png");
        java.io.File f = fc.showSaveDialog(stage);
        if (f != null) exportPng(t, f.toPath());
    }

    boolean exportPng(EditorTab t, Path file) {
        try {
            var image = t.canvas.snapshotSheet(CircuitCanvas.BASE * 2);
            if (!ImageIO.write(SwingFXUtils.fromFXImage(image, null), "png", file.toFile())) throw new IOException("no PNG writer available");
            status("Exported " + file.getFileName());
            return true;
        } catch (IOException | RuntimeException e) {
            showError("Could not export image", file + ": " + e.getMessage());
            return false;
        }
    }

    private FileChooser chooser(String title) {
        FileChooser fc = new FileChooser();
        fc.setTitle(title);
        fc.getExtensionFilters().addAll(new FileChooser.ExtensionFilter("Silicon projects", "*.silicon"),
                new FileChooser.ExtensionFilter("All files", "*.*"));
        if (doc.file() != null && doc.file().toAbsolutePath().getParent() != null) fc.setInitialDirectory(doc.file().toAbsolutePath().getParent().toFile());
        return fc;
    }

    /** Asks before throwing away unsaved changes. Returns true when it is fine to continue. */
    boolean confirmDiscard() {
        if (!doc.isDirty()) return true;
        ButtonType saveB = new ButtonType("Save", ButtonBar.ButtonData.YES);
        ButtonType discard = new ButtonType("Don't Save", ButtonBar.ButtonData.NO);
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, "Your changes will be lost if you don't save them.", saveB, discard, ButtonType.CANCEL);
        a.initOwner(stage);
        a.setTitle("Unsaved changes");
        a.setHeaderText("Save changes to " + doc.title().replaceFirst("^\\*", "") + "?");
        Optional<ButtonType> r = a.showAndWait();
        if (r.isEmpty() || r.get() == ButtonType.CANCEL) return false;
        if (r.get() == saveB) return save();
        return true;
    }

    private void showError(String header, String text) {
        lastError = header + ": " + text;
        Alert a = new Alert(Alert.AlertType.ERROR, text, ButtonType.OK);
        a.initOwner(stage);
        a.setTitle("Silicon");
        a.setHeaderText(header);
        a.show();
        status(lastError);
    }

    private void updateTitle() {
        stage.setTitle(doc.title() + " - Silicon");
    }

    void showWelcome(boolean on) {
        if (on) welcome.refresh();
        if (on) pages.showMain();
        welcome.setVisible(on);
        workspace.setVisible(!on);
        if (!on) {
            EditorTab t = activeTab();
            if (t != null) Platform.runLater(t.canvas::requestFocus);
        }
    }

    private void refreshRecent() {
        recentMenu.getItems().clear();
        for (Path p : settings.existingRecentFiles()) {
            MenuItem m = new MenuItem(p.getFileName() + "  (" + p.getParent() + ")");
            m.setMnemonicParsing(false);
            m.setOnAction(e -> openFile(p));
            recentMenu.getItems().add(m);
        }
        recentMenu.setDisable(recentMenu.getItems().isEmpty());
        welcome.refresh();
    }

    // ---- autosave and recovery -------------------------------------------------------------

    /** Writes the autosave copy if there are unsaved changes since the last one. */
    void autosaveNow() {
        if (!doc.isDirty() || doc.json().equals(lastAutosaved)) return;
        String json = doc.json();
        Path original = doc.file();
        lastAutosaved = json;
        io.execute(() -> {
            try {
                recovery.write(json, original);
            } catch (IOException e) {
                Platform.runLater(() -> status("Autosave failed: " + e.getMessage()));
            }
        });
    }

    /** Waits for pending autosave writes (tests). */
    void flushAutosave() throws Exception {
        io.submit(() -> { }).get();
    }

    Recovery recovery() { return recovery; }

    private void clearRecoveryFile() {
        lastAutosaved = null;
        io.execute(() -> {
            try {
                recovery.clear();
            } catch (IOException e) {
                Platform.runLater(() -> status("Could not remove autosave: " + e.getMessage()));
            }
        });
    }

    /** After an unclean exit, offers to restore the newest autosaved work. */
    void offerRecovery() {
        List<Recovery.Candidate> found;
        try {
            found = recovery.orphans();
        } catch (IOException e) {
            return;
        }
        if (found.isEmpty()) return;
        Recovery.Candidate c = found.getFirst();
        ButtonType restore = new ButtonType("Recover", ButtonBar.ButtonData.YES);
        ButtonType discard = new ButtonType("Discard", ButtonBar.ButtonData.NO);
        ButtonType later = new ButtonType("Decide Later", ButtonBar.ButtonData.CANCEL_CLOSE);
        String when = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(c.saved().toInstant().atZone(ZoneId.systemDefault()));
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, "Silicon did not shut down cleanly. Unsaved work on "
                + (c.original() == null ? "an untitled project" : c.original().getFileName().toString()) + " was autosaved at " + when + ".",
                restore, discard, later);
        a.initOwner(stage);
        a.setTitle("Recover unsaved work");
        a.setHeaderText("Recover unsaved work?");
        Optional<ButtonType> r = a.showAndWait();
        try {
            if (r.isPresent() && r.get() == restore) {
                Document d = new Document(c.load(), c.original());
                d.markRecovered();
                setDocument(d);
                showWelcome(false);
                c.discard();
                autosaveNow();
                status("Recovered unsaved work. Save it to keep it.");
            } else if (r.isPresent() && r.get() == discard) c.discard();
        } catch (IOException | IllegalArgumentException e) {
            showError("Could not recover", e.getMessage());
        }
    }

    // ---- editing -------------------------------------------------------------------------------

    /** Records an in-place edit (undo point, re-elaboration, refresh). */
    void commit() {
        if (doc.commit()) afterChange();
        else {
            EditorTab t = activeTab();
            if (t != null) t.canvas.modelChanged();
        }
    }

    /** After undo, redo or a cancelled drag replaced the project object. */
    void modelReverted() {
        for (EditorTab t : editorTabs()) if (!t.refresh()) editors.getTabs().remove(t.tab);
        afterChange();
    }

    private void afterChange() {
        EditorTab t = activeTab();
        engine.load(doc.json(), t == null ? doc.project().mainCircuit() : t.root(), doc.version());
        for (EditorTab e : editorTabs()) {
            e.refresh();
            e.canvas.modelChanged();
        }
        updateTitle();
        palette.refresh();
        if (inspector.getScene() == null || !isInside(stage.getScene().getFocusOwner(), inspector)) inspector.show(t);
    }

    private static boolean isInside(Node n, Node parent) {
        for (; n != null; n = n.getParent()) if (n == parent) return true;
        return false;
    }

    void undo() {
        if (textFocus() instanceof TextInputControl tc) {
            tc.undo();
            return;
        }
        if (doc.undo()) {
            modelReverted();
            status("Undo");
        }
    }

    void redo() {
        if (textFocus() instanceof TextInputControl tc) {
            tc.redo();
            return;
        }
        if (doc.redo()) {
            modelReverted();
            status("Redo");
        }
    }

    /** The focused text field, if any: single-key shortcuts must not steal its typing. */
    private Node textFocus() {
        Node f = stage.getScene() == null ? null : stage.getScene().getFocusOwner();
        return f instanceof TextInputControl ? f : null;
    }

    private void onCanvas(java.util.function.Consumer<CircuitCanvas> action) {
        EditorTab t = activeTab();
        if (t != null && textFocus() == null && !welcome.isVisible() && pages.showingMain()) action.accept(t.canvas);
    }

    void copy() {
        if (textFocus() instanceof TextInputControl tc) {
            tc.copy();
            return;
        }
        EditorTab t = activeTab();
        String json = t == null ? null : t.canvas.copySelection();
        if (json == null) return;
        clipboardFallback = json;
        ClipboardContent cc = new ClipboardContent();
        cc.putString(json);
        Clipboard.getSystemClipboard().setContent(cc);
        status("Copied " + (t.canvas.selParts.size() + t.canvas.selWires.size() + t.canvas.selNotes.size()) + " items");
    }

    void cut() {
        if (textFocus() instanceof TextInputControl tc) {
            tc.cut();
            return;
        }
        copy();
        onCanvas(CircuitCanvas::deleteSelection);
    }

    void paste() {
        if (textFocus() instanceof TextInputControl tc) {
            tc.paste();
            return;
        }
        EditorTab t = activeTab();
        if (t == null) return;
        String json = Clipboard.getSystemClipboard().hasString() ? Clipboard.getSystemClipboard().getString() : clipboardFallback;
        if (!t.canvas.paste(json) && !t.canvas.paste(clipboardFallback)) status("The clipboard does not contain circuit parts.");
    }

    void selectAll() {
        if (textFocus() instanceof TextInputControl tc) {
            tc.selectAll();
            return;
        }
        onCanvas(CircuitCanvas::selectAll);
    }

    void armPlacement(Palette.Item item) {
        EditorTab t = activeTab();
        if (t == null) return;
        showWelcome(false);
        t.canvas.armPlacement(item);
    }

    void placeAtCenter(Palette.Item item) {
        EditorTab t = activeTab();
        if (t == null) return;
        showWelcome(false);
        t.canvas.placeAtCenter(item);
    }

    void selectionChanged(EditorTab t) {
        if (t == activeTab()) inspector.show(t);
    }

    void zoomChanged(CircuitCanvas c) {
        zoomLabel.setText(Math.round(c.scale() / CircuitCanvas.BASE * 100) + "%");
    }

    void focusInspector() { inspector.focusFirstField(); }

    void addNote(EditorTab t, Point at) {
        TextInputDialog d = new TextInputDialog();
        d.initOwner(stage);
        d.setTitle("Add Note");
        d.setHeaderText("Text for the note");
        d.showAndWait().filter(s -> !s.isBlank()).ifPresent(text -> {
            t.schematic().notes().add(new Schematic.Note(at, text));
            commit();
        });
    }

    void editNote(EditorTab t, int index) {
        Schematic.Note n = t.schematic().notes().get(index);
        TextInputDialog d = new TextInputDialog(n.text());
        d.initOwner(stage);
        d.setTitle("Edit Note");
        d.setHeaderText("Text for the note");
        d.showAndWait().filter(s -> !s.isBlank()).ifPresent(text -> {
            t.schematic().notes().set(index, new Schematic.Note(n.at(), text));
            commit();
        });
    }

    // ---- sheets --------------------------------------------------------------------------------

    /** Opens (or focuses) a tab for sheet {@code name}. */
    EditorTab openSheet(String name) {
        for (EditorTab t : editorTabs())
            if (t.root().equals(name)) {
                editors.getSelectionModel().select(t.tab);
                return t;
            }
        EditorTab t = new EditorTab(this, name);
        t.tab.setOnClosed(e -> {
            if (editorTabs().isEmpty() && doc.project().mainCircuit() != null) openSheet(doc.project().mainCircuit());
        });
        editors.getTabs().add(editors.getTabs().size() - 1, t.tab);
        editors.getSelectionModel().select(t.tab);
        return t;
    }

    void addSheet() {
        TextInputDialog d = new TextInputDialog(uniqueSheetName("sheet"));
        d.initOwner(stage);
        d.setTitle("Add Sheet");
        d.setHeaderText("Name of the new sheet\nAdd input and output pins to use it as a subcircuit on other sheets.");
        d.showAndWait().ifPresent(name -> {
            String err = addSheet(name);
            if (err != null) showError("Could not add sheet", err);
        });
    }

    /** Adds and opens a new empty sheet; returns an error message or null. */
    String addSheet(String name) {
        String err = checkSheetName(name, null);
        if (err != null) return err;
        doc.project().addCircuit(new Schematic(name.strip()));
        commit();
        openSheet(name.strip());
        showWelcome(false);
        return null;
    }

    private String uniqueSheetName(String base) {
        for (int i = 1; ; i++) if (doc.project().circuit(base + i) == null) return base + i;
    }

    private String checkSheetName(String name, Schematic self) {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty()) return "A sheet needs a name.";
        if (n.length() > 100) return "Sheet names are limited to 100 characters.";
        Schematic other = doc.project().circuit(n);
        if (other != null && other != self) return "There is already a sheet called \"" + n + "\".";
        return null;
    }

    /** Renames a sheet and every subcircuit reference to it. Returns an error message or null. */
    String renameSheet(Schematic s, String name) {
        String err = checkSheetName(name, s);
        if (err != null) return err;
        String old = s.name(), n = name.strip();
        if (old.equals(n)) return null;
        Project p = doc.project();
        boolean wasMain = old.equals(p.mainCircuit());
        Map<String, Schematic> order = new LinkedHashMap<>();
        for (Map.Entry<String, Schematic> e : p.circuits().entrySet()) order.put(e.getKey().equals(old) ? n : e.getKey(), e.getValue());
        s.rename(n);
        p.circuits().clear();
        p.circuits().putAll(order);
        if (wasMain) p.setMainCircuit(n);
        for (Schematic sheet : p.circuits().values())
            for (Part part : sheet.parts())
                if (PartLibrary.SUB.equals(part.type()) && old.equals(part.get(PartLibrary.CIRCUIT.key()))) part.set(PartLibrary.CIRCUIT.key(), n);
        for (EditorTab t : editorTabs()) if (t.root().equals(old)) t.renameRoot(n);
        commit();
        return null;
    }

    void deleteSheet(Schematic s) {
        Project p = doc.project();
        if (p.circuits().size() < 2) return;
        long uses = p.circuits().values().stream().flatMap(c -> c.parts().stream())
                .filter(x -> PartLibrary.SUB.equals(x.type()) && s.name().equals(x.get(PartLibrary.CIRCUIT.key()))).count();
        Alert a = new Alert(Alert.AlertType.CONFIRMATION, uses == 0 ? "You can undo this." : "It is used " + uses
                + " times as a subcircuit; those parts will become invalid. You can undo this.", ButtonType.OK, ButtonType.CANCEL);
        a.initOwner(stage);
        a.setHeaderText("Delete sheet \"" + s.name() + "\"?");
        if (a.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        p.circuits().remove(s.name());
        if (s.name().equals(p.mainCircuit())) p.setMainCircuit(p.circuits().keySet().iterator().next());
        commit();
        modelReverted();
        if (editorTabs().isEmpty()) openSheet(p.mainCircuit());
    }

    private void showSheetMenu() {
        ContextMenu menu = new ContextMenu();
        MenuItem add = new MenuItem("New Sheet...");
        add.setOnAction(e -> addSheet());
        menu.getItems().addAll(add, new SeparatorMenuItem());
        for (String name : doc.project().circuits().keySet()) {
            MenuItem m = new MenuItem("Open \"" + name + "\"");
            m.setMnemonicParsing(false);
            m.setOnAction(e -> openSheet(name));
            menu.getItems().add(m);
        }
        Node header = editors.lookup(".tab-header-area");
        menu.show(header == null ? editors : header, javafx.geometry.Side.BOTTOM, 0, 0);
    }

    private void editorTabChanged(Tab old, Tab now) {
        if (now == plusTab) {
            Platform.runLater(() -> {
                Tab back = old != null && old != plusTab && editors.getTabs().contains(old) ? old : previousEditorTab;
                if (back != null && editors.getTabs().contains(back)) editors.getSelectionModel().select(back);
                showSheetMenu();
            });
            return;
        }
        previousEditorTab = now;
        EditorTab t = activeTab();
        if (t == null) return;
        engine.load(doc.json(), t.root(), doc.version());
        palette.refresh();
        inspector.show(t);
        t.canvas.modelChanged();
        zoomChanged(t.canvas);
    }

    // ---- diagnostics -------------------------------------------------------------------------

    private List<SimEngine.Problem> problemsFor(EditorTab t) {
        SimEngine.Frame f = lastFrame;
        if (f == null || !t.root().equals(f.root()) || f.version() != doc.version()) return List.of();
        String path = t.path();
        return f.diagnostics().stream().filter(p -> p.partId() != null && p.path().equals(path)).toList();
    }

    Set<String> problemParts(EditorTab t) {
        Set<String> out = new HashSet<>();
        for (SimEngine.Problem p : problemsFor(t)) out.add(p.partId());
        return out;
    }

    Set<String> errorParts(EditorTab t) {
        Set<String> out = new HashSet<>();
        for (SimEngine.Problem p : problemsFor(t)) if (p.error()) out.add(p.partId());
        return out;
    }

    /** Opens the sheet instance of a diagnostic and selects the part. */
    void showProblem(SimEngine.Problem p) {
        EditorTab t = activeTab();
        if (t == null || p.partId() == null) return;
        if (!t.path().equals(p.path()) && !t.navigate(p.path())) return;
        Part part = t.schematic().part(p.partId());
        if (part == null) return;
        t.canvas.select(part.id());
        t.canvas.centerOn(part.position());
        t.canvas.requestFocus();
    }

    // ---- simulation ----------------------------------------------------------------------------

    void toggleRun() {
        SimEngine.Frame f = engine.frame();
        if (f.error() != null && !f.running()) {
            status("The simulation stopped with an error; press Reset to start again.");
            showTool("Diagnostics");
        }
        engine.setRunning(!f.running());
    }

    void stepClock() {
        if (!engine.frame().hasClock()) status("No clock in this circuit: advanced one time unit.");
        engine.stepClock();
    }

    void resetSimulation() {
        engine.reset();
        status("Simulation reset to time 0.");
    }

    void watchSelection() {
        EditorTab t = activeTab();
        if (t == null) return;
        List<Recorder.Watch> ws = t.canvas.selectionWatches();
        if (ws.isEmpty()) {
            status("Select wires or parts first, then choose Watch Selection.");
            return;
        }
        for (Recorder.Watch w : ws) engine.watch(w.label(), w.path(), w.at());
        showTool("Timing Diagram");
        status("Watching " + ws.size() + " signal" + (ws.size() == 1 ? "" : "s") + " in the timing diagram.");
    }

    private void updateSpeed() {
        long units = Math.round(Math.pow(10, speed.getValue()));
        engine.setSpeed(units);
        speedLabel.setText(units + (units == 1 ? " unit/frame" : " units/frame"));
    }

    void setSpeedExponent(double e) { speed.setValue(e); }

    /** One animation pulse: repaint the active editor and refresh the status from the latest frame. */
    private void pulse() {
        SimEngine.Frame f = engine.frame();
        EditorTab t = activeTab();
        if (f != lastFrame) {
            lastFrame = f;
            runButton.setSelected(f.running());
            runButton.setText(f.running() ? "Pause" : "Run");
            stateLabel.setText(f.error() != null ? "Stopped (error)" : f.running() ? "Running" : "Paused");
            stateLabel.getStyleClass().setAll("label", f.error() != null ? "state-error" : f.running() ? "state-running" : "state-paused");
            timeLabel.setText("t = " + f.time());
            rateLabel.setText(formatRate(f.eventsPerSecond()) + " events/s");
            int n = diagnostics.update(f);
            diagnosticsTab.setText(n == 0 ? "Diagnostics" : "Diagnostics (" + n + ")");
        }
        if (t != null && !welcome.isVisible()) t.canvas.pulse(f);
        if (timing.getScene() != null) timing.pulse(f);
    }

    private static String formatRate(double r) {
        if (r >= 1e6) return String.format("%.1fM", r / 1e6);
        if (r >= 1e3) return String.format("%.1fk", r / 1e3);
        return String.valueOf(Math.round(r));
    }

    // ---- theme -------------------------------------------------------------------------------

    void applyTheme(boolean darkTheme) {
        dark = darkTheme;
        if (darkTheme) {
            if (!root.getStyleClass().contains("dark")) root.getStyleClass().add("dark");
        } else root.getStyleClass().remove("dark");
        for (EditorTab t : editorTabs()) t.canvas.markDirty();
    }

    // ---- menus and toolbar ---------------------------------------------------------------------

    private static MenuItem item(String text, KeyCombination key, Runnable action) {
        MenuItem m = new MenuItem(text);
        if (key != null) m.setAccelerator(key);
        m.setOnAction(e -> action.run());
        return m;
    }

    private static KeyCombination sc(KeyCode code, KeyCombination.Modifier... extra) {
        KeyCombination.Modifier[] mods = new KeyCombination.Modifier[extra.length + 1];
        mods[0] = KeyCombination.SHORTCUT_DOWN;
        System.arraycopy(extra, 0, mods, 1, extra.length);
        return new KeyCodeCombination(code, mods);
    }

    private void buildMenus() {
        Menu examples = new Menu("Open Example");
        for (Examples.Example ex : Examples.all()) examples.getItems().add(item(ex.title(), null, () -> openExample(ex)));
        Menu file = new Menu("File", null,
                item("New Project", sc(KeyCode.N), this::newProject),
                item("Open...", sc(KeyCode.O), this::open),
                recentMenu, examples, new SeparatorMenuItem(),
                item("Save", sc(KeyCode.S), this::save),
                item("Save As...", sc(KeyCode.S, KeyCombination.SHIFT_DOWN), this::saveAs),
                item("Export Sheet as PNG...", sc(KeyCode.E, KeyCombination.SHIFT_DOWN), this::exportPng),
                new SeparatorMenuItem(),
                item("Welcome Screen", null, () -> showWelcome(true)),
                item("Quit", sc(KeyCode.Q), this::quit));
        refreshRecent();

        autoRouteItem.setOnAction(e -> status(autoRouteItem.isSelected() ? "New wires are routed around parts (hold Alt for the opposite)." : "New wires are L-shaped (hold Alt to route around parts)."));
        Menu edit = new Menu("Edit", null,
                item("Undo", sc(KeyCode.Z), this::undo),
                item("Redo", sc(KeyCode.Z, KeyCombination.SHIFT_DOWN), this::redo),
                new SeparatorMenuItem(),
                item("Cut", sc(KeyCode.X), this::cut),
                item("Copy", sc(KeyCode.C), this::copy),
                item("Paste", sc(KeyCode.V), this::paste),
                item("Duplicate", sc(KeyCode.D), () -> onCanvas(CircuitCanvas::duplicate)),
                item("Delete", new KeyCodeCombination(KeyCode.DELETE), () -> onCanvas(CircuitCanvas::deleteSelection)),
                item("Select All", sc(KeyCode.A), this::selectAll),
                new SeparatorMenuItem(),
                item("Rotate", new KeyCodeCombination(KeyCode.R), () -> onCanvas(CircuitCanvas::rotateSelection)),
                item("Mirror", new KeyCodeCombination(KeyCode.M), () -> onCanvas(CircuitCanvas::mirrorSelection)),
                item("Add Note...", sc(KeyCode.N, KeyCombination.SHIFT_DOWN), () -> { EditorTab t = activeTab(); if (t != null) addNote(t, t.canvas.sheet() == null ? new Point(0, 0) : centerOf(t)); }),
                item("Add Sheet...", sc(KeyCode.T, KeyCombination.SHIFT_DOWN), this::addSheet),
                new SeparatorMenuItem(), autoRouteItem);

        CheckMenuItem darkItem = new CheckMenuItem("Dark Theme");
        darkItem.setSelected(dark);
        darkItem.setAccelerator(sc(KeyCode.D, KeyCombination.SHIFT_DOWN));
        darkItem.setOnAction(e -> {
            applyTheme(darkItem.isSelected());
            settings.setTheme(darkItem.isSelected() ? "dark" : "light");
        });
        stage.sceneProperty().addListener((o, a, b) -> darkItem.setSelected(dark));
        root.getStyleClass().addListener((javafx.collections.ListChangeListener<String>) ch -> darkItem.setSelected(dark));
        Menu view = new Menu("View", null,
                item("Zoom In", sc(KeyCode.EQUALS), () -> onCanvasAny(c -> c.zoom(1.25))),
                item("Zoom Out", sc(KeyCode.MINUS), () -> onCanvasAny(c -> c.zoom(0.8))),
                item("Actual Size", sc(KeyCode.DIGIT0), () -> onCanvasAny(CircuitCanvas::resetZoom)),
                item("Fit to Window", sc(KeyCode.DIGIT9), () -> onCanvasAny(CircuitCanvas::fit)),
                new SeparatorMenuItem(),
                item("Show Diagnostics", sc(KeyCode.DIGIT1), () -> showTool("Diagnostics")),
                item("Show Timing Diagram", sc(KeyCode.DIGIT2), () -> showTool("Timing Diagram")),
                new SeparatorMenuItem(), darkItem);

        Menu sim = new Menu("Simulate", null,
                item("Run / Pause", sc(KeyCode.R), this::toggleRun),
                item("Step to Next Event", sc(KeyCode.T), engine::step),
                item("Step One Clock Period", sc(KeyCode.K), this::stepClock),
                item("Reset", sc(KeyCode.R, KeyCombination.SHIFT_DOWN), this::resetSimulation),
                new SeparatorMenuItem(),
                item("Watch Selection in Timing Diagram", sc(KeyCode.W, KeyCombination.SHIFT_DOWN), this::watchSelection));

        Menu help = new Menu("Help", null,
                item("Getting Started", new KeyCodeCombination(KeyCode.F1), this::showGettingStarted),
                item("Keyboard Shortcuts", sc(KeyCode.SLASH), this::showShortcuts),
                item("About Silicon", null, this::showAbout));
        menuBar.getMenus().addAll(file, edit, view, sim, help);
        menuBar.getMenus().add(menuBar.getMenus().size() - 1, pages.menu());
        menuBar.setUseSystemMenuBar(System.getProperty("os.name", "").toLowerCase().contains("mac") && !Boolean.getBoolean("silicon.inWindowMenu"));
    }

    private Point centerOf(EditorTab t) {
        javafx.geometry.Point2D p = t.canvas.toWorld(t.canvas.getWidth() / 2, t.canvas.getHeight() / 2);
        return Geometry.snap(p.getX(), p.getY());
    }

    private void onCanvasAny(java.util.function.Consumer<CircuitCanvas> action) {
        EditorTab t = activeTab();
        if (t != null) action.accept(t.canvas);
    }

    void quit() {
        if (!confirmDiscard()) return;
        dispose();
        stage.close();
        Platform.exit();
    }

    private static Button tool(String text, String help, Runnable action) {
        Button b = new Button(text);
        b.setTooltip(new Tooltip(help));
        b.setAccessibleText(text);
        b.setAccessibleHelp(help);
        b.setOnAction(e -> action.run());
        return b;
    }

    private ToolBar buildToolBar() {
        String mod = System.getProperty("os.name", "").toLowerCase().contains("mac") ? "Cmd" : "Ctrl";
        runButton.setTooltip(new Tooltip("Run or pause the simulation (" + mod + "+R)"));
        runButton.setAccessibleText("Run or pause simulation");
        runButton.getStyleClass().add("run-button");
        runButton.setOnAction(e -> {
            runButton.setSelected(engine.frame().running());
            toggleRun();
        });
        speed.setPrefWidth(110);
        speed.setAccessibleText("Simulation speed");
        speed.setTooltip(new Tooltip("Simulation time advanced per frame (logarithmic)"));
        speed.valueProperty().addListener((o, a, b) -> updateSpeed());
        speedLabel.setMinWidth(90);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        ToolBar bar = new ToolBar(
                tool("New", "New project (" + mod + "+N)", this::newProject),
                tool("Open", "Open a project (" + mod + "+O)", this::open),
                tool("Save", "Save the project (" + mod + "+S)", this::save),
                new Separator(),
                tool("Undo", "Undo (" + mod + "+Z)", this::undo),
                tool("Redo", "Redo (" + mod + "+Shift+Z)", this::redo),
                new Separator(),
                tool("Rotate", "Rotate the selection (R)", () -> onCanvas(CircuitCanvas::rotateSelection)),
                tool("Delete", "Delete the selection (Delete)", () -> onCanvas(CircuitCanvas::deleteSelection)),
                tool("Watch", "Watch the selection in the timing diagram (" + mod + "+Shift+W)", this::watchSelection),
                new Separator(),
                runButton,
                tool("Step", "Process the next event time (" + mod + "+T)", engine::step),
                tool("Clock", "Advance one clock period (" + mod + "+K)", this::stepClock),
                tool("Reset", "Reset the simulation to time 0 (" + mod + "+Shift+R)", this::resetSimulation),
                new Label("Speed"), speed, speedLabel,
                spacer,
                tool("-", "Zoom out (" + mod + "+-)", () -> onCanvasAny(c -> c.zoom(0.8))),
                tool("+", "Zoom in (" + mod + "+=)", () -> onCanvasAny(c -> c.zoom(1.25))),
                tool("Fit", "Fit the sheet in the window (" + mod + "+9)", () -> onCanvasAny(CircuitCanvas::fit)));
        bar.getStyleClass().add("main-toolbar");
        for (Node n : bar.getItems()) if (n instanceof Control c) c.setFocusTraversable(true);
        return bar;
    }

    private HBox buildStatusBar() {
        message.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(message, Priority.ALWAYS);
        HBox bar = new HBox(16, message, stateLabel, timeLabel, rateLabel, zoomLabel);
        bar.getStyleClass().add("status-bar");
        timeLabel.setMinWidth(90);
        rateLabel.setMinWidth(110);
        zoomLabel.setMinWidth(50);
        zoomLabel.setText("100%");
        zoomLabel.setTooltip(new Tooltip("Zoom"));
        return bar;
    }

    // ---- help ----------------------------------------------------------------------------------

    private void showGettingStarted() {
        String text = """
                1. Pick a part in the palette on the left (search with the box at the top), then click on the sheet to place it. \
                You can also drag parts onto the sheet, or select one and press Enter.

                2. Drag from a pin (the small dots at the ends of parts) to another pin to draw a wire. Wires bend once; \
                hold Alt (or turn on Edit > Auto-route Wires) to route around parts.

                3. Press Run (or Shortcut+R). Click switches to toggle them and buttons to press them. Wires show their \
                values: dark green 0, bright green 1, red X (unknown or conflict), blue Z (not driven), grey not connected.

                4. Select wires or parts and choose Watch to see their history in the Timing Diagram.

                5. Add a sheet with the "+" tab, give it input and output pins, and it appears under Subcircuits in the \
                palette. Double-click a subcircuit to look inside it while it runs.

                Problems (unknown parts, width mismatches, undriven inputs) are listed under Diagnostics and outlined on the sheet. \
                Your work is autosaved every 30 seconds and offered back after a crash.""";
        TextArea area = new TextArea(text);
        area.setWrapText(true);
        area.setEditable(false);
        area.setPrefSize(560, 380);
        Alert a = new Alert(Alert.AlertType.INFORMATION);
        a.initOwner(stage);
        a.setTitle("Getting Started");
        a.setHeaderText("Getting started with Silicon");
        a.getDialogPane().setContent(area);
        a.show();
    }

    /** Every menu accelerator plus the editor's own keys. */
    List<String[]> shortcuts() {
        List<String[]> rows = new ArrayList<>();
        for (Menu m : menuBar.getMenus())
            for (MenuItem i : m.getItems())
                if (i.getAccelerator() != null) rows.add(new String[]{m.getText() + " > " + i.getText(), i.getAccelerator().getDisplayText()});
        rows.add(new String[]{"Redo (alternative)", new KeyCodeCombination(KeyCode.Y, KeyCombination.SHORTCUT_DOWN).getDisplayText()});
        rows.add(new String[]{"Editor > Delete selection", "Backspace"});
        rows.add(new String[]{"Editor > Move selection by one grid step", "Arrow keys"});
        rows.add(new String[]{"Editor > Cancel placement or wire, clear selection", "Escape"});
        rows.add(new String[]{"Editor > Zoom in / out", "+ / -, or mouse wheel, or pinch"});
        rows.add(new String[]{"Editor > Pan", "Space+drag, middle drag, or two-finger scroll"});
        rows.add(new String[]{"Editor > Route a wire around parts", "Alt+drag from a pin"});
        rows.add(new String[]{"Editor > Add to selection", "Shift+click, or drag a rectangle"});
        rows.add(new String[]{"Editor > Open subcircuit / toggle selected switch", "Double-click / Enter"});
        rows.add(new String[]{"Palette > Place selected part in the middle of the view", "Enter"});
        return rows;
    }

    private void showShortcuts() {
        TableView<String[]> table = new TableView<>();
        TableColumn<String[], String> action = new TableColumn<>("Action");
        action.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(c.getValue()[0]));
        action.setPrefWidth(380);
        TableColumn<String[], String> keys = new TableColumn<>("Keys");
        keys.setCellValueFactory(c -> new javafx.beans.property.SimpleStringProperty(c.getValue()[1]));
        keys.setPrefWidth(240);
        table.getColumns().add(action);
        table.getColumns().add(keys);
        table.getItems().addAll(shortcuts());
        table.setPrefSize(660, 460);
        table.setAccessibleText("Keyboard shortcuts");
        Alert a = new Alert(Alert.AlertType.INFORMATION);
        a.initOwner(stage);
        a.setTitle("Keyboard Shortcuts");
        a.setHeaderText("Keyboard shortcuts");
        a.getDialogPane().setContent(table);
        a.show();
    }

    private void showAbout() {
        Alert a = new Alert(Alert.AlertType.INFORMATION, "A virtual computer architecture lab: from logic gates to CPUs, compilers and an operating system.\n\nOpen source under the MIT licence.");
        a.initOwner(stage);
        a.setTitle("About Silicon");
        a.setHeaderText("Silicon");
        a.show();
    }
}
