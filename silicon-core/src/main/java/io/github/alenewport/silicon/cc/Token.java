package io.github.alenewport.silicon.cc;

/**
 * A lexical token. For {@link Kind#STRING} the text holds the decoded bytes (one char per byte,
 * 0..255); for {@link Kind#INT} and {@link Kind#CHAR} the numeric value is in {@code value}.
 */
record Token(Kind kind, String text, Pos pos, long value, boolean unsigned) {
    enum Kind { IDENT, KEYWORD, PUNCT, INT, CHAR, STRING, EOF }

    boolean is(String s) { return (kind == Kind.KEYWORD || kind == Kind.PUNCT) && text.equals(s); }

    String describe() {
        return switch (kind) {
            case EOF -> "end of file";
            case STRING -> "string literal";
            case INT, CHAR -> "constant";
            case IDENT -> "identifier '" + text + "'";
            default -> "'" + text + "'";
        };
    }
}
