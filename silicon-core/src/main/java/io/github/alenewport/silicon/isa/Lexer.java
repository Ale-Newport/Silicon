package io.github.alenewport.silicon.isa;

import java.util.ArrayList;
import java.util.List;

/** Tokenizer shared by the assembler, syntax templates and the semantics language. */
final class Lexer {
    enum Kind { IDENT, NUM, STR, OP, EOF }

    /** A token; {@code off}/{@code end} are character offsets into the lexed text. */
    record Tok(Kind kind, String text, long value, int off, int end) {
        boolean is(String op) { return (kind == Kind.OP || kind == Kind.IDENT) && text.equals(op); }

        @Override
        public String toString() { return kind == Kind.EOF ? "end of input" : "'" + text + "'"; }
    }

    /** Lexing error at a character offset. */
    static final class Error extends Exception {
        private static final long serialVersionUID = 1L;
        final int off;

        Error(int off, String msg) {
            super(msg);
            this.off = off;
        }
    }

    private static final String[] TWO = {"<<", ">>", "<=", ">=", "==", "!=", "&&", "||"};

    private Lexer() { }

    /**
     * Splits {@code s} into tokens ending with EOF. {@code //} starts a comment; when
     * {@code semicolonComments} is set, so does {@code ;} (assembly), otherwise {@code ;} is a token.
     */
    static List<Tok> lex(String s, boolean semicolonComments) throws Error {
        List<Tok> out = new ArrayList<>();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') break;
            if (c == ';' && semicolonComments) break;
            int start = i;
            if (Character.isLetter(c) || c == '_' || c == '.') {
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_' || s.charAt(i) == '.')) i++;
                out.add(new Tok(Kind.IDENT, s.substring(start, i), 0, start, i));
            } else if (Character.isDigit(c)) {
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) i++;
                String text = s.substring(start, i);
                out.add(new Tok(Kind.NUM, text, number(text, start), start, i));
            } else if (c == '\'') {
                i++;
                if (i >= n) throw new Error(start, "unterminated character literal");
                int[] adv = {i};
                long v = escaped(s, adv, start);
                i = adv[0];
                if (i >= n || s.charAt(i) != '\'') throw new Error(start, "unterminated character literal");
                i++;
                out.add(new Tok(Kind.NUM, s.substring(start, i), v, start, i));
            } else if (c == '"') {
                i++;
                StringBuilder sb = new StringBuilder();
                while (true) {
                    if (i >= n) throw new Error(start, "unterminated string");
                    if (s.charAt(i) == '"') { i++; break; }
                    int[] adv = {i};
                    sb.append((char) escaped(s, adv, start));
                    i = adv[0];
                }
                out.add(new Tok(Kind.STR, sb.toString(), 0, start, i));
            } else {
                String op = String.valueOf(c);
                for (String t : TWO) if (s.startsWith(t, i)) { op = t; break; }
                if (c < 0x21 || c > 0x7e) throw new Error(i, "unexpected character '" + c + "'");
                i += op.length();
                out.add(new Tok(Kind.OP, op, 0, start, i));
            }
        }
        out.add(new Tok(Kind.EOF, "", 0, Math.min(i, n), Math.min(i, n)));
        return out;
    }

    private static long escaped(String s, int[] i, int start) throws Error {
        char c = s.charAt(i[0]++);
        if (c != '\\') return c;
        if (i[0] >= s.length()) throw new Error(start, "unterminated escape");
        char e = s.charAt(i[0]++);
        return switch (e) {
            case 'n' -> '\n';
            case 't' -> '\t';
            case 'r' -> '\r';
            case '0' -> 0;
            case '\\', '\'', '"' -> e;
            default -> throw new Error(i[0] - 2, "unknown escape \\" + e);
        };
    }

    /** Parses decimal, 0x hex, 0b binary and 0o octal literals; underscores are ignored. */
    static long number(String text, int off) throws Error {
        String t = text.replace("_", "").toLowerCase(java.util.Locale.ROOT);
        int radix = 10;
        if (t.length() > 2 && t.charAt(0) == '0' && "xbo".indexOf(t.charAt(1)) >= 0) {
            radix = switch (t.charAt(1)) { case 'x' -> 16; case 'b' -> 2; default -> 8; };
            t = t.substring(2);
        }
        try {
            return Long.parseUnsignedLong(t, radix);
        } catch (NumberFormatException e) {
            throw new Error(off, "bad number '" + text + "'");
        }
    }
}
