package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.PartType.Pin;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Schematic;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Places parts in columns by logic depth (left to right) and connects them with orthogonal wires
 * that the {@link io.github.alenewport.silicon.schematic.Elaborator} reads back as exactly the
 * intended nets.
 *
 * <p>Routing scheme: every pin gets a horizontal lead into the channel beside its column (pins on
 * a part's bottom edge first drop to a private row). In each channel a net owns one vertical
 * track; nets that use several channels also own a horizontal bus row below everything. Columns
 * of even and odd depth occupy disjoint row bands, so the leads entering a channel from its left
 * and right columns never share a row. Pins never lie on a foreign wire and wire endpoints only
 * touch wires of their own net, so crossings stay unconnected.
 */
final class AutoLayout {
    private AutoLayout() { }

    /** A part to place and its connections: pin name to net id. */
    static final class Node {
        final Part part;
        final Map<String, Integer> conn = new LinkedHashMap<>();
        List<Pin> pins;
        Point size;
        int[] net;
        int layer;
        int y;

        Node(Part part) { this.part = part; }

        Node to(String pin, int netId) {
            conn.put(pin, netId);
            return this;
        }
    }

    private record Term(int net, int channel, Node node, Pin pin, int row, boolean bottom) { }

    /** Positions every node's part and adds the connecting wires to {@code s}. */
    static void place(Schematic s, List<Node> nodes, Function<Part, PartType> typeOf) {
        int n = nodes.size();
        Map<Integer, List<Integer>> drivers = new HashMap<>(), readers = new HashMap<>();
        for (int i = 0; i < n; i++) {
            Node nd = nodes.get(i);
            PartType t = typeOf.apply(nd.part);
            nd.pins = t.pins(nd.part);
            nd.size = t.size(nd.part);
            nd.net = new int[nd.pins.size()];
            Set<String> used = new HashSet<>();
            for (int k = 0; k < nd.pins.size(); k++) {
                Integer id = nd.conn.get(nd.pins.get(k).name());
                nd.net[k] = id == null ? -1 : id;
                if (id == null) continue;
                used.add(nd.pins.get(k).name());
                (nd.pins.get(k).output() ? drivers : readers).computeIfAbsent(id, x -> new ArrayList<>()).add(i);
            }
            if (!used.containsAll(nd.conn.keySet())) throw new IllegalStateException("unknown pin on " + nd.part.type() + ": " + nd.conn.keySet());
        }
        layers(nodes, drivers, readers);
        placeRows(nodes);
        route(s, nodes);
    }

    private static boolean isSource(Node nd) { return nd.part.type().equals(PartLibrary.PIN_IN) || nd.part.type().equals("CONST"); }

    private static void layers(List<Node> nodes, Map<Integer, List<Integer>> drivers, Map<Integer, List<Integer>> readers) {
        int n = nodes.size();
        List<List<Integer>> succ = new ArrayList<>();
        for (int i = 0; i < n; i++) succ.add(new ArrayList<>());
        drivers.forEach((net, ds) -> {
            for (int d : ds) for (int r : readers.getOrDefault(net, List.of())) if (d != r) succ.get(d).add(r);
        });
        // Iterative DFS: reverse post-order is a topological order once back edges (feedback) are ignored.
        int[] state = new int[n];
        Set<Long> back = new HashSet<>();
        List<Integer> post = new ArrayList<>();
        for (int root = 0; root < n; root++) {
            if (state[root] != 0) continue;
            Deque<int[]> stack = new ArrayDeque<>();
            stack.push(new int[]{root, 0});
            state[root] = 1;
            while (!stack.isEmpty()) {
                int[] f = stack.peek();
                if (f[1] < succ.get(f[0]).size()) {
                    int v = succ.get(f[0]).get(f[1]++);
                    if (state[v] == 0) {
                        state[v] = 1;
                        stack.push(new int[]{v, 0});
                    } else if (state[v] == 1) back.add((long) f[0] << 32 | v);
                } else {
                    state[f[0]] = 2;
                    post.add(stack.pop()[0]);
                }
            }
        }
        for (Node nd : nodes) nd.layer = isSource(nd) ? 0 : 1;
        for (int k = post.size() - 1; k >= 0; k--) {
            int u = post.get(k);
            for (int v : succ.get(u))
                if (!back.contains((long) u << 32 | v) && !isSource(nodes.get(v)))
                    nodes.get(v).layer = Math.max(nodes.get(v).layer, nodes.get(u).layer + 1);
        }
        int max = 0;
        for (Node nd : nodes) if (!nd.part.type().equals(PartLibrary.PIN_OUT)) max = Math.max(max, nd.layer);
        for (Node nd : nodes) if (nd.part.type().equals(PartLibrary.PIN_OUT)) nd.layer = max + 1;
    }

    private static int bottomCount(Node nd) {
        int c = 0;
        for (Pin p : nd.pins) if (side(nd, p) == 2) c++;
        return c;
    }

    /** 0 = left edge, 1 = right edge, 2 = bottom edge. */
    private static int side(Node nd, Pin p) {
        if (p.offset().x() == 0) return 0;
        if (p.offset().x() == nd.size.x()) return 1;
        if (p.offset().y() == nd.size.y()) return 2;
        throw new IllegalStateException("cannot route pin " + p.name() + " of " + nd.part.type());
    }

    private static int height(Node nd) {
        int h = nd.size.y();
        for (Pin p : nd.pins) h = Math.max(h, p.offset().y());
        return h + bottomCount(nd) + 1;
    }

    private static void placeRows(List<Node> nodes) {
        TreeMap<Integer, List<Node>> byLayer = new TreeMap<>();
        for (Node nd : nodes) byLayer.computeIfAbsent(nd.layer, k -> new ArrayList<>()).add(nd);
        // Order each column by the average rank of the parts driving it (barycentre heuristic).
        Map<Integer, Double> rankOfNet = new HashMap<>();
        int last = byLayer.lastKey();
        for (var e : byLayer.entrySet()) {
            List<Node> col = e.getValue();
            if (e.getKey() != 0 && e.getKey() != last) {
                Map<Node, Double> key = new HashMap<>();
                for (int i = 0; i < col.size(); i++) {
                    Node nd = col.get(i);
                    double sum = 0;
                    int cnt = 0;
                    for (int k = 0; k < nd.pins.size(); k++)
                        if (!nd.pins.get(k).output() && nd.net[k] >= 0 && rankOfNet.containsKey(nd.net[k])) {
                            sum += rankOfNet.get(nd.net[k]);
                            cnt++;
                        }
                    key.put(nd, cnt == 0 ? i : sum / cnt);
                }
                col.sort(Comparator.comparingDouble(key::get));
            }
            for (int i = 0; i < col.size(); i++)
                for (int k = 0; k < col.get(i).pins.size(); k++)
                    if (col.get(i).pins.get(k).output() && col.get(i).net[k] >= 0) rankOfNet.putIfAbsent(col.get(i).net[k], (double) i);
        }
        int[] bandHeight = new int[2];
        for (var e : byLayer.entrySet()) {
            int h = 0;
            for (Node nd : e.getValue()) h += height(nd) + 1;
            bandHeight[e.getKey() & 1] = Math.max(bandHeight[e.getKey() & 1], h);
        }
        for (var e : byLayer.entrySet()) {
            int y = (e.getKey() & 1) == 0 ? 0 : bandHeight[0] + 2;
            for (Node nd : e.getValue()) {
                nd.y = y;
                y += height(nd) + 1;
            }
        }
    }

    private static void route(Schematic s, List<Node> nodes) {
        int maxLayer = 0, bottom = 0;
        for (Node nd : nodes) {
            maxLayer = Math.max(maxLayer, nd.layer);
            bottom = Math.max(bottom, nd.y + height(nd));
        }
        int[] layerWidth = new int[maxLayer + 1];
        for (Node nd : nodes) layerWidth[nd.layer] = Math.max(layerWidth[nd.layer], nd.size.x());

        // Terminals: every connected pin of a net with at least two pins.
        Map<Integer, Integer> pinCount = new HashMap<>();
        for (Node nd : nodes) for (int id : nd.net) if (id >= 0) pinCount.merge(id, 1, Integer::sum);
        List<Term> terms = new ArrayList<>();
        for (Node nd : nodes) {
            int b = 0;
            for (int k = 0; k < nd.pins.size(); k++) {
                Pin p = nd.pins.get(k);
                int sd = side(nd, p);
                int row = sd == 2 ? nd.y + nd.size.y() + 1 + b++ : nd.y + p.offset().y();
                if (nd.net[k] < 0 || pinCount.get(nd.net[k]) < 2) continue;
                terms.add(new Term(nd.net[k], sd == 1 ? nd.layer + 1 : nd.layer, nd, p, row, sd == 2));
            }
        }
        // Tracks: one per (net, channel), ordered by the net's topmost row in that channel.
        Map<Integer, Map<Integer, Integer>> minRow = new TreeMap<>();
        for (Term t : terms) minRow.computeIfAbsent(t.channel, k -> new HashMap<>()).merge(t.net, t.row, Math::min);
        Map<Long, Integer> trackIndex = new HashMap<>();
        int[] trackCount = new int[maxLayer + 2];
        minRow.forEach((ch, nets) -> nets.entrySet().stream().sorted(Map.Entry.comparingByValue())
                .forEach(en -> trackIndex.put(key(en.getKey(), ch), trackCount[ch]++)));
        int[] channelX = new int[maxLayer + 2], layerX = new int[maxLayer + 1];
        int x = 0;
        for (int c = 0; c <= maxLayer + 1; c++) {
            channelX[c] = x;
            x += 2 * trackCount[c] + 2;
            if (c <= maxLayer) {
                layerX[c] = x;
                x += layerWidth[c];
            }
        }
        for (Node nd : nodes) nd.part.moveTo(new Point(layerX[nd.layer], nd.y));

        Map<Integer, List<Term>> byNet = new TreeMap<>();
        for (Term t : terms) byNet.computeIfAbsent(t.net, k -> new ArrayList<>()).add(t);
        int bus = bottom + 2;
        for (var e : byNet.entrySet()) {
            Map<Integer, List<Term>> byChannel = new TreeMap<>();
            for (Term t : e.getValue()) byChannel.computeIfAbsent(t.channel, k -> new ArrayList<>()).add(t);
            boolean multi = byChannel.size() > 1;
            int busRow = multi ? bus : 0;
            if (multi) bus += 2;
            int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
            for (var ce : byChannel.entrySet()) {
                int tx = channelX[ce.getKey()] + 2 + 2 * trackIndex.get(key(e.getKey(), ce.getKey()));
                minX = Math.min(minX, tx);
                maxX = Math.max(maxX, tx);
                int lo = multi ? busRow : Integer.MAX_VALUE, hi = multi ? busRow : Integer.MIN_VALUE;
                for (Term t : ce.getValue()) {
                    Point at = t.node.part.pinPosition(t.pin.offset());
                    if (t.bottom) s.wire(at.x(), at.y(), at.x(), t.row);
                    s.wire(at.x(), t.row, tx, t.row);
                    lo = Math.min(lo, t.row);
                    hi = Math.max(hi, t.row);
                }
                if (hi > lo) s.wire(tx, lo, tx, hi);
            }
            if (multi) s.wire(minX, busRow, maxX, busRow);
        }
    }

    private static long key(int net, int channel) { return (long) net << 32 | channel; }
}
