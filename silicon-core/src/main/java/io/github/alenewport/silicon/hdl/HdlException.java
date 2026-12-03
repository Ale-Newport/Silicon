package io.github.alenewport.silicon.hdl;

/** A problem in HDL source, reported as {@code file:line:col: message}. */
public final class HdlException extends RuntimeException {
    private final String file;
    private final int line;
    private final int column;
    private final String detail;

    public HdlException(String file, int line, int column, String detail) {
        super(file + ":" + line + ":" + column + ": " + detail);
        this.file = file;
        this.line = line;
        this.column = column;
        this.detail = detail;
    }

    public String file() { return file; }
    public int line() { return line; }
    public int column() { return column; }
    /** The message without its location prefix. */
    public String detail() { return detail; }
}
