package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.schematic.Elaboration;
import io.github.alenewport.silicon.schematic.Elaborator;
import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.PartType.Pin;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.Schematic;
import io.github.alenewport.silicon.schematic.Wire;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Writes a schematic hierarchy as structural Verilog: one module per circuit reachable from the
 * top, with gates, constants and buffers as continuous assignments, flip-flops as clocked
 * processes and subcircuits as named instances. The output elaborates with {@link HdlDesign} to
 * the same behaviour (including delays) as the schematic; parts with no faithful Verilog meaning
 * (switches, buttons, clocks, black boxes, unknown parts) are refused.
 */
public final class VerilogExporter {
    private VerilogExporter() { }

    /** Exports the project's main circuit and every subcircuit it uses, with the standard parts. */
    public static String export(Project project) {
        return export(project, project.mainCircuit(), PartLibrary.standard());
    }

    /**
     * Exports circuit {@code top} and its subcircuits.
     *
     * @throws IllegalArgumentException if the schematic does not elaborate cleanly or uses a part
     *     that has no Verilog equivalent; the message names the circuit and part
     */
    public static String export(Project project, String top, PartLibrary lib) {
        Elaboration check = Elaborator.elaborate(project, top, lib);   // also bounds size and recursion
        if (!check.diagnostics().isEmpty()) throw new IllegalArgumentException("schematic has errors: " + check.diagnostics().getFirst());
        Map<String, String> modules = new LinkedHashMap<>();   // circuit name -> module name
        List<String> order = new ArrayList<>(List.of(top));
        Names moduleNames = new Names();
        modules.put(top, moduleNames.unique(top));
        StringBuilder out = new StringBuilder("// Structural Verilog exported by Silicon.\n");
        for (int i = 0; i < order.size(); i++) {
            Schematic s = project.circuit(order.get(i));
            for (Part p : s.parts())
                if (p.type().equals(PartLibrary.SUB)) {
                    String c = PartLibrary.CIRCUIT.value(p);
                    if (!modules.containsKey(c)) {
                        modules.put(c, moduleNames.unique(c));
                        order.add(c);
                    }
                }
            out.append('\n').append(new Sheet(project, lib, s, modules).emit());
        }
        return out.toString();
    }

    /** Port names of a circuit as Verilog identifiers, in pin order (inputs, then outputs). */
    static Map<Part, String> portNames(Schematic s) {
        Map<Part, String> names = new LinkedHashMap<>();
        Names scope = new Names();
        Set<String> seen = new HashSet<>();
        for (String dir : List.of(PartLibrary.PIN_IN, PartLibrary.PIN_OUT))
            for (Part p : Project.ports(s, dir)) {
                String n = Project.portName(p);
                if (!seen.add(n)) throw new IllegalArgumentException("circuit '" + s.name() + "': two ports are named '" + n + "'");
                names.put(p, scope.unique(n));
            }
        return names;
    }

    /** Allocates distinct, legal, non-keyword Verilog identifiers. */
    static final class Names {
        private final Set<String> used = new HashSet<>();

        String unique(String raw) {
            StringBuilder b = new StringBuilder();
            for (char ch : raw.toCharArray()) b.append(Character.isLetterOrDigit(ch) && ch < 128 || ch == '_' ? ch : '_');
            if (b.isEmpty() || Character.isDigit(b.charAt(0))) b.insert(0, '_');
            String base = b.toString();
            if (Parser.KEYWORDS.contains(base)) base += "_";
            String n = base;
            for (int i = 2; !used.add(n); i++) n = base + "_" + i;
            return n;
        }
    }

    private static final class Sheet {
        private final Project project;
        private final Schematic s;
        private final Map<String, String> modules;
        private final Names names = new Names();
        private final Map<Part, List<Pin>> pins = new HashMap<>();
        private final Map<Part, int[]> pinNet = new HashMap<>();   // part -> net index per pin
        private final List<String> netName = new ArrayList<>();
        private final List<Boolean> driven = new ArrayList<>();
        private final StringBuilder decls = new StringBuilder(), body = new StringBuilder();

        Sheet(Project project, PartLibrary lib, Schematic s, Map<String, String> modules) {
            this.project = project;
            this.s = s;
            this.modules = modules;
            for (Part p : s.parts()) {
                PartType t = project.typeOf(p, lib);
                pins.put(p, t.pins(p));
            }
        }

        String emit() {
            Map<Part, String> ports = portNames(s);
            ports.values().forEach(n -> names.used.add(n));
            connect(ports);
            StringBuilder head = new StringBuilder("module ").append(modules.get(s.name())).append('(');
            String sep = "";
            for (var e : ports.entrySet()) {
                boolean in = e.getKey().type().equals(PartLibrary.PIN_IN);
                head.append(sep).append(in ? "input " : "output ").append(range(PartLibrary.WIDTH.intValue(e.getKey()))).append(e.getValue());
                sep = ", ";
            }
            head.append(");\n");
            for (Part p : s.parts()) part(p);
            return head.append(decls).append(body).append("endmodule\n").toString();
        }

        /** Groups pins into nets as the elaborator does (shared points, T-junctions, tunnel labels). */
        private void connect(Map<Part, String> ports) {
            Map<Point, Integer> ids = new HashMap<>();
            List<Point> points = new ArrayList<>();
            for (Part p : s.parts()) for (Pin pin : pins.get(p)) id(p.pinPosition(pin.offset()), ids, points);
            for (Wire w : s.wires()) {
                id(w.a(), ids, points);
                id(w.b(), ids, points);
            }
            int[] parent = new int[points.size()];
            for (int i = 0; i < parent.length; i++) parent[i] = i;
            // Index points by column and row, as the elaborator does, so each wire finds its points quickly.
            Map<Integer, TreeMap<Integer, Integer>> byX = new HashMap<>(), byY = new HashMap<>();
            for (int i = 0; i < points.size(); i++) {
                byX.computeIfAbsent(points.get(i).x(), k -> new TreeMap<>()).put(points.get(i).y(), i);
                byY.computeIfAbsent(points.get(i).y(), k -> new TreeMap<>()).put(points.get(i).x(), i);
            }
            for (Wire w : s.wires()) {
                boolean vertical = w.a().x() == w.b().x();
                TreeMap<Integer, Integer> line = vertical ? byX.get(w.a().x()) : byY.get(w.a().y());
                int from = vertical ? w.a().y() : w.a().x(), to = vertical ? w.b().y() : w.b().x();
                for (int i : line.subMap(Math.min(from, to), true, Math.max(from, to), true).values()) union(parent, ids.get(w.a()), i);
            }
            Map<String, Integer> tunnels = new HashMap<>();
            for (Part p : s.parts())
                if (p.type().equals(PartLibrary.TUNNEL)) {
                    int me = ids.get(p.pinPosition(pins.get(p).getFirst().offset()));
                    Integer other = tunnels.putIfAbsent(PartLibrary.TUNNEL_LABEL.value(p), me);
                    if (other != null) union(parent, other, me);
                }
            // Name each group: an input port wins, then an output port, then a tunnel label.
            Map<Integer, Integer> netOf = new HashMap<>();
            Map<Integer, Part> portOf = new HashMap<>();
            for (String dir : List.of(PartLibrary.PIN_IN, PartLibrary.PIN_OUT))
                for (var e : ports.entrySet()) {
                    Part p = e.getKey();
                    if (!p.type().equals(dir)) continue;
                    int g = find(parent, ids.get(p.pinPosition(pins.get(p).getFirst().offset())));
                    Part first = portOf.putIfAbsent(g, p);
                    if (first == null) netOf.put(g, newNet(e.getValue(), PartLibrary.WIDTH.intValue(p)));
                    else if (dir.equals(PartLibrary.PIN_IN))
                        throw new IllegalArgumentException("circuit '" + s.name() + "': input ports '" + ports.get(first) + "' and '" + e.getValue() + "' are shorted together");
                    else body.append("  assign ").append(e.getValue()).append(" = ").append(ports.get(first)).append(";\n");
                    if (dir.equals(PartLibrary.PIN_IN)) driven.set(netOf.get(g), true);
                }
            List<Part> tunnelsFirst = new ArrayList<>();
            for (Part p : s.parts()) if (p.type().equals(PartLibrary.TUNNEL)) tunnelsFirst.add(p);
            for (Part p : s.parts()) if (!p.type().equals(PartLibrary.TUNNEL)) tunnelsFirst.add(p);
            for (Part p : tunnelsFirst) {
                List<Pin> ps = pins.get(p);
                int[] nets = new int[ps.size()];
                for (int k = 0; k < ps.size(); k++) {
                    int g = find(parent, ids.get(p.pinPosition(ps.get(k).offset())));
                    Integer n = netOf.get(g);
                    if (n == null) {
                        String label = p.type().equals(PartLibrary.TUNNEL) ? PartLibrary.TUNNEL_LABEL.value(p) : "n_" + p.id() + "_" + ps.get(k).name();
                        n = newNet(names.unique(label), ps.get(k).width());
                        netOf.put(g, n);
                        decls.append("  wire ").append(range(ps.get(k).width())).append(netName.get(n)).append(";\n");
                    }
                    nets[k] = n;
                    if (ps.get(k).output() && !p.type().equals(PartLibrary.TUNNEL)) driven.set(n, true);
                }
                pinNet.put(p, nets);
            }
        }

        private int newNet(String name, int width) {
            netName.add(name);
            driven.add(false);
            return netName.size() - 1;
        }

        private String net(Part p, String pin) {
            List<Pin> ps = pins.get(p);
            for (int k = 0; k < ps.size(); k++) if (ps.get(k).name().equals(pin)) return netName.get(pinNet.get(p)[k]);
            throw new IllegalStateException("no pin " + pin);
        }

        private boolean isDriven(Part p, String pin) {
            List<Pin> ps = pins.get(p);
            for (int k = 0; k < ps.size(); k++) if (ps.get(k).name().equals(pin)) return driven.get(pinNet.get(p)[k]);
            return false;
        }

        private IllegalArgumentException refuse(Part p, String why) {
            return new IllegalArgumentException("circuit '" + s.name() + "', part '" + p.id() + "' (" + p.type() + "): " + why);
        }

        private void part(Part p) {
            String type = p.type();
            int w = pins.get(p).isEmpty() ? 1 : pins.get(p).getFirst().width();
            switch (type) {
                case PartLibrary.PIN_IN, PartLibrary.PIN_OUT, PartLibrary.TUNNEL, "LED", "PROBE" -> { }
                case "AND", "OR", "XOR", "NAND", "NOR", "XNOR" -> {
                    String op = switch (type) {
                        case "AND", "NAND" -> " & ";
                        case "OR", "NOR" -> " | ";
                        default -> " ^ ";
                    };
                    List<String> ins = new ArrayList<>();
                    for (Pin pin : pins.get(p)) if (!pin.output()) ins.add(net(p, pin.name()));
                    String e = String.join(op, ins);
                    assign(p, type.startsWith("N") || type.equals("XNOR") ? "~(" + e + ")" : e);
                }
                case "NOT" -> assign(p, "~" + net(p, "in"));
                case "BUFFER" -> assign(p, net(p, "in") + " | " + w + "'b0");
                case "TRISTATE" -> assign(p, net(p, "en") + " === 1'b1 ? " + net(p, "in") + " | " + w + "'b0 : "
                        + net(p, "en") + " === 1'b0 ? " + w + "'bz : " + w + "'bx");
                case "CONST" -> body.append("  assign ").append(net(p, "out")).append(" = ").append(w).append("'h")
                        .append(Long.toHexString(PartLibrary.parseLong(p.get("value") == null ? "0x1" : p.get("value")) & mask(w))).append(";\n");
                case "DFF" -> dff(p, w);
                case PartLibrary.SUB -> {
                    StringBuilder b = new StringBuilder("  ").append(modules.get(PartLibrary.CIRCUIT.value(p))).append(' ').append(names.unique(p.id())).append(" (");
                    Map<Part, String> childPorts = portNames(project.circuit(PartLibrary.CIRCUIT.value(p)));
                    String sep = "";
                    for (var e : childPorts.entrySet()) {
                        b.append(sep).append('.').append(e.getValue()).append('(').append(net(p, Project.portName(e.getKey()))).append(')');
                        sep = ", ";
                    }
                    body.append(b).append(");\n");
                }
                case "SWITCH", "BUTTON" -> throw refuse(p, "interactive inputs have no Verilog equivalent; use an input pin");
                case "CLOCK" -> throw refuse(p, "free-running clocks are not exported; use an input pin and drive it from a testbench");
                default -> throw refuse(p, type.startsWith(HdlParts.PREFIX)
                        ? "HDL black boxes are not exported; include their Verilog source instead"
                        : "this part type has no Verilog equivalent");
            }
        }

        private void assign(Part p, String expr) {
            int d = PartLibrary.DELAY.intValue(p);
            body.append("  assign ").append(d == 0 ? "" : "#" + d + " ").append(net(p, "out")).append(" = ").append(expr).append(";\n");
        }

        /**
         * The DFF's evaluation rule written out exactly, X cases included: it powers up as 0, its
         * previous clock starts as Z (an undriven net), only a clean 0-to-1 (1-to-0) change is an
         * edge, and a change to an unknown clock makes the register unknown. A plain
         * {@code always @(posedge clk)} would differ for X/Z clocks, e.g. at time 0.
         */
        private void dff(Part p, int w) {
            for (String pin : List.of("EN", "RST"))
                if (!isDriven(p, pin))
                    throw refuse(p, pin + " is not driven (the simulator reads it as Z, so the register only loads X); tie it to a constant");
            String r = names.unique(p.id() + "_q"), prev = names.unique(p.id() + "_clk");
            boolean falling = "falling".equals(p.get("edge"));
            String clk = net(p, "CLK"), rst = net(p, "RST"), en = net(p, "EN"), x = w + "'bx";
            decls.append("  reg ").append(range(w)).append(r).append(" = ").append(w).append("'b0;\n")
                    .append("  reg ").append(prev).append(" = 1'bz;\n");
            body.append("  always begin\n")
                    .append("    @(").append(clk).append(" or ").append(rst).append(");\n")
                    .append("    if (").append(rst).append(" === 1'b1) ").append(r).append(" <= ").append(w).append("'b0;\n")
                    .append("    else if (").append(rst).append(" !== 1'b0) ").append(r).append(" <= ").append(x).append(";\n")
                    .append("    else if (").append(prev).append(falling ? " === 1'b1 && " : " === 1'b0 && ").append(clk).append(falling ? " === 1'b0" : " === 1'b1").append(") begin\n")
                    .append("      if (").append(en).append(" === 1'b1) ").append(r).append(" <= ").append(net(p, "D")).append(" | ").append(w).append("'b0;\n")
                    .append("      else if (").append(en).append(" !== 1'b0) ").append(r).append(" <= ").append(x).append(";\n")
                    .append("    end else if (").append(clk).append(" !== 1'b0 && ").append(clk).append(" !== 1'b1 && ").append(clk).append(" !== ").append(prev).append(") ")
                    .append(r).append(" <= ").append(x).append(";\n")
                    .append("    ").append(prev).append(" = ").append(clk).append(";\n")
                    .append("  end\n")
                    .append("  assign #1 ").append(net(p, "Q")).append(" = ").append(r).append(";\n");
        }

        private static String range(int w) { return w == 1 ? "" : "[" + (w - 1) + ":0] "; }

        private static long mask(int w) { return w == 64 ? -1L : (1L << w) - 1; }

        private static void id(Point p, Map<Point, Integer> ids, List<Point> points) {
            ids.computeIfAbsent(p, k -> {
                points.add(k);
                return points.size() - 1;
            });
        }

        private static int find(int[] parent, int i) {
            while (parent[i] != i) i = parent[i] = parent[parent[i]];
            return i;
        }

        private static void union(int[] parent, int a, int b) { parent[find(parent, a)] = find(parent, b); }
    }
}
