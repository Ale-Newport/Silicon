package io.github.alenewport.silicon.asm;

/**
 * A symbol of an {@link ObjectFile}.
 *
 * @param section index into {@link ObjectFile#sections()}, or {@link #UNDEFINED}, {@link #ABSOLUTE}
 *                or {@link #COMMON}
 * @param value   offset within the section, the constant for absolute symbols, or the alignment for
 *                common symbols
 */
public record Symbol(String name, int section, long value, long size, Binding binding, Type type) {
    public static final int UNDEFINED = -1, ABSOLUTE = -2, COMMON = -3;

    public enum Binding { LOCAL, GLOBAL, WEAK }

    public enum Type { NOTYPE, OBJECT, FUNC, SECTION }

    public boolean isDefined() { return section != UNDEFINED; }
}
