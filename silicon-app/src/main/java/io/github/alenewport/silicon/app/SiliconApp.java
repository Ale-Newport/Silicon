package io.github.alenewport.silicon.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;

/** The JavaFX application: opens the main window and offers crash recovery. */
public final class SiliconApp extends Application {
    @Override
    public void start(Stage stage) throws IOException {
        List<String> args = getParameters().getRaw();
        MainWindow win = new MainWindow(stage, Settings.user());
        win.show();
        Platform.runLater(win::offerRecovery);
        for (String a : args)
            if (a.endsWith(".silicon") && Files.isRegularFile(Path.of(a))) {
                win.load(Path.of(a));
                break;
            }
    }
}
