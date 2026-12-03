package io.github.alenewport.silicon.isa;

/** A problem found in an ISA schema or an assembly source, located by 1-based line and column. */
public record Diagnostic(Severity severity, int line, int column, String message) {
    public enum Severity { ERROR, WARNING }

    public static Diagnostic error(int line, int column, String message) {
        return new Diagnostic(Severity.ERROR, line, column, message);
    }

    public boolean isError() { return severity == Severity.ERROR; }

    @Override
    public String toString() {
        return line + ":" + column + ": " + severity.name().toLowerCase(java.util.Locale.ROOT) + ": " + message;
    }
}
