package io.github.alenewport.silicon.hdl;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Probe;
import io.github.alenewport.silicon.schematic.Elaboration;
import io.github.alenewport.silicon.schematic.Elaborator;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Simulates an HDL design and a schematic side by side and compares every output port after
 * every input change: exhaustively for at most 12 input bits, otherwise with seeded random
 * vectors. Clock inputs are pulsed after each vector. Outputs the HDL reports as unknown (X/Z
 * before a register is first loaded or reset) are skipped; everything else must match exactly.
 */
final class Equivalence {
    private Equivalence() { }

    /** Returns how many output values were compared. */
    static int check(HdlDesign hdl, Project project, long seed, Set<String> clocks) {
        Project p = ProjectIO.fromJson(ProjectIO.toJson(project));   // the schematic must also survive saving
        Elaboration e = Elaborator.elaborate(p);
        assertEquals(List.of(), e.diagnostics(), "translated schematic elaborates cleanly");
        Simulator hs = new Simulator(hdl.netlist()), ss = new Simulator(e.netlist());
        List<String> ins = new ArrayList<>();
        int bits = 0;
        for (var en : hdl.inputs().entrySet())
            if (!clocks.contains(en.getKey())) {
                ins.add(en.getKey());
                bits += en.getValue().outputWidth(0);
            }
        assertEquals(hdl.inputs().keySet(), e.inputs().keySet(), "same input ports");
        Random rnd = new Random(seed);
        int vectors = bits <= 12 ? 1 << bits : 400, compared = 0;
        for (int v = 0; v < vectors; v++) {
            long vec = bits <= 12 ? v : rnd.nextLong();
            for (String n : ins) {
                int w = hdl.inputs().get(n).outputWidth(0);
                long x = vec & Value.mask(w);
                vec >>>= Math.min(63, w);
                hdl.inputs().get(n).set(hs, x);
                e.inputs().get(n).set(ss, x);
            }
            compared += settleAndCompare(hdl, e, hs, ss, "vector " + v);
            for (String clk : clocks) {
                for (int level : new int[]{1, 0}) {
                    hdl.inputs().get(clk).set(hs, level);
                    e.inputs().get(clk).set(ss, level);
                    compared += settleAndCompare(hdl, e, hs, ss, "vector " + v + " " + clk + "=" + level);
                }
            }
        }
        assertTrue(compared > vectors / 2, "too few known outputs compared: " + compared);
        return compared;
    }

    private static int settleAndCompare(HdlDesign hdl, Elaboration e, Simulator hs, Simulator ss, String where) {
        hs.settle();
        ss.settle();
        int n = 0;
        for (var out : hdl.outputs().entrySet()) {
            Value h = out.getValue().value();
            if (!h.isFullyKnown()) continue;
            assertEquals(h, ((Probe) e.component(out.getKey())).value(), "output " + out.getKey() + " at " + where);
            n++;
        }
        return n;
    }
}
