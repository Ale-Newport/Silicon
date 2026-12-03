package io.github.alenewport.silicon.app;

import java.util.ArrayDeque;
import java.util.Deque;

/** Bounded undo/redo history of whole-document snapshots (serialized project JSON). */
final class UndoStack {
    private final int limit;
    private final Deque<String> undo = new ArrayDeque<>();
    private final Deque<String> redo = new ArrayDeque<>();

    UndoStack(int limit) {
        if (limit < 1) throw new IllegalArgumentException("limit must be >= 1");
        this.limit = limit;
    }

    /** Records the state before an edit. Clears the redo history. */
    void push(String before) {
        undo.push(before);
        if (undo.size() > limit) undo.removeLast();
        redo.clear();
    }

    /** Returns the state to restore, remembering {@code current} for redo; null if nothing to undo. */
    String undo(String current) {
        if (undo.isEmpty()) return null;
        redo.push(current);
        return undo.pop();
    }

    String redo(String current) {
        if (redo.isEmpty()) return null;
        undo.push(current);
        return redo.pop();
    }

    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }
    int size() { return undo.size(); }

    void clear() {
        undo.clear();
        redo.clear();
    }
}
