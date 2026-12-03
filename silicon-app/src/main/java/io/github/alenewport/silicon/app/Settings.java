package io.github.alenewport.silicon.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/** User preferences (theme, recent files) and the per-user data directory. */
final class Settings {
    static final int MAX_RECENT = 10;

    private final Preferences prefs;
    private final Path dataDir;

    Settings(Preferences prefs, Path dataDir) {
        this.prefs = prefs;
        this.dataDir = dataDir;
    }

    static Settings user() {
        return new Settings(Preferences.userRoot().node("io/github/alenewport/silicon"), platformDataDir());
    }

    /** Settings that touch nothing of the user's: a private preferences node and directory. */
    static Settings isolated(Path dir) {
        Preferences p = Preferences.userRoot().node("io/github/alenewport/silicon-isolated/" + Long.toHexString(System.nanoTime()));
        return new Settings(p, dir);
    }

    /** Deletes an isolated preferences node. */
    void discard() {
        try {
            prefs.removeNode();
        } catch (BackingStoreException | IllegalStateException e) {
            // Best effort: a stale test node is harmless.
        }
    }

    static Path platformDataDir() {
        String os = System.getProperty("os.name", "").toLowerCase();
        Path home = Path.of(System.getProperty("user.home"));
        if (os.contains("mac")) return home.resolve("Library/Application Support/Silicon");
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            return (appData != null ? Path.of(appData) : home.resolve("AppData/Roaming")).resolve("Silicon");
        }
        String xdg = System.getenv("XDG_DATA_HOME");
        return (xdg != null && !xdg.isBlank() ? Path.of(xdg) : home.resolve(".local/share")).resolve("silicon");
    }

    Path dataDir() { return dataDir; }

    /** Theme preference: "dark", "light" or null when the user never chose. */
    String theme() { return prefs.get("theme", null); }

    void setTheme(String theme) { prefs.put("theme", theme); }

    List<Path> recentFiles() {
        List<Path> out = new ArrayList<>();
        for (int i = 0; i < MAX_RECENT; i++) {
            String s = prefs.get("recent." + i, null);
            if (s == null) break;
            try {
                out.add(Path.of(s));
            } catch (RuntimeException e) {
                // Ignore entries that are not valid paths on this platform.
            }
        }
        return out;
    }

    void addRecent(Path file) {
        List<Path> list = recentFiles();
        Path abs = file.toAbsolutePath().normalize();
        list.remove(abs);
        list.addFirst(abs);
        storeRecent(list);
    }

    void removeRecent(Path file) {
        List<Path> list = recentFiles();
        list.remove(file);
        storeRecent(list);
    }

    /** Recent files that still exist. */
    List<Path> existingRecentFiles() {
        return recentFiles().stream().filter(Files::isRegularFile).toList();
    }

    /** Whether the learning-path challenge {@code id} was completed. */
    boolean challengeDone(String id) { return prefs.getBoolean("learn.done." + id, false); }

    void setChallengeDone(String id) {
        prefs.putBoolean("learn.done." + id, true);
        flush();
    }

    private void storeRecent(List<Path> list) {
        for (int i = 0; i < MAX_RECENT; i++) {
            if (i < list.size()) prefs.put("recent." + i, list.get(i).toString());
            else prefs.remove("recent." + i);
        }
        flush();
    }

    private void flush() {
        try {
            prefs.flush();
        } catch (BackingStoreException e) {
            // Preferences are a convenience; failing to persist them must not break the app.
        }
    }
}
