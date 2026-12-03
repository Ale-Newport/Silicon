package io.github.alenewport.silicon.asm;

import java.util.List;

/** Assembly failed; carries every diagnostic found (up to a limit), one per line in the message. */
public final class AsmException extends RuntimeException {
    private final List<Diagnostic> diagnostics;

    public AsmException(List<Diagnostic> diagnostics) {
        super(String.join("\n", diagnostics.stream().map(Diagnostic::toString).toList()));
        this.diagnostics = List.copyOf(diagnostics);
    }

    public List<Diagnostic> diagnostics() { return diagnostics; }
}
