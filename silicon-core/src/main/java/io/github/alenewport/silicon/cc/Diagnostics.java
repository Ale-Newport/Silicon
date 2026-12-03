package io.github.alenewport.silicon.cc;

import java.util.ArrayList;
import java.util.List;

/** Collects diagnostics; aborts compilation (via {@link Abort}) after {@link #MAX_ERRORS} errors. */
final class Diagnostics {
    static final int MAX_ERRORS = 50;

    /** Thrown to stop compilation early; the diagnostics gathered so far are still reported. */
    static final class Abort extends RuntimeException {
        Abort() { super(null, null, false, false); }
    }

    private final List<Diagnostic> list = new ArrayList<>();
    private int errors;

    void error(Pos pos, String msg) {
        list.add(new Diagnostic(Diagnostic.Severity.ERROR, pos, msg));
        if (++errors >= MAX_ERRORS) {
            list.add(new Diagnostic(Diagnostic.Severity.ERROR, pos, "too many errors, giving up"));
            throw new Abort();
        }
    }

    void warn(Pos pos, String msg) { list.add(new Diagnostic(Diagnostic.Severity.WARNING, pos, msg)); }

    boolean hasErrors() { return errors > 0; }

    List<Diagnostic> list() { return List.copyOf(list); }
}
