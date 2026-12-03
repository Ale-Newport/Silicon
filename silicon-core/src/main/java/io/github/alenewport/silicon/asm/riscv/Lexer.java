package io.github.alenewport.silicon.asm.riscv;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Splits one statement (comments and ';' already removed) into tokens. */
final class Lexer {
    private Lexer() { }

    enum Kind { IDENT, NUM, STR, LOCALREF, PUNCT }

    /** A token; {@code col} is the 1-based source column, {@code value} the number for NUM. */
    record Token(Kind kind, String text, long value, int col) {
        boolean is(String punct) { return kind == Kind.PUNCT && text.equals(punct); }
    }

    static boolean identStart(char c) { return Character.isLetter(c) || c == '_' || c == '.' || c == '$'; }

    static boolean identPart(char c) { return identStart(c) || c >= '0' && c <= '9'; }

    private static final String[] PUNCT2 = {"<<", ">>"};
    private static final String PUNCT1 = "+-*/%&|^~()=,:@";

    static List<Token> lex(String s, int col0) {
        List<Token> out = new ArrayList<>();
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            int col = col0 + i;
            if (c == ' ' || c == '\t' || c == '\f' || c == '\r') {
                i++;
            } else if (identStart(c)) {
                int j = i;
                while (j < n && identPart(s.charAt(j))) j++;
                out.add(new Token(Kind.IDENT, s.substring(i, j), 0, col));
                i = j;
            } else if (c >= '0' && c <= '9') {
                int j = i;
                while (j < n && Character.isLetterOrDigit(s.charAt(j))) j++;
                String t = s.substring(i, j);
                if (t.matches("[0-9]+[bf]")) out.add(new Token(Kind.LOCALREF, t, 0, col));
                else out.add(new Token(Kind.NUM, t, number(t, col), col));
                i = j;
            } else if (c == '"') {
                StringBuilder b = new StringBuilder();
                i = string(s, i + 1, '"', b, col);
                out.add(new Token(Kind.STR, b.toString(), 0, col));
            } else if (c == '\'') {
                StringBuilder b = new StringBuilder();
                i = string(s, i + 1, '\'', b, col);
                if (b.length() != 1) throw new AsmError(col, "character literal must contain exactly one character");
                out.add(new Token(Kind.NUM, s.substring(col - col0, i), b.charAt(0), col));
            } else {
                String p = null;
                for (String p2 : PUNCT2) if (s.startsWith(p2, i)) p = p2;
                if (p == null && PUNCT1.indexOf(c) >= 0) p = String.valueOf(c);
                if (p == null) throw new AsmError(col, "unexpected character '" + c + "'");
                out.add(new Token(Kind.PUNCT, p, 0, col));
                i += p.length();
            }
        }
        return out;
    }

    /** Parses a decimal, 0x hex, 0b binary or leading-zero octal number up to 2^64-1 (wrapping to long). */
    static long number(String t, int col) {
        int radix = 10, start = 0;
        String lower = t.toLowerCase(Locale.ROOT);
        if (lower.startsWith("0x")) { radix = 16; start = 2; }
        else if (lower.startsWith("0b")) { radix = 2; start = 2; }
        else if (t.length() > 1 && t.charAt(0) == '0') { radix = 8; start = 1; }
        String digits = t.substring(start);
        if (digits.isEmpty()) throw new AsmError(col, "malformed number '" + t + "'");
        try {
            return Long.parseUnsignedLong(digits, radix);
        } catch (NumberFormatException e) {
            int r = radix;
            boolean valid = digits.chars().allMatch(ch -> Character.digit(ch, r) >= 0);
            throw new AsmError(col, valid ? "number '" + t + "' does not fit in 64 bits" : "malformed number '" + t + "'");
        }
    }

    /**
     * Reads an escaped string body after the opening quote into {@code b} as bytes (one char per byte);
     * returns the index after the closing quote.
     */
    private static int string(String s, int i, char quote, StringBuilder b, int col) {
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i++);
            if (c == quote) return i;
            if (c >= 0x80) { // keep source text as UTF-8 bytes, one char per byte
                int cp = s.codePointAt(i - 1);
                i += Character.charCount(cp) - 1;
                for (byte x : new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8)) b.append((char) (x & 0xFF));
                continue;
            }
            if (c != '\\') {
                b.append(c);
                continue;
            }
            if (i >= n) break;
            char e = s.charAt(i++);
            switch (e) {
                case 'n' -> b.append('\n');
                case 't' -> b.append('\t');
                case 'r' -> b.append('\r');
                case 'b' -> b.append('\b');
                case 'f' -> b.append('\f');
                case 'x', 'X' -> {
                    int v = 0, k = 0;
                    while (i < n && k < 2 && Character.digit(s.charAt(i), 16) >= 0) { v = v * 16 + Character.digit(s.charAt(i++), 16); k++; }
                    if (k == 0) throw new AsmError(col, "\\x escape without hex digits");
                    b.append((char) v);
                }
                default -> {
                    if (e >= '0' && e <= '7') {
                        int v = e - '0', k = 1;
                        while (i < n && k < 3 && s.charAt(i) >= '0' && s.charAt(i) <= '7') { v = v * 8 + s.charAt(i++) - '0'; k++; }
                        b.append((char) (v & 0xFF));
                    } else {
                        b.append(e);
                    }
                }
            }
        }
        throw new AsmError(col, "unterminated " + (quote == '"' ? "string" : "character literal"));
    }
}
