package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.logic.Value;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/** Splits Verilog source into tokens. Numbers are converted to four-state values here. */
final class Lexer {
    static final int MAX_SOURCE = 4 << 20, MAX_TOKENS = 1_000_000;

    enum Kind { ID, SYS, NUM, STR, OP, EOF }

    record Token(Kind kind, String text, int line, int col, Value value, boolean signed) {
        boolean is(String s) { return (kind == Kind.ID || kind == Kind.OP) && text.equals(s); }
    }

    private static final String[] OPS = {
        "<<<", ">>>", "===", "!==",
        "==", "!=", "<=", ">=", "<<", ">>", "&&", "||", "~&", "~|", "~^", "^~", "**", "+:", "-:",
        "+", "-", "*", "/", "%", "<", ">", "!", "~", "&", "|", "^", "?", ":", ";", ",", ".", "(", ")",
        "[", "]", "{", "}", "#", "@", "="};

    private final String file;
    private final String src;
    private int pos;
    private int line = 1;
    private int lineStart;

    private Lexer(String file, String src) {
        this.file = file;
        this.src = src;
    }

    static List<Token> lex(String file, String src) {
        if (src.length() > MAX_SOURCE) throw new HdlException(file, 1, 1, "source is larger than " + (MAX_SOURCE >> 20) + " MiB");
        return new Lexer(file, src).run();
    }

    private HdlException err(int l, int c, String msg) { return new HdlException(file, l, c, msg); }

    private int col() { return pos - lineStart + 1; }

    private char peek(int ahead) {
        int i = pos + ahead;
        return i < src.length() ? src.charAt(i) : '\0';
    }

    private void newline() {
        line++;
        lineStart = pos;
    }

    private void skipSpaceAndComments() {
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == '\n') {
                pos++;
                newline();
            } else if (Character.isWhitespace(c)) pos++;
            else if (c == '/' && peek(1) == '/') {
                while (pos < src.length() && src.charAt(pos) != '\n') pos++;
            } else if (c == '/' && peek(1) == '*') {
                int l = line, cl = col();
                pos += 2;
                while (!(peek(0) == '*' && peek(1) == '/')) {
                    if (pos >= src.length()) throw err(l, cl, "unterminated block comment");
                    if (src.charAt(pos++) == '\n') newline();
                }
                pos += 2;
            } else return;
        }
    }

    private List<Token> run() {
        List<Token> out = new ArrayList<>();
        while (true) {
            skipSpaceAndComments();
            int l = line, c = col();
            if (pos >= src.length()) {
                out.add(new Token(Kind.EOF, "end of file", l, c, null, false));
                return out;
            }
            if (out.size() >= MAX_TOKENS) throw err(l, c, "more than " + MAX_TOKENS + " tokens");
            char ch = src.charAt(pos);
            int start = pos;
            if (Character.isLetter(ch) || ch == '_') {
                while (pos < src.length() && isIdPart(src.charAt(pos))) pos++;
                out.add(new Token(Kind.ID, src.substring(start, pos), l, c, null, false));
            } else if (ch == '$') {
                pos++;
                while (pos < src.length() && isIdPart(src.charAt(pos))) pos++;
                if (pos == start + 1) throw err(l, c, "'$' must start a system task or function name");
                out.add(new Token(Kind.SYS, src.substring(start, pos), l, c, null, false));
            } else if (ch == '`') {
                pos++;
                while (pos < src.length() && isIdPart(src.charAt(pos))) pos++;
                String d = src.substring(start + 1, pos);
                if (!d.equals("timescale")) throw err(l, c, "compiler directive `" + d + " is not supported");
                while (pos < src.length() && src.charAt(pos) != '\n') pos++;
            } else if (ch == '"') out.add(string(l, c));
            else if (Character.isDigit(ch) || (ch == '\'' && isBase(pos + 1))) out.add(number(l, c));
            else {
                String op = null;
                for (String o : OPS) if (src.startsWith(o, pos)) { op = o; break; }
                if (op == null) throw err(l, c, "unexpected character '" + ch + "'");
                pos += op.length();
                out.add(new Token(Kind.OP, op, l, c, null, false));
            }
        }
    }

    private static boolean isIdPart(char c) { return Character.isLetterOrDigit(c) || c == '_' || c == '$'; }

    /** True if a base specifier ({@code s}? followed by b/o/d/h) starts at {@code i}. */
    private boolean isBase(int i) {
        char c = i < src.length() ? Character.toLowerCase(src.charAt(i)) : 0;
        if (c == 's') c = i + 1 < src.length() ? Character.toLowerCase(src.charAt(i + 1)) : 0;
        return c == 'b' || c == 'o' || c == 'd' || c == 'h';
    }

    private Token string(int l, int c) {
        StringBuilder sb = new StringBuilder();
        pos++;
        while (true) {
            if (pos >= src.length() || src.charAt(pos) == '\n') throw err(l, c, "unterminated string");
            char ch = src.charAt(pos++);
            if (ch == '"') break;
            if (ch != '\\') {
                sb.append(ch);
                continue;
            }
            char e = peek(0);
            pos++;
            switch (e) {
                case 'n' -> sb.append('\n');
                case 't' -> sb.append('\t');
                case '\\' -> sb.append('\\');
                case '"' -> sb.append('"');
                default -> {
                    if (e >= '0' && e <= '7') {
                        int v = e - '0';
                        for (int k = 0; k < 2 && peek(0) >= '0' && peek(0) <= '7'; k++) v = v * 8 + (src.charAt(pos++) - '0');
                        sb.append((char) (v & 0xFF));
                    } else throw err(line, col() - 2, "unknown escape sequence \\" + e);
                }
            }
        }
        return new Token(Kind.STR, sb.toString(), l, c, null, false);
    }

    private Token number(int l, int c) {
        int start = pos;
        String size = null;
        if (Character.isDigit(src.charAt(pos))) {
            while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '_')) pos++;
            size = src.substring(start, pos).replace("_", "");
            if (pos < src.length() && (src.charAt(pos) == '.' && Character.isDigit(peek(1)) || Character.toLowerCase(src.charAt(pos)) == 'e' && Character.isDigit(peek(1))))
                throw err(l, c, "real numbers are not supported");
            int save = pos, saveLine = line, saveStart = lineStart;
            skipSpaceAndComments();
            if (!(peek(0) == '\'' && isBase(pos + 1))) {
                pos = save;
                line = saveLine;
                lineStart = saveStart;
                BigInteger v = decimal(size, l, c);
                int w = v.bitLength() <= 32 ? 32 : 64;
                return new Token(Kind.NUM, src.substring(start, pos), l, c, Value.of(w, v.longValue()), true);
            }
        }
        pos++; // the quote
        boolean signed = false;
        if (Character.toLowerCase(peek(0)) == 's') {
            signed = true;
            pos++;
        }
        char base = Character.toLowerCase(src.charAt(pos++));
        skipSpaceAndComments();
        int ds = pos;
        while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '_' || src.charAt(pos) == '?')) pos++;
        String digits = src.substring(ds, pos).replace("_", "");
        if (digits.isEmpty()) throw err(l, c, "missing digits after base '" + base + "'");
        int width = -1;
        if (size != null) {
            if (size.length() > 4 || Integer.parseInt(size) > Value.MAX_WIDTH) throw err(l, c, "literal size " + size + " exceeds the 64-bit limit");
            width = Integer.parseInt(size);
            if (width == 0) throw err(l, c, "literal size must be at least 1");
        }
        Value v = based(base, digits, width, l, c);
        return new Token(Kind.NUM, src.substring(start, pos), l, c, v, signed);
    }

    /** Parses decimal digits, rejecting values over 64 bits before doing any big-number work. */
    private BigInteger decimal(String digits, int l, int c) {
        int i = 0;
        while (i < digits.length() - 1 && digits.charAt(i) == '0') i++;
        BigInteger v = digits.length() - i > 20 ? null : new BigInteger(digits.substring(i));
        if (v == null || v.bitLength() > 64) throw err(l, c, "integer literal does not fit in 64 bits");
        return v;
    }

    /** Converts based digits; {@code width} -1 means unsized (32 bits, or 64 when more digits are given). */
    private Value based(char base, String digits, int width, int l, int c) {
        char first = Character.toLowerCase(digits.charAt(0));
        boolean fillUnknown = first == 'x' || first == 'z' || first == '?';
        long val = 0, unk = 0;
        int bits;
        if (base == 'd') {
            if (fillUnknown) {
                if (digits.length() != 1) throw err(l, c, "a decimal literal with x or z must have a single digit");
                bits = 1;
                unk = 1;
                val = first == 'x' ? 1 : 0;
            } else {
                for (char d : digits.toCharArray()) if (!Character.isDigit(d)) throw err(l, c, "invalid decimal digit '" + d + "'");
                BigInteger b = decimal(digits, l, c);
                bits = Math.max(1, b.bitLength());
                val = b.longValue();
            }
        } else {
            int per = base == 'b' ? 1 : base == 'o' ? 3 : 4;
            bits = 0;
            for (char d0 : digits.toCharArray()) {
                char d = Character.toLowerCase(d0);
                long m = (1L << per) - 1, dv, du;
                if (d == 'x') { dv = m; du = m; }
                else if (d == 'z' || d == '?') { dv = 0; du = m; }
                else {
                    int x = Character.digit(d, 16);
                    if (x < 0 || x >= (1 << per)) throw err(l, c, "invalid digit '" + d0 + "' for base " + base);
                    dv = x;
                    du = 0;
                }
                val = val << per | dv;
                unk = unk << per | du;
                bits += per;
            }
        }
        int w = width > 0 ? width : bits <= 32 ? 32 : 64;
        if (fillUnknown && w > bits && bits < 64) {
            long hi = ~Value.mask(bits);
            unk |= hi;
            if (first == 'x') val |= hi;
        }
        return Value.raw(w, val, unk);
    }
}
