package io.github.alenewport.silicon.isa;

import io.github.alenewport.silicon.isa.IsaSpec.Endian;
import io.github.alenewport.silicon.isa.IsaSpec.Field;
import io.github.alenewport.silicon.isa.IsaSpec.FieldKind;
import io.github.alenewport.silicon.isa.IsaSpec.Format;
import io.github.alenewport.silicon.isa.IsaSpec.Instruction;
import io.github.alenewport.silicon.isa.IsaSpec.Register;
import io.github.alenewport.silicon.isa.IsaSpec.RegisterFile;
import io.github.alenewport.silicon.isa.IsaSpec.Role;
import io.github.alenewport.silicon.isa.Json.Arr;
import io.github.alenewport.silicon.isa.Json.Node;
import io.github.alenewport.silicon.isa.Json.Num;
import io.github.alenewport.silicon.isa.Json.Obj;
import io.github.alenewport.silicon.isa.Json.Str;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Reads and strictly validates ISA schemas written in JSON (format: docs/isa-designer.md). */
public final class IsaLoader {
    /** Outcome of {@link #parse}: the spec (null when there are errors) and all diagnostics. */
    public record Result(IsaSpec spec, List<Diagnostic> diagnostics) {
        public boolean ok() { return spec != null; }
    }

    /** Identifiers of the ISAs shipped as resources under {@code silicon/isa/}. */
    public static final List<String> BUNDLED = List.of("nibble4", "byte8", "word16");

    static final long MAX_MEMORY_CELLS = 1L << 20;
    static final int MAX_INSTRUCTIONS = 4096;
    private static final Set<String> RESERVED = Set.of("if", "else", "halt", "let", "push", "pop", "M", "M2", "M4", "M8",
            "zext", "sext", "carry", "borrow", "vadd", "vsub", "slt", "sle", "sgt", "sge", "sra", "cat");

    private final List<Diagnostic> diags = new ArrayList<>();

    private IsaLoader() { }

    /** Parses and validates; never throws for bad input. */
    public static Result parse(String json) {
        IsaLoader l = new IsaLoader();
        IsaSpec spec = null;
        try {
            spec = l.build(Json.parse(json));
        } catch (Json.ParseError e) {
            l.diags.add(Diagnostic.error(e.line, e.col, "JSON syntax: " + e.getMessage()));
        }
        boolean errors = l.diags.stream().anyMatch(Diagnostic::isError);
        return new Result(errors ? null : spec, List.copyOf(l.diags));
    }

    /** Parses and validates, throwing {@link IsaException} with all diagnostics on error. */
    public static IsaSpec load(String json) {
        Result r = parse(json);
        if (!r.ok()) throw new IsaException(r.diagnostics());
        return r.spec();
    }

    /** Loads a bundled ISA by id ({@link #BUNDLED}). */
    public static IsaSpec bundled(String id) {
        if (!BUNDLED.contains(id)) throw new IllegalArgumentException("no bundled ISA '" + id + "'; have " + BUNDLED);
        return load(resource(id + ".json"));
    }

    /** Reads a text resource under {@code silicon/isa/}, e.g. {@code examples/nibble4-fib.asm}. */
    public static String resource(String path) {
        try (InputStream in = IsaLoader.class.getResourceAsStream("/silicon/isa/" + path)) {
            if (in == null) throw new IllegalArgumentException("no resource silicon/isa/" + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- helpers

    private void err(Node n, String msg) { diags.add(Diagnostic.error(n.line(), n.col(), msg)); }

    private void err(int line, int col, String msg) { diags.add(Diagnostic.error(line, col, msg)); }

    private Obj obj(Node n, String what) {
        if (n instanceof Obj o) return o;
        err(n, what + " must be an object, not " + n.kind());
        return null;
    }

    private void keys(Obj o, String what, String... allowed) {
        List<String> ok = List.of(allowed);
        for (Map.Entry<String, Str> k : o.keys().entrySet())
            if (!ok.contains(k.getKey())) err(k.getValue(), "unknown key \"" + k.getKey() + "\" in " + what + " (allowed: " + String.join(", ", ok) + ")");
    }

    private Node required(Obj o, String key, String what) {
        Node n = o.members().get(key);
        if (n == null) err(o, what + " is missing \"" + key + "\"");
        return n;
    }

    private String string(Obj o, String key, String what, boolean req) {
        Node n = req ? required(o, key, what) : o.members().get(key);
        if (n == null) return null;
        if (n instanceof Str s) return s.value();
        err(n, what + " \"" + key + "\" must be a string");
        return null;
    }

    private Long integer(Node n, String what, long min, long max) {
        if (!(n instanceof Num num)) {
            err(n, what + " must be an integer");
            return null;
        }
        long v;
        try {
            v = Long.parseLong(num.text());
        } catch (NumberFormatException e) {
            err(n, what + " must be an integer, not " + num.text());
            return null;
        }
        if (v < min || v > max) {
            err(n, what + " is " + v + " but must be between " + min + " and " + max);
            return null;
        }
        return v;
    }

    private int integer(Obj o, String key, String what, long min, long max, int def, boolean req) {
        Node n = req ? required(o, key, what) : o.members().get(key);
        if (n == null) return def;
        Long v = integer(n, what + " \"" + key + "\"", min, max);
        return v == null ? def : (int) (long) v;
    }

    private List<Node> array(Obj o, String key, String what, boolean req) {
        Node n = req ? required(o, key, what) : o.members().get(key);
        if (n == null) return List.of();
        if (n instanceof Arr a) return a.items();
        err(n, what + " \"" + key + "\" must be an array");
        return List.of();
    }

    private boolean ident(Node at, String s, String what) {
        if (s != null && s.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            if (RESERVED.contains(s)) {
                err(at, what + " '" + s + "' is a reserved word of the semantics language");
                return false;
            }
            return true;
        }
        err(at, what + " '" + s + "' is not a valid identifier");
        return false;
    }

    // ---- schema

    private IsaSpec build(Node rootNode) {
        Obj root = obj(rootNode, "the ISA schema");
        if (root == null) return null;
        keys(root, "the ISA schema", "name", "id", "description", "wordSize", "dataWidth", "addressWidth", "endianness",
                "memory", "registers", "registerFile", "formats", "instructions");
        String name = string(root, "name", "the ISA", true);
        String id = string(root, "id", "the ISA", true);
        if (id != null && !id.matches("[a-z][a-z0-9_-]*")) err(root.members().get("id"), "id '" + id + "' must be lower-case letters, digits, '-' or '_'");
        String description = string(root, "description", "the ISA", false);
        int wordSize = integer(root, "wordSize", "the ISA", 4, 64, 8, true);
        Node ws = root.members().get("wordSize");
        if (ws != null && !List.of(4, 8, 16, 32, 64).contains(wordSize)) err(ws, "wordSize must be 4, 8, 16, 32 or 64");
        int dataWidth = integer(root, "dataWidth", "the ISA", 1, 64, wordSize, false);
        int addressWidth = integer(root, "addressWidth", "the ISA", 1, 64, 16, true);
        Endian endian = Endian.LITTLE;
        String e = string(root, "endianness", "the ISA", false);
        if (e != null) {
            switch (e) {
                case "little" -> endian = Endian.LITTLE;
                case "big" -> endian = Endian.BIG;
                default -> err(root.members().get("endianness"), "endianness must be \"little\" or \"big\"");
            }
        }
        long cells = 256;
        int cellBits = 8;
        Node mn = required(root, "memory", "the ISA");
        Obj mem = mn == null ? null : obj(mn, "memory");
        if (mem != null) {
            keys(mem, "memory", "cells", "cellBits");
            cellBits = integer(mem, "cellBits", "memory", 1, 64, 8, true);
            Node cn = required(mem, "cells", "memory");
            Long c = cn == null ? null : integer(cn, "memory \"cells\"", 1, MAX_MEMORY_CELLS);
            if (c != null) {
                cells = c;
                if (addressWidth < 64 && cells > (1L << addressWidth))
                    err(cn, "memory has " + cells + " cells but " + addressWidth + "-bit addresses reach only " + (1L << addressWidth));
            }
        }

        Map<String, Node> globals = new HashMap<>();
        List<Register> registers = registers(root, addressWidth, globals);
        RegisterFile rf = registerFile(root, globals);
        List<Format> formats = new ArrayList<>();
        Map<String, Obj> formatNodes = new LinkedHashMap<>();
        for (Node fn : array(root, "formats", "the ISA", true)) {
            Format f = format(fn, cellBits, globals, rf, formats);
            if (f != null) {
                formats.add(f);
                formatNodes.put(f.name(), (Obj) fn);
            }
        }
        List<Instruction> instructions = new ArrayList<>();
        IsaSpec spec = new IsaSpec(name, id, description, wordSize, dataWidth, addressWidth, endian, cells, cellBits,
                registers, rf, formats, instructions);
        List<Node> ins = array(root, "instructions", "the ISA", true);
        if (ins.isEmpty() && root.members().containsKey("instructions")) err(root.members().get("instructions"), "an ISA needs at least one instruction");
        if (ins.size() > MAX_INSTRUCTIONS) {
            err(root.members().get("instructions"), "too many instructions (max " + MAX_INSTRUCTIONS + ")");
            return null;
        }
        for (Node in : ins) {
            Instruction i = instruction(in, spec, formats);
            if (i != null) instructions.add(i);
        }
        checkAmbiguity(spec, instructions);
        return spec;
    }

    private void claim(Map<String, Node> globals, String n, Node at, String what) {
        Node prev = globals.putIfAbsent(n, at);
        if (prev != null) err(at, what + " '" + n + "' is already defined at line " + prev.line());
    }

    private List<Register> registers(Obj root, int addressWidth, Map<String, Node> globals) {
        List<Register> out = new ArrayList<>();
        boolean flagsSeen = false;
        for (Node rn : array(root, "registers", "the ISA", true)) {
            Obj r = obj(rn, "a register");
            if (r == null) continue;
            keys(r, "a register", "name", "width", "role", "flags");
            String n = string(r, "name", "a register", true);
            int width = integer(r, "width", "register " + n, 1, 64, 8, true);
            String roleText = string(r, "role", "register " + n, false);
            Role role = Role.NONE;
            if (roleText != null) {
                switch (roleText) {
                    case "pc" -> role = Role.PC;
                    case "sp" -> role = Role.SP;
                    case "flags" -> role = Role.FLAGS;
                    default -> err(r.members().get("role"), "role must be \"pc\", \"sp\" or \"flags\"");
                }
            }
            if ((role == Role.PC || role == Role.SP) && width != addressWidth)
                err(r.members().get("width"), "the " + roleText + " register must be addressWidth (" + addressWidth + ") bits wide");
            for (Register o : out)
                if (role != Role.NONE && o.role() == role) err(rn, "only one register may have role \"" + roleText + "\"");
            Map<String, Integer> flags = new LinkedHashMap<>();
            Node fn = r.members().get("flags");
            if (fn != null) {
                if (role != Role.FLAGS) err(fn, "\"flags\" is only allowed on the register with role \"flags\"");
                Obj fo = obj(fn, "flags");
                if (fo != null) {
                    Map<Long, String> bits = new HashMap<>();
                    for (Map.Entry<String, Node> f : fo.members().entrySet()) {
                        Str key = fo.keys().get(f.getKey());
                        if (!ident(key, f.getKey(), "flag")) continue;
                        Long b = integer(f.getValue(), "bit of flag " + f.getKey(), 0, width - 1);
                        if (b == null) continue;
                        String dup = bits.put(b, f.getKey());
                        if (dup != null) err(f.getValue(), "flags " + dup + " and " + f.getKey() + " share bit " + b);
                        claim(globals, f.getKey(), key, "flag");
                        flags.put(f.getKey(), (int) (long) b);
                    }
                }
            } else if (role == Role.FLAGS) flagsSeen = true;
            if (n == null || !ident(r.members().get("name"), n, "register name")) continue;
            claim(globals, n, r.members().get("name"), "name");
            out.add(new Register(n, width, role, flags));
        }
        if (out.stream().noneMatch(r -> r.role() == Role.PC)) err(root, "one register must have role \"pc\"");
        if (flagsSeen) err(root, "the flags register needs a \"flags\" object naming its bits");
        return out;
    }

    private RegisterFile registerFile(Obj root, Map<String, Node> globals) {
        Node n = root.members().get("registerFile");
        if (n == null || n instanceof Json.Lit l && l.value() == null) return null;
        Obj o = obj(n, "registerFile");
        if (o == null) return null;
        keys(o, "registerFile", "name", "count", "width", "names");
        String name = string(o, "name", "registerFile", true);
        int count = integer(o, "count", "registerFile", 1, 256, 1, true);
        int width = integer(o, "width", "registerFile", 1, 64, 8, true);
        if (name == null || !ident(o.members().get("name"), name, "register file name")) return null;
        claim(globals, name, o.members().get("name"), "name");
        List<String> names = new ArrayList<>();
        List<Node> given = array(o, "names", "registerFile", false);
        if (o.members().containsKey("names") && given.size() != count)
            err(o.members().get("names"), "registerFile has " + count + " registers but " + given.size() + " names");
        Set<String> lower = new java.util.HashSet<>();
        for (int i = 0; i < count; i++) {
            String rn = name.toLowerCase(Locale.ROOT) + i;
            Node at = o;
            if (i < given.size()) {
                at = given.get(i);
                rn = at instanceof Str s ? s.value() : null;
                if (rn == null) { err(at, "register names must be strings"); rn = "?" + i; }
            }
            if (ident(at, rn, "register name")) {
                if (!lower.add(rn.toLowerCase(Locale.ROOT))) err(at, "register name '" + rn + "' is used twice (names are case-insensitive)");
                claim(globals, rn, at, "name");
            }
            names.add(rn);
        }
        return new RegisterFile(name, count, width, names);
    }

    private Format format(Node fn, int cellBits, Map<String, Node> globals, RegisterFile rf, List<Format> done) {
        Obj f = obj(fn, "a format");
        if (f == null) return null;
        keys(f, "a format", "name", "length", "fields");
        String name = string(f, "name", "a format", true);
        int length = integer(f, "length", "format " + name, 1, 64, cellBits, true);
        if (length % cellBits != 0) err(f.members().get("length"), "format length " + length + " is not a multiple of the " + cellBits + "-bit memory cell");
        if (name == null || !ident(f.members().get("name"), name, "format name")) return null;
        for (Format o : done) if (o.name().equals(name)) err(f.members().get("name"), "duplicate format '" + name + "'");
        List<Field> fields = new ArrayList<>();
        long used = 0;
        for (Node n : array(f, "fields", "format " + name, true)) {
            Obj o = obj(n, "a field");
            if (o == null) continue;
            keys(o, "a field", "name", "bits", "kind", "scale");
            String fname = string(o, "name", "a field", true);
            String bits = string(o, "bits", "field " + fname, true);
            String kindText = string(o, "kind", "field " + fname, true);
            if (fname == null || bits == null || kindText == null || !ident(o.members().get("name"), fname, "field name")) continue;
            Node gl = globals.get(fname);
            if (gl != null) err(o.members().get("name"), "field '" + fname + "' has the same name as a register or flag (line " + gl.line() + ")");
            if (fields.stream().anyMatch(x -> x.name().equals(fname))) err(o.members().get("name"), "duplicate field '" + fname + "' in format " + name);
            var m = java.util.regex.Pattern.compile("(\\d+)(?::(\\d+))?").matcher(bits);
            if (!m.matches()) { err(o.members().get("bits"), "bits must look like \"7:4\" (hi:lo) or \"3\""); continue; }
            int hi = Integer.parseInt(m.group(1)), lo = m.group(2) == null ? hi : Integer.parseInt(m.group(2));
            if (lo > hi) { err(o.members().get("bits"), "bit range " + bits + " must be written hi:lo"); continue; }
            if (hi >= length) { err(o.members().get("bits"), "bits " + bits + " exceed the " + length + "-bit format"); continue; }
            FieldKind kind;
            try {
                kind = FieldKind.valueOf(kindText.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                err(o.members().get("kind"), "kind must be one of opcode, register, uimm, simm, imm, pcrel");
                continue;
            }
            if (kind == FieldKind.REGISTER && rf == null) err(o.members().get("kind"), "register fields need a registerFile");
            int scale = integer(o, "scale", "field " + fname, 1, 1 << 16, 1, false);
            if (o.members().containsKey("scale") && kind != FieldKind.PCREL) err(o.members().get("scale"), "\"scale\" only applies to pcrel fields");
            Field fld = new Field(fname, lo, hi - lo + 1, kind, scale);
            if ((used & fld.mask()) != 0) {
                for (Field x : fields)
                    if ((x.mask() & fld.mask()) != 0) err(o.members().get("bits"), "field '" + fname + "' overlaps field '" + x.name() + "'");
            }
            used |= fld.mask();
            fields.add(fld);
        }
        return new Format(name, length, List.copyOf(fields));
    }

    /** Source text plus the position of each character, for semantics diagnostics. */
    private record Src(String text, int[] lines, int[] cols, Node at) {
        static Src of(Str s) { return new Src(s.value(), s.lines(), s.cols(), s); }
    }

    private Src source(Node n, String what) {
        if (n instanceof Str s) return Src.of(s);
        if (n instanceof Arr a) {
            StringBuilder sb = new StringBuilder();
            List<int[]> pos = new ArrayList<>();
            for (Node item : a.items()) {
                if (!(item instanceof Str s)) { err(item, what + " lines must be strings"); return null; }
                if (!sb.isEmpty()) { sb.append('\n'); pos.add(new int[]{s.line(), s.col()}); }
                sb.append(s.value());
                for (int i = 0; i < s.value().length(); i++) pos.add(new int[]{s.lineAt(i), s.colAt(i)});
            }
            int[] ls = new int[pos.size()], cs = new int[pos.size()];
            for (int i = 0; i < ls.length; i++) { ls[i] = pos.get(i)[0]; cs[i] = pos.get(i)[1]; }
            return new Src(sb.toString(), ls, cs, n);
        }
        err(n, what + " must be a string or an array of strings");
        return null;
    }

    private void errAt(Src src, int off, String msg) {
        if (off < src.lines.length) err(src.lines[off], src.cols[off], msg);
        else if (src.lines.length > 0) err(src.lines[src.lines.length - 1], src.cols[src.cols.length - 1] + 1, msg);
        else err(src.at, msg);
    }

    private Instruction instruction(Node in, IsaSpec spec, List<Format> formats) {
        Obj o = obj(in, "an instruction");
        if (o == null) return null;
        keys(o, "an instruction", "mnemonic", "format", "fixed", "syntax", "semantics", "micro", "cycles", "description");
        String mn = string(o, "mnemonic", "an instruction", true);
        if (mn != null && !mn.matches("[A-Za-z_][A-Za-z0-9_.]*")) { err(o.members().get("mnemonic"), "mnemonic '" + mn + "' is not a valid name"); mn = null; }
        String what = "instruction " + mn;
        String fname = string(o, "format", what, true);
        String syntax = string(o, "syntax", what, false);
        if (syntax == null) syntax = "";
        String description = string(o, "description", what, false);
        Node semN = o.members().get("semantics"), microN = o.members().get("micro");
        if (semN == null && microN == null) err(o, what + " needs \"semantics\" or \"micro\"");
        if (semN != null && microN != null) err(microN, what + " may have \"semantics\" or \"micro\", not both");
        if (microN != null && o.members().containsKey("cycles")) err(o.members().get("cycles"), "a microcoded instruction takes one cycle per micro-op; remove \"cycles\"");
        int cycles = integer(o, "cycles", what, 1, 1000, 1, false);
        if (mn == null || fname == null) return null;
        Format format = null;
        for (Format f : formats) if (f.name().equals(fname)) format = f;
        if (format == null) { err(o.members().get("format"), "unknown format '" + fname + "'"); return null; }

        int before = diags.size();
        Map<String, Long> fixed = new LinkedHashMap<>();
        Node fx = o.members().get("fixed");
        if (fx != null) {
            Obj fo = obj(fx, "fixed");
            if (fo != null) {
                for (Map.Entry<String, Node> e : fo.members().entrySet()) {
                    Field f = format.field(e.getKey());
                    if (f == null) { err(fo.keys().get(e.getKey()), "format " + fname + " has no field '" + e.getKey() + "'"); continue; }
                    fixed.put(f.name(), 0L); // placeholder so a bad value does not cascade into "not fixed" errors
                    Long v = integer(e.getValue(), "fixed value of " + f.name(), 0, Long.MAX_VALUE);
                    if (v == null) continue;
                    if (f.width() < 63 && v >= (1L << f.width())) { err(e.getValue(), "value " + v + " does not fit the " + f.width() + "-bit field '" + f.name() + "'"); continue; }
                    if (f.kind() == FieldKind.REGISTER && spec.registerFile != null && v >= spec.registerFile.count())
                        err(e.getValue(), "register " + v + " does not exist (" + spec.registerFile.count() + " registers)");
                    fixed.put(f.name(), v);
                }
            }
        }
        for (Field f : format.fields())
            if (f.kind() == FieldKind.OPCODE && !fixed.containsKey(f.name())) err(o, what + " must fix opcode field '" + f.name() + "'");

        Node synNode = o.members().get("syntax");
        List<Lexer.Tok> toks = List.of();
        try {
            toks = Lexer.lex(syntax, false);
        } catch (Lexer.Error ex) {
            err(synNode, "syntax: " + ex.getMessage());
        }
        Map<String, Integer> seen = new HashMap<>();
        for (Lexer.Tok t : toks) {
            if (t.kind() == Lexer.Kind.NUM || t.kind() == Lexer.Kind.STR) err(synNode, "syntax template may not contain literals like " + t);
            if (t.kind() != Lexer.Kind.IDENT || format.field(t.text()) == null) continue;
            if (fixed.containsKey(t.text())) err(synNode, "field '" + t.text() + "' is fixed and cannot appear in the syntax");
            seen.merge(t.text(), 1, Integer::sum);
        }
        for (Field f : format.fields()) {
            if (fixed.containsKey(f.name())) continue;
            int n = seen.getOrDefault(f.name(), 0);
            if (n == 0) err(synNode == null ? o : synNode, "field '" + f.name() + "' is neither fixed nor in the syntax \"" + syntax + "\"");
            if (n > 1) err(synNode, "field '" + f.name() + "' appears " + n + " times in the syntax");
        }
        boolean micro = microN != null;
        Instruction ins = new Instruction(mn, format, fixed, syntax, toks, cycles, micro, description, o.line());
        Rtl rtl = new Rtl(spec, format);
        List<Rtl.Ex> ops = new ArrayList<>();
        if (micro) {
            if (!(microN instanceof Arr a) || a.items().isEmpty()) err(microN, "\"micro\" must be a non-empty array of strings, one per micro-op");
            else for (Node m : a.items()) {
                Src src = source(m, "micro-op");
                if (src == null) continue;
                if (!(m instanceof Str)) { err(m, "each micro-op must be a single string"); continue; }
                compile(rtl, src, ops);
            }
        } else if (semN != null) {
            Src src = source(semN, "semantics");
            if (src != null) compile(rtl, src, ops);
        }
        ins.ops = ops.toArray(new Rtl.Ex[0]);
        ins.temps = rtl.tempCount();
        return diags.size() == before ? ins : null;
    }

    private void compile(Rtl rtl, Src src, List<Rtl.Ex> ops) {
        try {
            ops.add(rtl.compile(src.text()));
        } catch (Rtl.Error e) {
            errAt(src, e.off, "semantics: " + e.getMessage());
        }
    }

    /** Reports pairs of instructions that some bit pattern would decode as both, and duplicate syntaxes. */
    private void checkAmbiguity(IsaSpec spec, List<Instruction> list) {
        int n = list.size();
        long[] sm = new long[n], sv = new long[n];
        for (int i = 0; i < n; i++) {
            Instruction a = list.get(i);
            sm[i] = spec.toStream(a.mask, a.format.length());
            sv[i] = spec.toStream(a.match, a.format.length());
        }
        Map<String, Instruction> shapes = new HashMap<>();
        for (int j = 0; j < n; j++) {
            Instruction b = list.get(j);
            for (int i = 0; i < j; i++) {
                if (((sv[i] ^ sv[j]) & sm[i] & sm[j]) == 0) {
                    Instruction a = list.get(i);
                    err(b.line, 1, "encoding of " + b.mnemonic + " (" + b.format.name() + ") overlaps " + a.mnemonic + " at line " + a.line
                            + "; fix opcode values so each bit pattern decodes to one instruction");
                }
            }
            StringBuilder shape = new StringBuilder(b.mnemonic.toUpperCase(Locale.ROOT));
            for (Lexer.Tok t : b.syntaxTokens) {
                Field f = t.kind() == Lexer.Kind.IDENT ? b.format.field(t.text()) : null;
                shape.append(' ').append(f == null ? t.text().toUpperCase(Locale.ROOT) : f.kind() == FieldKind.REGISTER ? "%reg" : "%expr");
            }
            Instruction prev = shapes.putIfAbsent(shape.toString(), b);
            if (prev != null)
                err(b.line, 1, "assembler syntax '" + b + "' has the same shape as line " + prev.line + " and could never be selected");
        }
    }
}
