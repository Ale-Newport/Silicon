package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import io.github.alenewport.silicon.schematic.Schematic;
import java.nio.file.Path;

/**
 * An open project: the model, its file and its edit history.
 *
 * <p>Editors mutate the {@link Project} in place and then call {@link #commit()}, which records the
 * previous state for undo. The serialized JSON of the current state is cached; it doubles as the
 * immutable copy handed to the simulation thread and to autosave.
 */
final class Document {
    private Project project;
    private Path file;
    private String json;
    private String savedJson;
    private long version;
    private final UndoStack history = new UndoStack(300);

    Document(Project project, Path file) {
        this.project = project;
        this.file = file;
        this.json = this.savedJson = ProjectIO.toJson(project);
    }

    static Document blank() {
        Project p = new Project("Untitled");
        p.addCircuit(new Schematic("main"));
        return new Document(p, null);
    }

    Project project() { return project; }
    Path file() { return file; }
    String json() { return json; }
    /** Increments on every change to the model (edit, undo, redo). */
    long version() { return version; }
    boolean isDirty() { return !json.equals(savedJson); }
    boolean canUndo() { return history.canUndo(); }
    boolean canRedo() { return history.canRedo(); }

    /** Records an in-place edit of the project. Returns false when nothing actually changed. */
    boolean commit() {
        String now = ProjectIO.toJson(project);
        if (now.equals(json)) return false;
        history.push(json);
        json = now;
        version++;
        return true;
    }

    /** Discards uncommitted in-place edits (for example a cancelled drag). */
    void revert() {
        project = ProjectIO.fromJson(json);
        version++;
    }

    boolean undo() { return restore(history.undo(json)); }
    boolean redo() { return restore(history.redo(json)); }

    private boolean restore(String state) {
        if (state == null) return false;
        project = ProjectIO.fromJson(state);
        json = state;
        version++;
        return true;
    }

    void markSaved(Path f) {
        file = f;
        savedJson = json;
    }

    /** Marks recovered content as unsaved, so closing it asks first. */
    void markRecovered() { savedJson = ""; }

    String title() {
        String name = file == null ? project.name() : file.getFileName().toString();
        return (isDirty() ? "*" : "") + name;
    }
}
