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
        Button newSource = new Button("New Source File...");
        newSource.setTooltip(new Tooltip("Add an assembly, SiliconC, Verilog or ISA program to the project"));
        newSource.setOnAction(e -> {
            win.showWelcome(false);
            win.newSource();
        });
        Button openSource = new Button("Open Source File...");
        openSource.setTooltip(new Tooltip("Open a .s, .sc, .v or .asm file in the code workspace"));
        openSource.setOnAction(e -> win.openSourceFile());
        HBox actions = new HBox(10, newProject, open, newSource, openSource);

        Label learnTitle = section("Learn");
        Label learnText = new Label("Twelve challenges from a NOT gate built from NANDs to adders, latches, registers and counters, "
                + "then programs in assembly and SiliconC. Each one is checked automatically and your progress is saved.");
        learnText.setWrapText(true);
        learnText.getStyleClass().add("card-text");
        Button learn = new Button("Start Learning");
        learn.setTooltip(new Tooltip("Open the learning path in the Learn tab"));
        learn.setOnAction(e -> win.showLearn(null));

        Label recentTitle = section("Recent projects");
        Label galleryTitle = section("Example gallery");
        FlowPane gallery = new FlowPane(12, 12);
        for (Examples.Example ex : Examples.all())
            gallery.getChildren().add(card(ex.title(), ex.description(), "Open example ", () -> win.openExample(ex)));
        Label codeTitle = section("Example programs");
        FlowPane code = new FlowPane(12, 12);
        for (Examples.CodeExample ex : Examples.code())
            code.getChildren().add(card(ex.title(), ex.description(), "Open example program ", () -> win.openCodeExample(ex)));
        VBox box = new VBox(14, title, subtitle, actions, learnTitle, learnText, learn, recentTitle, recent, galleryTitle, gallery, codeTitle, code);
        box.getChildren().add(3, win.pages().welcomeCards());
        box.setPadding(new Insets(48, 56, 48, 56));
        box.setMaxWidth(1100);
        setContent(box);
        refresh();
    }

    private static Button card(String title, String description, String accessiblePrefix, Runnable action) {
        Label name = new Label(title);
        name.getStyleClass().add("card-title");
        Label desc = new Label(description);
        desc.setWrapText(true);
        desc.getStyleClass().add("card-text");
        VBox body = new VBox(6, name, desc);
        Button card = new Button();
        card.setGraphic(body);
        card.getStyleClass().add("card");
        card.setPrefSize(240, 110);
        card.setAlignment(Pos.TOP_LEFT);
        card.setAccessibleText(accessiblePrefix + title + ". " + description);
        card.setTooltip(new Tooltip("Open " + title));
        card.setOnAction(e -> action.run());
        return card;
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
