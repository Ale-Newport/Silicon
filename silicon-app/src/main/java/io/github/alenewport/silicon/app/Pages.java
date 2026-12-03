package io.github.alenewport.silicon.app;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;

/**
 * Full-size pages next to the circuit workspace: the Computer and Performance Lab tabs. While one is
 * open, the window's centre becomes a tab pane whose first tab, "Circuits", holds the usual
 * workspace; closing the last page puts the workspace back on its own.
 */
final class Pages {
    private final MainWindow win;
    private final BorderPane root;
    private final Node main;
    private final TabPane tabs = new TabPane();
    private final Tab mainTab = new Tab("Circuits");
    private ComputerTab computer;
    private PerfLabTab lab;

    Pages(MainWindow win, BorderPane root, Node main) {
        this.win = win;
        this.root = root;
        this.main = main;
        mainTab.setClosable(false);
        tabs.getStyleClass().add("pages");
    }

    /** Opens (or shows) the Computer tab; boots SiliconOS the first time. */
    ComputerTab openComputer() {
        if (computer == null) {
            computer = new ComputerTab(win);
            computer.tab.setOnClosed(e -> {
                computer.dispose();
                computer = null;
                closed();
            });
            add(computer.tab);
            computer.powerOn();
        }
        tabs.getSelectionModel().select(computer.tab);
        return computer;
    }

    ComputerTab computer() { return computer; }

    /** Opens (or shows) the Performance Lab tab. */
    PerfLabTab openLab() {
        if (lab == null) {
            lab = new PerfLabTab(win);
            lab.tab.setOnClosed(e -> {
                lab.dispose();
                lab = null;
                closed();
            });
            add(lab.tab);
        }
        tabs.getSelectionModel().select(lab.tab);
        return lab;
    }

    /** True when the circuit workspace is what the user sees. */
    boolean showingMain() { return root.getCenter() == main || tabs.getSelectionModel().getSelectedItem() == mainTab; }

    void showMain() { tabs.getSelectionModel().select(mainTab); }

    void dispose() {
        if (computer != null) computer.dispose();
        if (lab != null) lab.dispose();
    }

    private void add(Tab t) {
        if (root.getCenter() != tabs) {
            root.setCenter(tabs);
            mainTab.setContent(main);
            tabs.getTabs().setAll(mainTab);
        }
        tabs.getTabs().add(t);
    }

    private void closed() {
        if (tabs.getTabs().size() > 1) return;
        mainTab.setContent(null);
        tabs.getTabs().clear();
        root.setCenter(main);
    }

    /** The "Computer" menu. */
    Menu menu() {
        MenuItem boot = new MenuItem("Boot SiliconOS");
        boot.setAccelerator(new KeyCodeCombination(KeyCode.B, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN));
        boot.setOnAction(e -> openComputer());
        MenuItem perf = new MenuItem("Performance Lab");
        perf.setAccelerator(new KeyCodeCombination(KeyCode.L, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN));
        perf.setOnAction(e -> openLab());
        return new Menu("Computer", null, boot, perf);
    }

    /** Welcome page cards that open the pages. */
    Node welcomeCards() {
        FlowPane cards = new FlowPane(12, 12, card("Boot SiliconOS", "Run the teaching operating system on the simulated RISC-V computer, with a screen, "
                + "a serial terminal and time travel.", this::openComputer),
                card("Performance lab", "Measure programs on pipeline, branch predictor and cache models; sweep parameters and export the results.",
                        this::openLab));
        Label title = new Label("Computer");
        title.getStyleClass().add("welcome-section");
        return new VBox(14, title, cards);
    }

    private Button card(String title, String text, Runnable action) {
        Label name = new Label(title);
        name.getStyleClass().add("card-title");
        Label desc = new Label(text);
        desc.setWrapText(true);
        desc.getStyleClass().add("card-text");
        Button card = new Button();
        card.setGraphic(new VBox(6, name, desc));
        card.getStyleClass().add("card");
        card.setPrefSize(240, 110);
        card.setAlignment(Pos.TOP_LEFT);
        card.setAccessibleText(title + ". " + text);
        card.setTooltip(new Tooltip(title));
        card.setOnAction(e -> action.run());
        return card;
    }
}
