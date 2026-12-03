package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.mem.cache.Cache;
import io.github.alenewport.silicon.mem.cache.CacheConfig;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.lab.LabConfig;
import io.github.alenewport.silicon.perf.lab.Table;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javafx.animation.AnimationTimer;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

/**
 * The Performance Lab tab: pick a workload and a machine configuration (pipeline model, branch
 * prediction, caches, TLB), Run it or Sweep one parameter, and compare the results in a table and a
 * chart. A run also shows a window of the 5-stage pipeline diagram and the final cache contents.
 * Work happens in {@link LabEngine}; this class only shows its states.
 */
final class PerfLabTab {
    final Tab tab = new Tab("Performance Lab");
    private final MainWindow win;
    private final LabEngine lab = new LabEngine();

    private final ComboBox<LabEngine.Workload> workload = new ComboBox<>();
    private final ComboBox<LabConfig.Model> model = new ComboBox<>();
    private final CheckBox forwarding = new CheckBox("Forwarding (in-order model)");
    private final ComboBox<Integer> width = combo(1, 2, 4, 8);
    private final Spinner<Integer> mulLatency = new Spinner<>(1, 100, 3), divLatency = new Spinner<>(1, 200, 20);
    private final ComboBox<BranchPredictor.Kind> predictor = new ComboBox<>();
    private final ComboBox<Integer> predictorEntries = combo(16, 64, 256, 512, 1024, 4096, 16384);
    private final ComboBox<Integer> btb = combo(0, 16, 64, 256, 1024);
    private final CheckBox caches = new CheckBox("Caches");
    private final ComboBox<Integer> l1Size = combo(1, 2, 4, 8, 16, 32, 64, 128), l1Ways = combo(1, 2, 4, 8, 16), line = combo(16, 32, 64, 128);
    private final CheckBox l2 = new CheckBox("L2 cache");
    private final ComboBox<Integer> l2Size = combo(64, 128, 256, 512, 1024, 2048), l2Ways = combo(1, 2, 4, 8, 16);
    private final Spinner<Integer> memoryLatency = new Spinner<>(0, 1000, 100, 25);
    private final ComboBox<Integer> tlb = combo(0, 8, 16, 32, 64, 128);
    private final TextField windowStart = new TextField("2000");
    private final ComboBox<LabEngine.Sweep> sweep = new ComboBox<>();
    private final Button run = new Button("Run"), sweepButton = new Button("Sweep"), clear = new Button("Clear Results");
    private final Label status = new Label(), error = new Label();

    private final TableView<List<Object>> guest = new TableView<>(), host = new TableView<>();
    private final ComboBox<String> metric = new ComboBox<>();
    private final BarChart<String, Number> chart = new BarChart<>(new CategoryAxis(), new NumberAxis());
    private final PipelineDiagram diagram = new PipelineDiagram();
    private final Label diagramTitle = new Label();
    private final ComboBox<LabEngine.CacheView> cacheLevel = new ComboBox<>();
    private final Label cacheSummary = new Label();
    private final TableView<Integer> cacheSets = new TableView<>();
    private final TextArea output = new TextArea();
    private final AnimationTimer timer;
    private final TabPane pages = new TabPane();
    private LabEngine.State shown;
    private boolean shownDark;

    PerfLabTab(MainWindow win) {
        this.win = win;
        tab.setTooltip(new Tooltip("Measure workloads on configurable pipeline, branch predictor and cache models"));
        SplitPane split = new SplitPane(buildConfig(), buildResults());
        split.setDividerPositions(0.27);
        SplitPane.setResizableWithParent(split.getItems().getFirst(), false);
        tab.setContent(split);
        timer = new AnimationTimer() {
            @Override
            public void handle(long now) { pulse(); }
        };
        timer.start();
    }

    LabEngine lab() { return lab; }

    /** Shows the result page with this title ("Results", "Pipeline Diagram", "Cache State", ...). */
    void showPage(String title) {
        for (Tab t : pages.getTabs()) if (t.getText().equals(title)) pages.getSelectionModel().select(t);
    }

    /** Selects the sweep whose title starts with {@code title}. */
    void selectSweep(String title) {
        for (LabEngine.Sweep s : sweep.getItems()) if (s.title().startsWith(title)) sweep.setValue(s);
    }

    Button sweepButton() { return sweepButton; }
    Button runButton() { return run; }
    TableView<List<Object>> guestTable() { return guest; }

    void dispose() {
        timer.stop();
        lab.close();
    }

    // ---- configuration -----------------------------------------------------------------------

    private static ComboBox<Integer> combo(Integer... values) {
        ComboBox<Integer> c = new ComboBox<>();
        c.getItems().setAll(values);
        return c;
    }

    private Node buildConfig() {
        LabConfig d = LabConfig.DEFAULT;
        workload.getItems().setAll(LabEngine.WORKLOADS);
        workload.getSelectionModel().select(LabEngine.WORKLOADS.stream().filter(w -> w.name().equals("sort")).findFirst().orElseThrow());
        model.getItems().setAll(LabConfig.Model.values());
        model.setConverter(names(m -> switch (m) {
            case IN_ORDER -> "In-order 5-stage";
            case SUPERSCALAR -> "In-order superscalar";
            case OUT_OF_ORDER -> "Out-of-order (experimental)";
        }));
        model.setValue(d.core().model());
        forwarding.setSelected(d.core().forwarding());
        width.setValue(d.core().width());
        predictor.getItems().setAll(BranchPredictor.Kind.values());
        predictor.setConverter(names(k -> switch (k) {
            case STATIC_NOT_TAKEN -> "Static not taken";
            case STATIC_BTFN -> "Static backward taken";
            case ONE_BIT -> "One-bit";
            case TWO_BIT -> "Two-bit";
            case GSHARE -> "gshare";
        }));
        predictor.setValue(d.branch().kind());
        predictorEntries.setValue(d.branch().size());
        btb.setValue(d.branch().btbEntries());
        caches.setSelected(true);
        l1Size.setValue((int) (d.memory().l1d().sizeBytes() >> 10));
        l1Ways.setValue(d.memory().l1d().ways());
        line.setValue(d.memory().l1d().lineBytes());
        l2.setSelected(true);
        l2Size.setValue((int) (d.memory().l2().sizeBytes() >> 10));
        l2Ways.setValue(d.memory().l2().ways());
        tlb.setValue(d.memory().tlbEntries());
        for (Spinner<Integer> s : List.of(mulLatency, divLatency, memoryLatency)) {
            s.setPrefWidth(110);
        }
        for (Node n : List.of(l1Size, l1Ways, line, l2, l2Size, l2Ways)) n.disableProperty().bind(caches.selectedProperty().not());
        for (Node n : List.of(l2Size, l2Ways)) n.disableProperty().bind(caches.selectedProperty().not().or(l2.selectedProperty().not()));
        windowStart.setPrefColumnCount(8);
        sweep.getItems().setAll(LabEngine.SWEEPS);
        sweep.getSelectionModel().selectFirst();

        GridPane g = new GridPane();
        g.setHgap(8);
        g.setVgap(6);
        int[] row = {0};
        heading(g, row, "Workload");
        field(g, row, "Program", workload, "A bundled SiliconC example (bare metal) or a SiliconOS benchmark (run from the shell)");
        heading(g, row, "Core");
        field(g, row, "Pipeline model", model, "In-order 5-stage, N-wide in-order superscalar, or out-of-order (experimental)");
        g.add(forwarding, 0, row[0]++, 2, 1);
        field(g, row, "Issue width", width, "Instructions per cycle for the superscalar and out-of-order models");
        field(g, row, "Multiply cycles", mulLatency, "Multiply latency");
        field(g, row, "Divide cycles", divLatency, "Divide latency");
        heading(g, row, "Branch prediction");
        field(g, row, "Predictor", predictor, "How conditional branches are predicted");
        field(g, row, "Table entries", predictorEntries, "Entries of the one-bit, two-bit and gshare tables (gshare uses log2 of this as history bits)");
        field(g, row, "BTB entries", btb, "Branch target buffer entries (0 = none)");
        heading(g, row, "Memory");
        g.add(caches, 0, row[0]++, 2, 1);
        field(g, row, "L1I and L1D KiB", l1Size, "Size of each level-1 cache");
        field(g, row, "L1 ways", l1Ways, "Associativity of the level-1 caches");
        field(g, row, "Line bytes", line, "Cache line size for every level");
        g.add(l2, 0, row[0]++, 2, 1);
        field(g, row, "L2 KiB", l2Size, "Size of the level-2 cache");
        field(g, row, "L2 ways", l2Ways, "Associativity of the level-2 cache");
        field(g, row, "Memory cycles", memoryLatency, "Main-memory latency per line");
        field(g, row, "TLB entries", tlb, "Unified TLB entries (0 = no TLB), 4-way, 20-cycle walk");
        heading(g, row, "Pipeline diagram");
        field(g, row, "First instruction", windowStart, "Instruction number where the diagram window of " + LabEngine.WINDOW + " instructions starts (0 to "
                + String.format("%,d", LabEngine.MAX_WINDOW_START) + ")");

        run.getStyleClass().add("accent");
        run.setDefaultButton(false);
        run.setTooltip(new Tooltip("Run the workload with this configuration and add a result row"));
        run.setOnAction(e -> run());
        sweepButton.setTooltip(new Tooltip("Run the workload once for every value of the chosen parameter"));
        sweepButton.setOnAction(e -> sweep());
        clear.setOnAction(e -> lab.clear());
        sweep.setAccessibleText("Parameter to sweep");
        Label sweepLabel = new Label("Sweep");
        sweepLabel.setLabelFor(sweep);
        status.setWrapText(true);
        status.getStyleClass().add("hint");
        error.setWrapText(true);
        error.getStyleClass().add("validation-error");
        HBox sweepRow = new HBox(8, sweepLabel, sweep, sweepButton);
        sweepRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        VBox box = new VBox(10, g, new HBox(8, run, clear), sweepRow, status, error);
        box.setPadding(new Insets(10));
        ScrollPane sp = new ScrollPane(box);
        sp.setFitToWidth(true);
        sp.setMinWidth(300);
        return sp;
    }

    private static <T> javafx.util.StringConverter<T> names(java.util.function.Function<T, String> name) {
        return new javafx.util.StringConverter<>() {
            @Override public String toString(T v) { return v == null ? "" : name.apply(v); }
            @Override public T fromString(String s) { return null; }
        };
    }

    private static void heading(GridPane g, int[] row, String text) {
        Label l = new Label(text);
        l.getStyleClass().add("palette-category");
        g.add(l, 0, row[0]++, 2, 1);
    }

    private static void field(GridPane g, int[] row, String text, javafx.scene.control.Control c, String help) {
        Label l = new Label(text);
        l.setLabelFor(c);
        c.setTooltip(new Tooltip(help));
        c.setAccessibleText(text);
        c.setAccessibleHelp(help);
        c.setMaxWidth(Double.MAX_VALUE);
        GridPane.setHgrow(c, Priority.ALWAYS);
        g.addRow(row[0]++, l, c);
    }

    /** The configuration in the form; throws IllegalArgumentException with a readable message for invalid combinations. */
    LabConfig config() {
        LabConfig d = LabConfig.DEFAULT;
        LabConfig.Core core = new LabConfig.Core(model.getValue(), forwarding.isSelected(), mulLatency.getValue(), divLatency.getValue(), width.getValue());
        LabConfig.Branch branch = new LabConfig.Branch(predictor.getValue(), LabEngine.predictorSize(predictor.getValue(), predictorEntries.getValue()),
                btb.getValue());
        LabConfig.Memory memory;
        int tlbEntries = tlb.getValue();
        if (caches.isSelected()) {
            CacheConfig l1i = LabEngine.resize(d.memory().l1i(), (long) l1Size.getValue() << 10, l1Ways.getValue());
            CacheConfig l1d = LabEngine.resize(d.memory().l1d(), (long) l1Size.getValue() << 10, l1Ways.getValue());
            l1i = new CacheConfig(l1i.name(), l1i.sizeBytes(), line.getValue(), l1i.ways(), l1i.policy(), l1i.writeBack(), l1i.writeAllocate(), l1i.latency(), l1i.seed());
            l1d = new CacheConfig(l1d.name(), l1d.sizeBytes(), line.getValue(), l1d.ways(), l1d.policy(), l1d.writeBack(), l1d.writeAllocate(), l1d.latency(), l1d.seed());
            CacheConfig c2 = d.memory().l2();
            CacheConfig l2c = l2.isSelected() ? new CacheConfig(c2.name(), (long) l2Size.getValue() << 10, line.getValue(), l2Ways.getValue(), c2.policy(),
                    c2.writeBack(), c2.writeAllocate(), c2.latency(), c2.seed()) : null;
            memory = new LabConfig.Memory(l1i, l1d, l2c, memoryLatency.getValue(), tlbEntries, Math.min(4, Math.max(1, tlbEntries)), 20);
        } else memory = new LabConfig.Memory(null, null, null, memoryLatency.getValue(), tlbEntries, Math.min(4, Math.max(1, tlbEntries)), 20);
        return d.withCore(core).withBranch(branch).withMemory(memory);
    }

    private long windowStart() {
        try {
            long v = Long.parseLong(windowStart.getText().strip().replace(",", ""));
            if (v >= 0 && v <= LabEngine.MAX_WINDOW_START) return v;
        } catch (NumberFormatException e) {
            // reported below
        }
        throw new IllegalArgumentException("The diagram's first instruction must be a whole number from 0 to " + String.format("%,d", LabEngine.MAX_WINDOW_START) + ".");
    }

    void run() {
        try {
            lab.run(workload.getValue(), config(), windowStart());
        } catch (IllegalArgumentException e) {
            error.setText(e.getMessage());
        }
    }

    private void sweep() {
        try {
            lab.sweep(workload.getValue(), config(), sweep.getValue());
        } catch (IllegalArgumentException e) {
            error.setText(e.getMessage());
        }
    }

    // ---- results -----------------------------------------------------------------------------

    private Node buildResults() {
        guest.setPlaceholder(new Label("No results yet: press Run or Sweep."));
        guest.setAccessibleText("Guest results, one row per run");
        host.setPlaceholder(new Label("No results yet."));
        host.setAccessibleText("Host measurements, one row per run");
        metric.setAccessibleText("Chart metric");
        metric.valueProperty().addListener((o, a, b) -> updateChart());
        Label metricLabel = new Label("Chart");
        metricLabel.setLabelFor(metric);
        Button csv = new Button("Export CSV..."), json = new Button("Export JSON...");
        csv.setTooltip(new Tooltip("Save the guest results table as comma-separated values"));
        json.setTooltip(new Tooltip("Save the guest results table as JSON"));
        csv.setOnAction(e -> export(false));
        json.setOnAction(e -> export(true));
        chart.setAnimated(false);
        chart.setLegendVisible(false);
        chart.setAccessibleText("Bar chart of the chosen metric for each result row");
        chart.setMinHeight(180);
        SplitPane table = new SplitPane(guest, chart);
        table.setOrientation(Orientation.VERTICAL);
        table.setDividerPositions(0.5);
        BorderPane results = new BorderPane(table, new ToolBar(csv, json, metricLabel, metric), null, null, null);

        diagramTitle.getStyleClass().add("hint");
        diagramTitle.setWrapText(true);
        Label legend = new Label("F fetch, D decode, X execute, M memory, W write back; - stalled in that stage; * wrong-path fetch cycles squashed before the instruction.");
        legend.getStyleClass().add("hint");
        legend.setWrapText(true);
        ScrollPane diagramScroll = new ScrollPane(diagram);
        VBox pipeline = new VBox(6, diagramTitle, legend, diagramScroll);
        VBox.setVgrow(diagramScroll, Priority.ALWAYS);
        pipeline.setPadding(new Insets(8));

        cacheLevel.setAccessibleText("Cache level");
        cacheLevel.valueProperty().addListener((o, a, b) -> showCache(b));
        cacheLevel.setConverter(names(LabEngine.CacheView::name));
        cacheSets.setPlaceholder(new Label("Run a workload with caches to see their final contents."));
        cacheSets.setAccessibleText("Cache sets and ways");
        cacheSummary.setWrapText(true);
        Label cacheHelp = new Label("Contents at the end of the run. Each cell is a way: its tag in hex, \"dirty\" if modified, and its recency "
                + "(0 = most recently used); \"-\" is an invalid line. The lab models single-core caches, so lines are valid or invalid and clean "
                + "or dirty; MESI states belong to the multicore coherence model.");
        cacheHelp.getStyleClass().add("hint");
        cacheHelp.setWrapText(true);
        Label levelLabel = new Label("Level");
        levelLabel.setLabelFor(cacheLevel);
        HBox levelRow = new HBox(8, levelLabel, cacheLevel, cacheSummary);
        levelRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        VBox cacheBox = new VBox(6, levelRow, cacheHelp, cacheSets);
        VBox.setVgrow(cacheSets, Priority.ALWAYS);
        cacheBox.setPadding(new Insets(8));

        output.setEditable(false);
        output.getStyleClass().add("terminal");
        output.setAccessibleText("Guest output of the last run");

        pages.getTabs().setAll(new Tab("Results", results), new Tab("Pipeline Diagram", pipeline), new Tab("Cache State", cacheBox),
                new Tab("Host Measurements", host), new Tab("Guest Output", output));
        pages.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        return pages;
    }

    private void export(boolean json) {
        Table t = shown == null ? null : shown.guest();
        if (t == null) {
            error.setText("There are no results to export yet.");
            return;
        }
        FileChooser fc = new FileChooser();
        fc.setTitle(json ? "Export Results as JSON" : "Export Results as CSV");
        fc.getExtensionFilters().add(json ? new FileChooser.ExtensionFilter("JSON", "*.json") : new FileChooser.ExtensionFilter("CSV", "*.csv"));
        fc.setInitialFileName(json ? "perf-lab.json" : "perf-lab.csv");
        java.io.File f = fc.showSaveDialog(win.stage());
        if (f != null) export(f.toPath(), json);
    }

    /** Exports the guest results table (as shown) to {@code file}. */
    void export(Path file, boolean json) {
        if (shown != null && shown.guest() != null) lab.export(shown.guest(), file, json);
    }

    private void pulse() {
        LabEngine.State s = lab.state();
        boolean themeChanged = shownDark != win.isDark();
        if (s == shown && !themeChanged) return;
        LabEngine.State prev = shown;
        shown = s;
        shownDark = win.isDark();
        run.setDisable(s.busy());
        sweepButton.setDisable(s.busy());
        clear.setDisable(s.busy());
        status.setText(s.status());
        if (s.error() != null || prev == null || prev.busy() != s.busy()) error.setText(s.error() == null ? "" : s.error());
        if (prev == null || prev.guest() != s.guest()) {
            fill(guest, s.guest());
            String keep = metric.getValue();
            List<String> numeric = new ArrayList<>();
            if (s.guest() != null)
                for (String c : s.guest().columns())
                    if (!s.guest().rows().isEmpty() && s.guest().rows().stream().allMatch(r -> r.get(s.guest().columns().indexOf(c)) instanceof Number)) numeric.add(c);
            metric.getItems().setAll(numeric);
            metric.setValue(numeric.contains(keep) ? keep : numeric.contains("cycles") ? "cycles" : numeric.isEmpty() ? null : numeric.getFirst());
            updateChart();
        }
        if (prev == null || prev.host() != s.host()) fill(host, s.host());
        if (prev == null || prev.detail() != s.detail() || themeChanged) {
            LabEngine.Detail d = s.detail();
            diagram.show(d == null ? List.of() : d.window(), d == null ? 0 : d.start(), win.isDark());
            diagramTitle.setText(d == null ? "No run yet." : String.format("%s, instructions %,d to %,d on the 5-stage in-order model with this run's "
                    + "forwarding, predictor and caches (whatever model the run used).", d.workload(), d.start(), d.start() + d.window().size() - 1));
            if (prev == null || prev.detail() != s.detail()) {
                cacheLevel.getItems().setAll(d == null ? List.of() : d.caches());
                if (!cacheLevel.getItems().isEmpty()) cacheLevel.setValue(cacheLevel.getItems().get(Math.min(1, cacheLevel.getItems().size() - 1)));
                else showCache(null);
            }
        }
        if (prev == null || !prev.output().equals(s.output())) output.setText(s.output());
    }

    private static void fill(TableView<List<Object>> view, Table t) {
        view.getColumns().clear();
        view.getItems().clear();
        if (t == null) return;
        for (int i = 0; i < t.columns().size(); i++) {
            int col = i;
            TableColumn<List<Object>, String> c = new TableColumn<>(t.columns().get(i));
            c.setCellValueFactory(r -> new SimpleStringProperty(format(r.getValue().get(col))));
            view.getColumns().add(c);
        }
        view.getItems().setAll(t.rows());
    }

    static String format(Object v) {
        if (v == null) return "";
        if (v instanceof Double d) return String.format(Locale.ROOT, "%.4g", d);
        return String.valueOf(v);
    }

    private void updateChart() {
        chart.getData().clear();
        Table t = shown == null ? null : shown.guest();
        String m = metric.getValue();
        if (t == null || m == null || !t.columns().contains(m)) return;
        int axes = t.columns().indexOf("model");
        XYChart.Series<String, Number> series = new XYChart.Series<>();
        for (int r = 0; r < t.rows().size(); r++) {
            List<String> parts = new ArrayList<>();
            for (int c = 0; c < axes; c++) parts.add(format(t.rows().get(r).get(c)));
            series.getData().add(new XYChart.Data<>((r + 1) + ": " + String.join(" / ", parts), (Number) t.get(r, m)));
        }
        chart.getData().add(series);
        chart.getYAxis().setLabel(m);
    }

    private void showCache(LabEngine.CacheView v) {
        cacheSets.getColumns().clear();
        cacheSets.getItems().clear();
        if (v == null) {
            cacheSummary.setText("");
            return;
        }
        long valid = v.lines().stream().filter(Cache.LineState::valid).count(), dirty = v.lines().stream().filter(Cache.LineState::dirty).count();
        cacheSummary.setText(String.format(Locale.ROOT, "%d sets x %d ways, %d-byte lines: %d valid, %d dirty; %,d accesses, hit rate %.2f%%",
                v.sets(), v.ways(), v.lineBytes(), valid, dirty, v.stats().accesses(), 100 * v.stats().hitRate()));
        TableColumn<Integer, Integer> set = new TableColumn<>("Set");
        set.setCellValueFactory(r -> new SimpleObjectProperty<>(r.getValue()));
        cacheSets.getColumns().add(set);
        for (int w = 0; w < v.ways(); w++) {
            int way = w;
            TableColumn<Integer, String> c = new TableColumn<>("Way " + w);
            c.setCellValueFactory(r -> {
                Cache.LineState l = v.lines().get(r.getValue() * v.ways() + way);
                return new SimpleStringProperty(!l.valid() ? "-" : String.format("%x%s (%d)", l.tag(), l.dirty() ? " dirty" : "", l.age()));
            });
            c.setPrefWidth(120);
            cacheSets.getColumns().add(c);
        }
        List<Integer> sets = new ArrayList<>();
        for (int i = 0; i < v.sets(); i++) sets.add(i);
        cacheSets.getItems().setAll(sets);
    }
}
