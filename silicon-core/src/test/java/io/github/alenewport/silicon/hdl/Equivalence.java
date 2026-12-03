package io.github.alenewport.silicon.hdl;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.logic.parts.Probe;
import io.github.alenewport.silicon.schematic.Elaboration;
import io.github.alenewport.silicon.schematic.Elaborator;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Simulates a reference design and a candidate side by side and compares every output port after
 * every input change: exhaustively for at most 12 input bits, otherwise with seeded random
 * vectors. Clock inputs are pulsed after each vector. Outputs the reference reports as unknown
 * (X/Z, e.g. before a register is first loaded) are skipped; everything else must match exactly.
 * With {@code timed}, outputs are also compared after each of the first {@code timed} time units
 * following a change, so propagation delays must agree too.
 */
final class Equivalence {
    private Equivalence() { }

    /** A simulated design: its input ports and a way to read an output port. */
    record Dut(Simulator sim, Map<String, Input> inputs, Set<String> outputs, Function<String, Value> out) { }

    static Dut of(HdlDesign d) {
        return new Dut(new Simulator(d.netlist()), d.inputs(), d.outputs().keySet(), n -> d.outputs().get(n).value());
    }

    /** The project's main circuit, after a save/load round trip (the schematic must survive saving). */
    static Dut of(Project project) {
        Project p = ProjectIO.fromJson(ProjectIO.toJson(project));
        Elaboration e = Elaborator.elaborate(p);
        assertEquals(List.of(), e.diagnostics(), "schematic elaborates cleanly");
        Set<String> outs = new java.util.TreeSet<>();
        Project.ports(p.circuit(p.mainCircuit()), PartLibrary.PIN_OUT).forEach(x -> outs.add(x.id()));
        return new Dut(new Simulator(e.netlist()), e.inputs(), outs, n -> ((Probe) e.component(n)).value());
    }

    static int check(Dut ref, Dut dut, long seed, Set<String> clocks, int timed) {
        assertEquals(ref.inputs().keySet(), dut.inputs().keySet(), "same input ports");
        assertTrue(dut.outputs().containsAll(ref.outputs()), "outputs " + ref.outputs() + " present in " + dut.outputs());
        Map<String, Integer> widths = new TreeMap<>();
        int bits = 0;
        for (var en : ref.inputs().entrySet()) {
            int w = en.getValue().outputWidth(0);
            assertEquals(w, dut.inputs().get(en.getKey()).outputWidth(0), "width of " + en.getKey());
            if (!clocks.contains(en.getKey())) {
                widths.put(en.getKey(), w);
                bits += w;
            }
        }
        Random rnd = new Random(seed);
        int vectors = bits <= 12 ? 1 << bits : 400, compared = 0;
        for (int v = 0; v < vectors; v++) {
            long vec = bits <= 12 ? v : rnd.nextLong();
            for (var en : widths.entrySet()) {
                long x = vec & Value.mask(en.getValue());
                vec >>>= Math.min(63, en.getValue());
                ref.inputs().get(en.getKey()).set(ref.sim(), x);
                dut.inputs().get(en.getKey()).set(dut.sim(), x);
            }
            compared += compare(ref, dut, timed, "vector " + v);
            for (String clk : clocks)
                for (int level : new int[]{1, 0}) {
                    ref.inputs().get(clk).set(ref.sim(), level);
                    dut.inputs().get(clk).set(dut.sim(), level);
                    compared += compare(ref, dut, timed, "vector " + v + " " + clk + "=" + level);
                }
        }
        assertTrue(compared > vectors / 2, "too few known outputs compared: " + compared);
        return compared;
    }

    private static int compare(Dut ref, Dut dut, int timed, String where) {
        int n = 0;
        for (int t = 1; t <= timed; t++) {
            ref.sim().run(1);
            dut.sim().run(1);
            n += outputs(ref, dut, where + " +" + t);
        }
        ref.sim().settle();
        dut.sim().settle();
        return n + outputs(ref, dut, where);
    }

    private static int outputs(Dut ref, Dut dut, String where) {
        int n = 0;
        for (String o : ref.outputs()) {
            Value h = ref.out().apply(o);
            if (!h.isFullyKnown()) continue;
            assertEquals(h, dut.out().apply(o), "output " + o + " at " + where);
            n++;
        }
        return n;
    }
}
