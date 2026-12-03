package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.hdl.Ast.Expr;
import io.github.alenewport.silicon.hdl.Ast.Str;
import io.github.alenewport.silicon.hdl.Ast.SysCall;
import io.github.alenewport.silicon.hdl.ExprCompiler.Ev;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.util.ArrayList;
import java.util.List;

/** {@code $display}-style formatting: %b %o %h %x %d %t %c %s %m %% with optional widths. */
final class Display {
    private Display() { }

    /** A format string ({@code text} non-null) or a value with its self-determined signedness. */
    record Arg(String text, Ev ev, boolean signed, boolean isTime) { }

    static List<Arg> compile(ExprCompiler c, List<Expr> args) {
        List<Arg> out = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            Expr e = args.get(i);
            if (e instanceof Str s) {
                int specs = countSpecs(c, s);
                int avail = args.size() - i - 1;
                if (specs > avail) throw c.err(s.pos(), "format needs " + specs + " argument(s) but " + avail + " follow");
                out.add(new Arg(s.text(), null, false, false));
                for (int k = 0; k < specs; k++) {
                    Expr a = args.get(++i);
                    out.add(a instanceof Str t ? new Arg(t.text(), null, false, false) : value(c, a));
                }
            } else out.add(value(c, e));
        }
        return out;
    }

    private static Arg value(ExprCompiler c, Expr e) {
        return new Arg(null, c.self(e), c.type(e).signed(), e instanceof SysCall s && s.name().equals("$time"));
    }

    private static int countSpecs(ExprCompiler c, Str s) {
        String f = s.text();
        int n = 0;
        for (int i = 0; i < f.length(); i++) {
            if (f.charAt(i) != '%') continue;
            i++;
            while (i < f.length() && Character.isDigit(f.charAt(i))) i++;
            if (i >= f.length()) throw c.err(s.pos(), "format string ends with '%'");
            char k = Character.toLowerCase(f.charAt(i));
            if ("bohxdtcs".indexOf(k) >= 0) n++;
            else if (k != '%' && k != 'm') throw c.err(s.pos(), "unsupported format specifier %" + f.charAt(i));
        }
        return n;
    }

    static String format(List<Arg> args, Simulator sim, String scope) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < args.size()) {
            Arg a = args.get(i++);
            if (a.text == null) {
                Value v = a.ev.eval(sim);
                out.append(decimal(v, a.signed, -1));
                continue;
            }
            String f = a.text;
            for (int k = 0; k < f.length(); k++) {
                char ch = f.charAt(k);
                if (ch != '%') {
                    out.append(ch);
                    continue;
                }
                k++;
                int ws = k;
                while (Character.isDigit(f.charAt(k))) k++;
                int width = k > ws ? Integer.parseInt(f.substring(ws, Math.min(k, ws + 4))) : -1;
                char spec = Character.toLowerCase(f.charAt(k));
                if (spec == '%') { out.append('%'); continue; }
                if (spec == 'm') { out.append(scope); continue; }
                Arg arg = args.get(i++);
                if (arg.text != null) {
                    out.append(arg.text);
                    continue;
                }
                Value v = arg.ev.eval(sim);
                out.append(switch (spec) {
                    case 'b' -> radix(v, 1, width == 0);
                    case 'o' -> radix(v, 3, width == 0);
                    case 'h', 'x' -> radix(v, 4, width == 0);
                    case 'd' -> decimal(v, arg.signed, width);
                    case 't' -> pad(decimal(v, false, 0), width < 0 ? 20 : width);
                    case 'c' -> String.valueOf((char) (v.val() & 0xFF));
                    default -> text(v);
                });
            }
        }
        return out.toString();
    }

    static String radix(Value v, int k, boolean strip) {
        int w = v.width(), n = (w + k - 1) / k;
        StringBuilder sb = new StringBuilder(n);
        for (int d = n - 1; d >= 0; d--) {
            int lo = d * k, bits = Math.min(k, w - lo);
            long m = (1L << bits) - 1, dv = v.val() >>> lo & m, du = v.unk() >>> lo & m;
            if (du == 0) sb.append(Character.forDigit((int) dv, 16));
            else if (du == m && dv == m) sb.append('x');
            else if (du == m && dv == 0) sb.append('z');
            else sb.append((dv & du) != 0 ? 'X' : 'Z');
        }
        if (strip) while (sb.length() > 1 && sb.charAt(0) == '0') sb.deleteCharAt(0);
        return sb.toString();
    }

    /** Decimal text padded like Verilog's %d: {@code width} -1 = automatic, 0 = none. */
    static String decimal(Value v, boolean signed, int width) {
        int w = v.width();
        String s;
        if (!v.isFullyKnown()) {
            long m = Value.mask(w);
            if (v.unk() == m) s = v.val() == m ? "x" : v.val() == 0 ? "z" : "X";
            else s = (v.val() & v.unk()) != 0 ? "X" : "Z";
        } else s = signed ? Long.toString(v.asSigned()) : Long.toUnsignedString(v.val());
        if (width < 0) width = Long.toUnsignedString(Value.mask(w)).length() + (signed ? 1 : 0);
        return pad(s, width);
    }

    private static String pad(String s, int width) {
        return s.length() >= width ? s : " ".repeat(width - s.length()) + s;
    }

    private static String text(Value v) {
        StringBuilder sb = new StringBuilder();
        for (int lo = (v.width() - 1) / 8 * 8; lo >= 0; lo -= 8) {
            char ch = (char) (v.val() >>> lo & 0xFF);
            if (ch != 0 || sb.length() > 0) sb.append(ch);
        }
        return sb.toString();
    }
}
