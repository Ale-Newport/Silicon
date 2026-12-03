package io.github.alenewport.silicon.app;

import java.nio.file.Path;
import java.util.List;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

/** Start page: new/open, recent projects and the gallery of bundled examples. */
final class WelcomePage extends ScrollPane {
    private final MainWindow win;
    private final VBox recent = new VBox(2);

    WelcomePage(MainWindow win) {
        this.win = win;
        getStyleClass().add("welcome");
        setFitToWidth(true);
        Label title = new Label("Silicon");
        title.getStyleClass().add("welcome-title");
        Label subtitle = new Label("Build computers from logic gates up: draw circuits, simulate them, watch every signal.");
        subtitle.getStyleClass().add("welcome-subtitle");
        subtitle.setWrapText(true);

        Button newProject = new Button("New Project");
        newProject.getStyleClass().add("accent");
        newProject.setDefaultButton(true);
        newProject.setOnAction(e -> win.newProject());
        Button open = new Button("Open...");
        open.setOnAction(e -> win.open());
        HBox actions = new HBox(10, newProject, open);

        Label recentTitle = section("Recent projects");
        Label galleryTitle = section("Example gallery");
        FlowPane gallery = new FlowPane(12, 12);
        for (Examples.Example ex : Examples.all()) {
            Label name = new Label(ex.title());
            name.getStyleClass().add("card-title");
            Label desc = new Label(ex.description());
            desc.setWrapText(true);
            desc.getStyleClass().add("card-text");
            VBox body = new VBox(6, name, desc);
            Button card = new Button();
            card.setGraphic(body);
            card.getStyleClass().add("card");
            card.setPrefSize(240, 110);
            card.setAlignment(Pos.TOP_LEFT);
            card.setAccessibleText("Open example " + ex.title() + ". " + ex.description());
            card.setTooltip(new Tooltip("Open the " + ex.title() + " example"));
            card.setOnAction(e -> win.openExample(ex));
            gallery.getChildren().add(card);
        }
        VBox box = new VBox(14, title, subtitle, actions, recentTitle, recent, galleryTitle, gallery);
        box.getChildren().add(3, win.pages().welcomeCards());
        box.setPadding(new Insets(48, 56, 48, 56));
        box.setMaxWidth(1100);
        setContent(box);
        refresh();
    }

    private static Label section(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("welcome-section");
        return l;
    }

    /** Re-reads the recent files list. */
    void refresh() {
        recent.getChildren().clear();
        List<Path> files = win.settings().existingRecentFiles();
        if (files.isEmpty()) {
            Label none = new Label("No recent projects yet.");
            none.getStyleClass().add("hint");
            recent.getChildren().add(none);
        }
        for (Path f : files) {
            Hyperlink link = new Hyperlink(f.getFileName() + "   " + (f.getParent() == null ? "" : f.getParent()));
            link.setAccessibleText("Open recent project " + f.getFileName());
            link.setOnAction(e -> win.openFile(f));
            recent.getChildren().add(link);
        }
    }
}
