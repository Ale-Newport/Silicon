package io.github.alenewport.silicon.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;

/** The JavaFX application: opens the main window, offers crash recovery, or runs a scripted demo. */
public final class SiliconApp extends Application {
    @Override
    public void start(Stage stage) throws IOException {
        List<String> args = getParameters().getRaw();
        String demo = option(args, "--demo"), frames = option(args, "--frames");
        if (demo != null) {
            if (!Demo.SCRIPTS.contains(demo)) {
                System.err.println("unknown demo script '" + demo + "'; available: " + String.join(", ", Demo.SCRIPTS));
                Platform.exit();
                return;
            }
            Path out = Path.of(frames == null ? "build/demo-frames/" + demo : frames);
            // A private data directory and preferences, so no personal files or recent projects appear in frames.
            Path data = Files.createTempDirectory("silicon-demo");
            Settings settings = Settings.isolated(data);
            System.setProperty("silicon.inWindowMenu", "true");
            MainWindow win = new MainWindow(stage, settings);
            win.applyTheme(!args.contains("--light"));
            win.show();
            new Demo(win, demo, out, () -> settings.discard()).start();
            return;
        }
        MainWindow win = new MainWindow(stage, Settings.user());
        win.show();
        Platform.runLater(win::offerRecovery);
        for (String a : args)
            if (a.endsWith(".silicon") && Files.isRegularFile(Path.of(a))) {
                win.load(Path.of(a));
                break;
            }
    }

    private static String option(List<String> args, String name) {
        int i = args.indexOf(name);
        return i >= 0 && i + 1 < args.size() ? args.get(i + 1) : null;
    }
}
