package io.github.alenewport.silicon.asm;

/** An error located in source text. Lines and columns are 1-based; column 0 means unknown. */
public record Diagnostic(String file, int line, int column, String message) {
    @Override
    public String toString() {
        return file + ":" + line + (column > 0 ? ":" + column : "") + ": error: " + message;
    }
}
