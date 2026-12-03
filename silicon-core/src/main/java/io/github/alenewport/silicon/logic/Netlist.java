package io.github.alenewport.silicon.logic;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A flat graph of nets and components, produced directly or by elaborating a hierarchy. */
public final class Netlist {
    private final List<Net> nets = new ArrayList<>();
    private final List<Component> components = new ArrayList<>();
    private final Map<String, Net> netsByName = new LinkedHashMap<>();

    public Net net(String name, int width) {
        if (netsByName.containsKey(name)) throw new IllegalArgumentException("duplicate net: " + name);
        Net n = new Net(nets.size(), name, width);
        nets.add(n);
        netsByName.put(name, n);
        return n;
    }

    /** Creates a net with a generated unique name. */
    public Net net(int width) {
        return net("$" + nets.size(), width);
    }

    public Net find(String name) { return netsByName.get(name); }

    public Net require(String name) {
        Net n = netsByName.get(name);
        if (n == null) throw new IllegalArgumentException("no such net: " + name);
        return n;
    }

    /**
     * Adds a component, connecting its inputs then its outputs in order. Pass {@code null} to
     * leave a pin unconnected.
     */
    public <C extends Component> C add(String name, C c, Net... pins) {
        if (c.id >= 0) throw new IllegalArgumentException("component already added: " + c);
        int ni = c.inputCount(), no = c.outputCount();
        if (pins.length != ni + no)
            throw new IllegalArgumentException(c.typeName() + " " + name + " needs " + ni + " inputs + " + no + " outputs, got " + pins.length + " pins");
        c.id = components.size();
        c.name = name;
        for (int i = 0; i < ni; i++) {
            Net n = pins[i];
            if (n == null) continue;
            checkWidth(c, "input", i, c.inputWidth(i), n);
            c.inputs[i] = n;
            n.fanout.add(c);
        }
        for (int i = 0; i < no; i++) {
            Net n = pins[ni + i];
            if (n == null) continue;
            checkWidth(c, "output", i, c.outputWidth(i), n);
            Driver d = new Driver(c, i, n);
            c.outputs[i] = d;
            n.drivers.add(d);
        }
        components.add(c);
        return c;
    }

    private static void checkWidth(Component c, String kind, int i, int want, Net n) {
        if (want != n.width)
            throw new IllegalArgumentException(c.typeName() + " " + c.name + " " + kind + " " + i + " is " + want + " bits but net " + n.name + " is " + n.width);
    }

    public List<Net> nets() { return Collections.unmodifiableList(nets); }
    public List<Component> components() { return Collections.unmodifiableList(components); }

    /**
     * Strongly connected groups of combinational components (Tarjan). Each group is a feedback loop
     * that does not pass through a sequential element. Latches built from gates show up here too:
     * they are legal but must converge at run time.
     */
    public List<List<Component>> combinationalCycles() {
        int n = components.size();
        int[] index = new int[n], low = new int[n];
        boolean[] onStack = new boolean[n];
        java.util.Arrays.fill(index, -1);
        Deque<Integer> stack = new ArrayDeque<>();
        List<List<Component>> result = new ArrayList<>();
        int[] counter = {0};
        for (int i = 0; i < n; i++) if (index[i] < 0 && !components.get(i).isSequential()) strongConnect(i, index, low, onStack, stack, counter, result);
        return result;
    }

    // Iterative Tarjan to avoid stack overflow on deep netlists.
    private void strongConnect(int root, int[] index, int[] low, boolean[] onStack, Deque<Integer> stack, int[] counter, List<List<Component>> out) {
        Deque<int[]> work = new ArrayDeque<>();
        work.push(new int[]{root, 0});
        index[root] = low[root] = counter[0]++;
        stack.push(root);
        onStack[root] = true;
        while (!work.isEmpty()) {
            int[] frame = work.peek();
            int v = frame[0];
            List<Component> succ = successors(components.get(v));
            if (frame[1] < succ.size()) {
                int w = succ.get(frame[1]++).id;
                if (components.get(w).isSequential()) continue;
                if (index[w] < 0) {
                    index[w] = low[w] = counter[0]++;
                    stack.push(w);
                    onStack[w] = true;
                    work.push(new int[]{w, 0});
                } else if (onStack[w]) low[v] = Math.min(low[v], index[w]);
            } else {
                work.pop();
                if (!work.isEmpty()) {
                    int parent = work.peek()[0];
                    low[parent] = Math.min(low[parent], low[v]);
                }
                if (low[v] == index[v]) {
                    List<Component> scc = new ArrayList<>();
                    int w;
                    do {
                        w = stack.pop();
                        onStack[w] = false;
                        scc.add(components.get(w));
                    } while (w != v);
                    boolean selfLoop = scc.size() == 1 && successors(scc.get(0)).contains(scc.get(0));
                    if (scc.size() > 1 || selfLoop) {
                        scc.sort((a, b) -> Integer.compare(a.id, b.id));
                        out.add(scc);
                    }
                }
            }
        }
    }

    private static List<Component> successors(Component c) {
        List<Component> s = new ArrayList<>();
        for (Driver d : c.outputs) if (d != null) s.addAll(d.net.fanout);
        return s;
    }

    /** Nets driven by nobody, nets with conflicting drivers and unconnected inputs. */
    public List<String> diagnostics() {
        List<String> out = new ArrayList<>();
        for (Net n : nets) {
            if (n.drivers.isEmpty() && !n.fanout.isEmpty()) out.add("net " + n.name + " has no driver (reads Z)");
            if (n.hasConflict()) out.add("net " + n.name + " has conflicting drivers");
        }
        for (Component c : components)
            for (int i = 0; i < c.inputCount(); i++)
                if (c.inputs[i] == null) out.add(c + " input " + i + " is unconnected");
        return out;
    }
}
