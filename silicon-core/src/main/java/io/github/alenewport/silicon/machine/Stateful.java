package io.github.alenewport.silicon.machine;

/**
 * Something whose complete state can be saved and restored, for snapshots and the time-travel
 * debugger. Saved states are opaque and immutable: nothing the live object does later changes
 * them, and restoring one any number of times gives the same result. Configuration (sizes, wiring,
 * listeners) is not state; a state may only be restored into the object that saved it or one
 * configured identically.
 */
public interface Stateful {
    /** An opaque, immutable saved state. */
    interface State {
        /**
         * Approximate heap bytes held by this state and not shared with {@code a} or {@code b}
         * (either may be null). Used for memory budgets of snapshot histories.
         */
        long bytesExcluding(State a, State b);

        /** Approximate heap bytes held by this state. */
        default long bytes() { return bytesExcluding(null, null); }
    }

    /**
     * Saves the complete current state. Large memories share unchanged pages with {@code previous}
     * (an earlier state of this object, or null), so a history of states costs little more than
     * what changed; every state can still be restored on its own.
     */
    State saveState(State previous);

    default State saveState() { return saveState(null); }

    /** Restores a state saved by this object; throws IllegalArgumentException for a foreign state. */
    void restoreState(State state);

    /** Casts {@code s} to the expected state type or throws IllegalArgumentException. */
    static <T extends State> T cast(State s, Class<T> type) {
        if (!type.isInstance(s)) throw new IllegalArgumentException("not a " + type.getSimpleName() + ": " + s);
        return type.cast(s);
    }

    /** {@code s} as {@code type}, or null if it is null or another type (for sharing hints). */
    static <T extends State> T castOrNull(State s, Class<T> type) { return type.isInstance(s) ? type.cast(s) : null; }
}
