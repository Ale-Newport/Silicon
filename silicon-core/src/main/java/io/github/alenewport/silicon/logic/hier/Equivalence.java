package io.github.alenewport.silicon.logic.hier;

import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.compiled.CompiledSimulator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

/**
 * Simulation-based equivalence checks between two definitions with the same ports (same names,
 * directions and widths; order may differ). Outputs are compared exactly, X and Z included, after
 * every settle. Inputs are two-valued, so designs that differ only in X pessimism compare equal.
 */
public final class Equivalence {
    /** Engine used to simulate both designs. */
    public enum Engine { EVENT, COMPILED }

    /** Largest total input width {@link #exhaustive} accepts. */
    public static final int MAX_EXHAUSTIVE_BITS = 24;

    /** First difference found: the output, the input vector, both values and the cycle (0 if combinational). */
    public record Mismatch(String output, Map<String, Value> inputs, Value expected, Value actual, int cycle) {
        @Override
        public String toString() {
            return "output " + output + " = " + expected + " vs " + actual + " for inputs " + inputs + (cycle > 0 ? " at cycle " + cycle : "");
        }
    }

    private Equivalence() { }

    /** Compares every input combination. */
    public static Optional<Mismatch> exhaustive(CircuitDef a, CircuitDef b, Engine engine) {
        Pair p = new Pair(a, b, engine);
        int bits = 0;
        for (CircuitDef.Port in : p.inputs) bits += in.width();
        if (bits > MAX_EXHAUSTIVE_BITS)
            throw new IllegalArgumentException(bits + " input bits is too many for exhaustive checking (max " + MAX_EXHAUSTIVE_BITS + "); use random()");
        for (long v = 0; v < 1L << bits; v++) {
            long rest = v;
            Map<String, Value> vector = new LinkedHashMap<>();
            for (CircuitDef.Port in : p.inputs) {
                vector.put(in.name(), Value.of(in.width(), rest));
                rest >>>= in.width();
            }
            Optional<Mismatch> m = p.apply(vector, 0);
            if (m.isPresent()) return m;
        }
        return Optional.empty();
    }

    /** Compares {@code vectors} seeded random input vectors. */
    public static Optional<Mismatch> random(CircuitDef a, CircuitDef b, long seed, int vectors, Engine engine) {
        Pair p = new Pair(a, b, engine);
        Random r = new Random(seed);
        for (int i = 0; i < vectors; i++) {
            Optional<Mismatch> m = p.apply(p.randomVector(r, null), 0);
            if (m.isPresent()) return m;
        }
        return Optional.empty();
    }

    /**
     * Runs both designs in lock-step from reset for {@code cycles} clock periods with seeded random
     * values on the other inputs, comparing outputs after the inputs change and after each clock edge.
     */
    public static Optional<Mismatch> sequential(CircuitDef a, CircuitDef b, String clock, long seed, int cycles, Engine engine) {
        Pair p = new Pair(a, b, engine);
        if (p.inputs.stream().noneMatch(in -> in.name().equals(clock) && in.width() == 1))
            throw new IllegalArgumentException(a.name() + " has no 1-bit input port " + clock);
        Random r = new Random(seed);
        for (int c = 1; c <= cycles; c++) {
            Map<String, Value> vector = p.randomVector(r, clock);
            for (Value edge : new Value[]{Value.ZERO, Value.ONE, Value.ZERO}) {
                vector.put(clock, edge);
                Optional<Mismatch> m = p.apply(vector, c);
                if (m.isPresent()) return m;
            }
        }
        return Optional.empty();
    }

    /** Both designs elaborated and running on the chosen engine. */
    private static final class Pair {
        final List<CircuitDef.Port> inputs = new ArrayList<>(), outputs = new ArrayList<>();
        final Harness a, b;

        Pair(CircuitDef da, CircuitDef db, Engine engine) {
            Map<String, CircuitDef.Port> pb = new LinkedHashMap<>();
            for (CircuitDef.Port p : db.ports()) pb.put(p.name(), p);
            for (CircuitDef.Port p : da.ports()) {
                if (!p.equals(pb.remove(p.name())))
                    throw new IllegalArgumentException(da.name() + " port " + p + " has no identical port in " + db.name());
                (p.direction() == CircuitDef.Direction.IN ? inputs : outputs).add(p);
            }
            if (!pb.isEmpty()) throw new IllegalArgumentException(db.name() + " has extra ports " + pb.keySet());
            a = new Harness(da.elaborate(), engine);
            b = new Harness(db.elaborate(), engine);
        }

        Map<String, Value> randomVector(Random r, String skip) {
            Map<String, Value> v = new LinkedHashMap<>();
            for (CircuitDef.Port in : inputs) if (!in.name().equals(skip)) v.put(in.name(), Value.of(in.width(), r.nextLong()));
            return v;
        }

        Optional<Mismatch> apply(Map<String, Value> vector, int cycle) {
            a.apply(vector);
            b.apply(vector);
            for (CircuitDef.Port out : outputs) {
                Value x = a.get(out.name()), y = b.get(out.name());
                if (!x.equals(y)) return Optional.of(new Mismatch(out.name(), java.util.Collections.unmodifiableMap(new LinkedHashMap<>(vector)), x, y, cycle));
            }
            return Optional.empty();
        }
    }

    private static final class Harness {
        final Elaboration e;
        final Simulator sim;
        final CompiledSimulator compiled;

        Harness(Elaboration e, Engine engine) {
            this.e = e;
            if (engine == Engine.EVENT) {
                sim = new Simulator(e.netlist());
                sim.settle();
                compiled = null;
            } else {
                sim = null;
                compiled = new CompiledSimulator(e.netlist());
            }
        }

        void apply(Map<String, Value> vector) {
            vector.forEach((port, v) -> {
                if (sim != null) e.input(port).set(sim, v);
                else compiled.set(e.input(port), v);
            });
            if (sim != null) sim.settle();
            else compiled.settle();
        }

        Value get(String port) {
            return sim != null ? e.port(port).value() : compiled.get(e.port(port));
        }
    }
}
