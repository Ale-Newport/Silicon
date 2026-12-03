package io.github.alenewport.silicon.cc;

/** A source position: file name, 1-based line and 1-based column. */
public record Pos(String file, int line, int col) {
    @Override public String toString() { return file + ":" + line + ":" + col; }
}
