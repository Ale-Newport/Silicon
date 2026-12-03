package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.hdl.Ast.*;
import io.github.alenewport.silicon.hdl.ExprCompiler.Param;
import io.github.alenewport.silicon.logic.Value;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The declarations of one module instance with its parameters evaluated: parameter values, the
 * declared signals (merging non-ANSI port and type declarations) and the port order.
 */
final class ModuleInfo {
    final ModuleDecl module;
    final Map<String, Object> names = new LinkedHashMap<>();
    final Map<String, Var> vars = new LinkedHashMap<>();
    final List<Var> ports = new ArrayList<>();
    final ExprCompiler compiler;

    private ModuleInfo(String file, ModuleDecl module) {
        this.module = module;
        this.compiler = new ExprCompiler(file, names);
    }

    /** Parameters that may be overridden, in declaration order (for positional overrides). */
    static List<Decl> overridable(ModuleDecl m) {
        List<Decl> out = new ArrayList<>(m.headerParams());
        for (Item it : m.items()) if (it instanceof Decl d && d.kind().equals("parameter")) out.add(d);
        return out;
    }

    /** Builds the declarations of {@code m}; {@code overrides} replaces parameter values by name. */
    static ModuleInfo build(String file, ModuleDecl m, Map<String, Param> overrides) {
        ModuleInfo info = new ModuleInfo(file, m);
        ExprCompiler c = info.compiler;
        List<Decl> params = new ArrayList<>(m.headerParams());
        for (Item it : m.items()) if (it instanceof Decl d && (d.kind().equals("parameter") || d.kind().equals("localparam"))) params.add(d);
        for (Decl d : params) {
            if (info.names.containsKey(d.name())) throw c.err(d.pos(), "duplicate declaration of '" + d.name() + "'");
            Param o = d.kind().equals("parameter") ? overrides.get(d.name()) : null;
            Value v;
            boolean signed;
            if (d.msb() != null) {
                int msb = c.constSmall(d.msb(), "range bound", 1 << 20), lsb = c.constSmall(d.lsb(), "range bound", 1 << 20);
                int w = Math.abs(msb - lsb) + 1;
                if (w > Value.MAX_WIDTH) throw c.err(d.pos(), "parameter '" + d.name() + "' is " + w + " bits; at most 64 are supported");
                v = o != null ? Ops.ext(o.value(), w, o.signed()) : c.rvalueConst(d.init(), w);
                signed = d.signed();
            } else if (o != null) {
                v = o.value();
                signed = o.signed();
            } else {
                v = c.constant(d.init());
                signed = c.type(d.init()).signed() || d.signed();
            }
            info.names.put(d.name(), new Param(d.name(), v, signed));
        }

        // Signals: merge "output q;" with "reg q;" (non-ANSI) and reject duplicates.
        Map<String, Decl> dirs = new LinkedHashMap<>(), types = new LinkedHashMap<>();
        for (Item it : m.items()) {
            if (!(it instanceof Decl d) || d.kind().equals("parameter") || d.kind().equals("localparam")) continue;
            boolean isDir = d.kind().equals("input") || d.kind().equals("output") || d.kind().equals("inout");
            if (info.names.containsKey(d.name())) throw c.err(d.pos(), "duplicate declaration of '" + d.name() + "'");
            Map<String, Decl> into = isDir ? dirs : types;
            if (into.containsKey(d.name()) || isDir && d.reg() && types.containsKey(d.name()))
                throw c.err(d.pos(), "duplicate declaration of '" + d.name() + "'");
            if (!isDir && dirs.containsKey(d.name()) && dirs.get(d.name()).reg()) throw c.err(d.pos(), "duplicate declaration of '" + d.name() + "'");
            into.put(d.name(), d);
            if (isDir && !m.ports().contains(d.name())) throw c.err(d.pos(), "'" + d.name() + "' is declared " + d.kind() + " but is not in the port list");
        }
        List<String> order = new ArrayList<>(dirs.keySet());
        for (String n : types.keySet()) if (!dirs.containsKey(n)) order.add(n);
        for (String n : order) {
            Decl dir = dirs.get(n), type = types.get(n);
            Decl main = type != null ? type : dir;
            boolean reg = (type != null && type.reg()) || (dir != null && dir.reg());
            if (dir != null && reg && !dir.kind().equals("output")) throw c.err(main.pos(), dir.kind() + " port '" + n + "' cannot be a reg");
            int[] range = range(c, type != null && type.msb() != null ? type : dir != null ? dir : type);
            if (dir != null && type != null && dir.msb() != null && type.msb() != null && !java.util.Arrays.equals(range, range(c, dir)))
                throw c.err(type.pos(), "range of '" + n + "' differs from its port declaration");
            Var v = new Var(n, main.pos(), dir == null ? null : dir.kind(), reg, (dir != null && dir.signed()) || (type != null && type.signed()), range[0], range[1]);
            Expr init = type != null && type.init() != null ? type.init() : dir != null ? dir.init() : null;
            if (reg) v.init = init == null ? Value.allX(v.width()) : c.rvalueConst(init, v.width());
            info.vars.put(n, v);
            info.names.put(n, v);
        }
        for (String p : m.ports()) {
            Var v = info.vars.get(p);
            if (v == null || v.dir == null) throw c.err(m.pos(), "port '" + p + "' of module '" + m.name() + "' has no input/output declaration");
            if (info.ports.contains(v)) throw c.err(m.pos(), "port '" + p + "' is listed twice");
            info.ports.add(v);
        }
        return info;
    }

    private static int[] range(ExprCompiler c, Decl d) {
        if (d.msb() == null) return new int[]{0, 0};
        int msb = c.constSmall(d.msb(), "range bound", 1 << 20), lsb = c.constSmall(d.lsb(), "range bound", 1 << 20);
        if (Math.abs(msb - lsb) + 1 > Value.MAX_WIDTH)
            throw c.err(d.pos(), "'" + d.name() + "' is " + (Math.abs(msb - lsb) + 1) + " bits wide; at most 64 bits are supported");
        return new int[]{msb, lsb};
    }
}
