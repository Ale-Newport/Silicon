package io.github.alenewport.silicon.cc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Hand-written SiliconC lexer. Reports malformed input and keeps going. */
final class Lexer {
    static final int MAX_SOURCE_CHARS = 4 << 20;

    static final Set<String> KEYWORDS = Set.of(
            "int", "uint", "char", "byte", "bool", "void", "struct", "const", "volatile", "extern", "typedef",
            "sizeof", "return", "if", "else", "while", "do", "for", "break", "continue", "switch", "case",
            "default", "true", "false", "null", "asm");

    private static final String[] PUNCTS = {
        "<<=", ">>=", "...", "->", "++", "--", "<<", ">>", "<=", ">=", "==", "!=", "&&", "||",
        "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=",
        "+", "-", "*", "/", "%", "&", "|", "^", "~", "!", "<", ">", "=", "?", ":", ";", ",", ".",
        "(", ")", "[", "]", "{", "}"};

    private final String file;
    private final String src;
    private final Diagnostics diag;
    private int i, line = 1, lineStart;

    private Lexer(Source s, Diagnostics diag) {
        this.file = s.name();
        this.src = s.text();
        this.diag = diag;
    }

    static List<Token> lex(Source s, Diagnostics diag) {
        Lexer lx = new Lexer(s, diag);
        List<Token> out = new ArrayList<>();
        if (s.text().length() > MAX_SOURCE_CHARS) {
            diag.error(new Pos(s.name(), 1, 1), "source file too large (limit " + MAX_SOURCE_CHARS + " characters)");
        } else {
            for (Token t; (t = lx.next()) != null; ) out.add(t);
        }
        out.add(new Token(Token.Kind.EOF, "", lx.pos(lx.i), 0, false));
        return out;
    }

    private Pos pos(int at) { return new Pos(file, line, at - lineStart + 1); }

    private char peek(int k) { return i + k < src.length() ? src.charAt(i + k) : '\0'; }

    private void newline() { line++; lineStart = i; }

    /** Returns the next token, or null at end of input. */
    private Token next() {
        skipSpaceAndComments();
        if (i >= src.length()) return null;
        int start = i;
        Pos p = pos(start);
        char c = src.charAt(i);
        if (Character.isLetter(c) || c == '_') {
            while (i < src.length() && (Character.isLetterOrDigit(src.charAt(i)) || src.charAt(i) == '_')) i++;
            String w = src.substring(start, i);
            return new Token(KEYWORDS.contains(w) ? Token.Kind.KEYWORD : Token.Kind.IDENT, w, p, 0, false);
        }
        if (Character.isDigit(c)) return number(p);
        if (c == '\'') return charLit(p);
        if (c == '"') return stringLit(p);
        for (String op : PUNCTS) {
            if (src.startsWith(op, i)) {
                i += op.length();
                return new Token(Token.Kind.PUNCT, op, p, 0, false);
            }
        }
        i++;
        diag.error(p, "unexpected character " + (c >= ' ' && c < 127 ? "'" + c + "'" : String.format("U+%04X", (int) c)));
        return next();
    }

    private void skipSpaceAndComments() {
        while (i < src.length()) {
            char c = src.charAt(i);
            if (c == '\n') { i++; newline(); }
            else if (c == ' ' || c == '\t' || c == '\r' || c == '\f') i++;
            else if (c == '/' && peek(1) == '/') { while (i < src.length() && src.charAt(i) != '\n') i++; }
            else if (c == '/' && peek(1) == '*') {
                Pos p = pos(i);
                i += 2;
                while (i < src.length() && !(src.charAt(i) == '*' && peek(1) == '/')) {
                    if (src.charAt(i++) == '\n') newline();
                }
                if (i >= src.length()) { diag.error(p, "unterminated comment"); return; }
                i += 2;
            } else return;
        }
    }

    private Token number(Pos p) {
        int start = i;
        int radix = 10;
        if (src.charAt(i) == '0' && (peek(1) == 'x' || peek(1) == 'X')) { radix = 16; i += 2; }
        else if (src.charAt(i) == '0' && (peek(1) == 'b' || peek(1) == 'B')) { radix = 2; i += 2; }
        int digitsStart = i;
        while (i < src.length() && (Character.isLetterOrDigit(src.charAt(i)) || src.charAt(i) == '_')) i++;
        String body = src.substring(digitsStart, i).replace("_", "");
        boolean unsigned = false;
        if (body.endsWith("u") || body.endsWith("U")) {
            unsigned = true;
            body = body.substring(0, body.length() - 1);
        }
        long v = 0;
        boolean bad = body.isEmpty();
        for (int k = 0; k < body.length() && !bad; k++) {
            int d = Character.digit(body.charAt(k), radix);
            if (d < 0) bad = true;
            else if ((v = v * radix + d) > 0xFFFFFFFFL) {
                diag.error(p, "integer constant '" + src.substring(start, i) + "' does not fit in 32 bits");
                return new Token(Token.Kind.INT, src.substring(start, i), p, 0, false);
            }
        }
        if (bad) {
            diag.error(p, "malformed number '" + src.substring(start, i) + "'");
            v = 0;
        }
        if (radix == 10 && body.length() > 1 && body.charAt(0) == '0' && !bad) {
            diag.error(p, "octal constants are not supported; write '" + v + "' or use 0x");
        }
        return new Token(Token.Kind.INT, src.substring(start, i), p, v, unsigned || v > Integer.MAX_VALUE);
    }

    private Token charLit(Pos p) {
        int start = i++;
        StringBuilder sb = new StringBuilder();
        while (i < src.length() && src.charAt(i) != '\'' && src.charAt(i) != '\n') readChar(sb);
        if (i >= src.length() || src.charAt(i) != '\'') {
            diag.error(p, "unterminated character constant");
            return new Token(Token.Kind.CHAR, src.substring(start, i), p, 0, false);
        }
        i++;
        if (sb.length() != 1) diag.error(p, sb.isEmpty() ? "empty character constant" : "character constant must be exactly one byte");
        return new Token(Token.Kind.CHAR, src.substring(start, i), p, sb.isEmpty() ? 0 : sb.charAt(0), false);
    }

    private Token stringLit(Pos p) {
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < src.length() && src.charAt(i) != '"' && src.charAt(i) != '\n') readChar(sb);
        if (i >= src.length() || src.charAt(i) != '"') diag.error(p, "unterminated string literal");
        else i++;
        return new Token(Token.Kind.STRING, sb.toString(), p, 0, false);
    }

    /** Reads one source character or escape sequence, appending its byte(s). */
    private void readChar(StringBuilder sb) {
        char c = src.charAt(i);
        if (c != '\\') {
            int cp = src.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 0x80) sb.append((char) cp);
            else for (byte b : new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8)) sb.append((char) (b & 0xFF));
            return;
        }
        Pos p = pos(i);
        i++;
        char e = peek(0);
        i++;
        switch (e) {
            case 'n' -> sb.append('\n');
            case 't' -> sb.append('\t');
            case 'r' -> sb.append('\r');
            case '0' -> sb.append('\0');
            case 'a' -> sb.append((char) 7);
            case 'b' -> sb.append('\b');
            case 'f' -> sb.append('\f');
            case 'v' -> sb.append((char) 11);
            case 'e' -> sb.append((char) 27);
            case '\\', '\'', '"' -> sb.append(e);
            case 'x' -> {
                int v = 0, n = 0;
                while (n < 2 && Character.digit(peek(0), 16) >= 0) { v = v * 16 + Character.digit(peek(0), 16); i++; n++; }
                if (n == 0) diag.error(p, "\\x escape needs hexadecimal digits");
                sb.append((char) v);
            }
            default -> {
                if (e == '\n' || e == '\0') i--;
                diag.error(p, "unknown escape sequence '\\" + (e >= ' ' && e < 127 ? String.valueOf(e) : "?") + "'");
            }
        }
    }
}
