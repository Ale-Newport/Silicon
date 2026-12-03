package io.github.alenewport.silicon.app;

import javafx.application.Application;

/**
 * Entry point. A plain class (not an {@code Application} subclass) so the app starts from a
 * classpath or fat jar without JavaFX module-path setup.
 *
 * <pre>
 *   Launcher                                  start the app
 *   Launcher --demo gates --frames out/dir    run a scripted demo and save PNG frames, then exit
 * </pre>
 */
public final class Launcher {
    private Launcher() { }

    public static void main(String[] args) {
        Application.launch(SiliconApp.class, args);
    }
}
