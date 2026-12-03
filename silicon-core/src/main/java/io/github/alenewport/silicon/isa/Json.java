package io.github.alenewport.silicon.isa;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small strict JSON reader that remembers the line and column of every value, and of every
 * character inside strings, so schema diagnostics can point into semantics text. Gson's reader
 * does not expose positions, hence this class.
 */
final class Json {
    /** Any JSON value with its 1-based source position. */
    sealed interface Node permits Obj, Arr, Str, Num, Lit {
        int line();

        int col();

        default String kind() {
            return switch (this) {
                case Obj o -> "object";
                case Arr a -> "array";
                case Str s -> "string";
                case Num n -> "number";
                case Lit l -> l.value == null ? "null" : "boolean";
            };
        }
    }

    /** Object; {@code keys} holds the key strings (for positions). Member order is preserved. */
    record Obj(int line, int col, Map<String, Node> members, Map<String, Str> keys) implements Node { }

    record Arr(int line, int col, List<Node> items) implements Node { }

    /** String value; {@code lines[i]}/{@code cols[i]} locate character {@code i} in the source. */
    record Str(int line, int col, String value, int[] lines, int[] cols) implements Node {
        int lineAt(int i) { return i < lines.length ? lines[i] : line; }

        int colAt(int i) {
            if (i < cols.length) return cols[i];
            return cols.length == 0 ? col + 1 : cols[cols.length - 1] + 1;
        }
    }

    record Num(int line, int col, String text) implements Node { }

    /** true, false or null (value is then Boolean.TRUE, Boolean.FALSE or null). */
    record Lit(int line, int col, Boolean value) implements Node { }

    /** Syntax error with position. */
    static final class ParseError extends Exception {
        private static final long serialVersionUID = 1L;
        final int line, col;

        ParseError(int line, int col, String msg) {
            super(msg);
            this.line = line;
            this.col = col;
        }
    }

    private static final int MAX_DEPTH = 64;

    private final String s;
    private int pos, line = 1, lineStart;

    private Json(String s) { this.s = s; }

    static Node parse(String text) throws ParseError {
        Json p = new Json(text);
        p.ws();
        Node n = p.value(0);
        p.ws();
        if (p.pos < p.s.length()) throw p.err("unexpected text after the JSON value");
        return n;
    }

    private int col() { return pos - lineStart + 1; }

    private ParseError err(String msg) { return new ParseError(line, col(), msg); }

    private void ws() {
        while (pos < s.length()) {
            char c = s.charAt(pos);
            if (c == '\n') { pos++; line++; lineStart = pos; }
            else if (c == ' ' || c == '\t' || c == '\r') pos++;
            else break;
        }
    }

    private Node value(int depth) throws ParseError {
        if (depth > MAX_DEPTH) throw err("nesting deeper than " + MAX_DEPTH);
        if (pos >= s.length()) throw err("unexpected end of input");
        char c = s.charAt(pos);
        int l = line, co = col();
        switch (c) {
            case '{' -> {
                pos++;
                Map<String, Node> members = new LinkedHashMap<>();
                Map<String, Str> keys = new LinkedHashMap<>();
                ws();
                if (peek('}')) { pos++; return new Obj(l, co, members, keys); }
                while (true) {
                    ws();
                    if (!peek('"')) throw err("expected a string key");
                    Str k = string();
                    if (members.containsKey(k.value)) throw new ParseError(k.line, k.col, "duplicate key \"" + k.value + "\"");
                    ws();
                    expect(':');
                    ws();
                    members.put(k.value, value(depth + 1));
                    keys.put(k.value, k);
                    ws();
                    if (peek(',')) { pos++; continue; }
                    expect('}');
                    return new Obj(l, co, members, keys);
                }
            }
            case '[' -> {
                pos++;
                List<Node> items = new ArrayList<>();
                ws();
                if (peek(']')) { pos++; return new Arr(l, co, items); }
                while (true) {
                    ws();
                    items.add(value(depth + 1));
                    ws();
                    if (peek(',')) { pos++; continue; }
                    expect(']');
                    return new Arr(l, co, items);
                }
            }
            case '"' -> { return string(); }
            default -> {
                if (c == '-' || (c >= '0' && c <= '9')) return number();
                for (String w : new String[]{"true", "false", "null"})
                    if (s.startsWith(w, pos)) {
                        pos += w.length();
                        return new Lit(l, co, w.equals("null") ? null : Boolean.valueOf(w.equals("true")));
                    }
                throw err("unexpected character '" + c + "'");
            }
        }
    }

    private boolean peek(char c) { return pos < s.length() && s.charAt(pos) == c; }

    private void expect(char c) throws ParseError {
        if (!peek(c)) throw err(pos >= s.length() ? "unexpected end of input, expected '" + c + "'" : "expected '" + c + "'");
        pos++;
    }

    private Str string() throws ParseError {
        int l = line, co = col();
        pos++;
        StringBuilder sb = new StringBuilder();
        List<Integer> cols = new ArrayList<>();
        while (true) {
            if (pos >= s.length()) throw new ParseError(l, co, "unterminated string");
            char c = s.charAt(pos);
            int at = col();
            if (c == '"') { pos++; break; }
            if (c == '\n' || c < 0x20) throw err("control character in string (use \\n)");
            if (c == '\\') {
                if (pos + 1 >= s.length()) throw err("unterminated escape");
                char e = s.charAt(pos + 1);
                pos += 2;
                switch (e) {
                    case '"', '\\', '/' -> sb.append(e);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (pos + 4 > s.length()) throw err("bad \\u escape");
                        try {
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                        } catch (NumberFormatException ex) {
                            throw err("bad \\u escape");
                        }
                        pos += 4;
                    }
                    default -> throw err("bad escape \\" + e);
                }
            } else {
                sb.append(c);
                pos++;
            }
            cols.add(at);
        }
        int[] cs = new int[cols.size()], ls = new int[cols.size()];
        for (int i = 0; i < cs.length; i++) { cs[i] = cols.get(i); ls[i] = l; }
        return new Str(l, co, sb.toString(), ls, cs);
    }

    private Num number() throws ParseError {
        int l = line, co = col(), start = pos;
        if (peek('-')) pos++;
        if (pos >= s.length() || !Character.isDigit(s.charAt(pos))) throw err("bad number");
        while (pos < s.length() && "0123456789.eE+-".indexOf(s.charAt(pos)) >= 0) pos++;
        return new Num(l, co, s.substring(start, pos));
    }
}
