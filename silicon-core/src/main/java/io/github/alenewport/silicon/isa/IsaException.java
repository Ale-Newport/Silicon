package io.github.alenewport.silicon.isa;

import java.util.List;

/** Thrown when a schema or program has errors; carries every diagnostic found. */
public final class IsaException extends RuntimeException {
    private final transient List<Diagnostic> diagnostics;

    public IsaException(List<Diagnostic> diagnostics) {
        super(summary(diagnostics));
        this.diagnostics = List.copyOf(diagnostics);
    }

    public List<Diagnostic> diagnostics() { return diagnostics; }

    private static String summary(List<Diagnostic> ds) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Diagnostic d : ds) {
            if (!d.isError()) continue;
            if (n++ == 10) { sb.append("\n..."); break; }
            sb.append(n == 1 ? "" : "\n").append(d);
        }
        return sb.toString();
    }
}
