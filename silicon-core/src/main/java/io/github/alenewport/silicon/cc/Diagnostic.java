package io.github.alenewport.silicon.cc;

/** One compiler message, formatted GNU-style as {@code file:line:col: error: message}. */
public record Diagnostic(Severity severity, Pos pos, String message) {
    public enum Severity { ERROR, WARNING }

    public boolean isError() { return severity == Severity.ERROR; }

    @Override public String toString() {
        return pos + ": " + (isError() ? "error" : "warning") + ": " + message;
    }
}
