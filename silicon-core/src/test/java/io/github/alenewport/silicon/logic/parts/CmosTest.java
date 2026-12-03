package io.github.alenewport.silicon.logic.parts;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** CMOS gates built from switch-level transistors, checked against the gate models. */
class CmosTest {
    private static final Value[] FOUR = {Value.ZERO, Value.ONE, Value.X, Value.Z};

    private record Cmos(Netlist nl, Input[] in, Net y) { }

    private static Cmos build(String kind) {
        Netlist nl = new Netlist();
        Net vdd = nl.net("vdd", 1), gnd = nl.net("gnd", 1), a = nl.net("a", 1), b = nl.net("b", 1), y = nl.net("y", 1), mid = nl.net("mid", 1);
        nl.add("power", new Constant(Value.ONE), vdd);
        nl.add("ground", new Constant(Value.ZERO), gnd);
        Input ia = nl.add("A", new Input(1), a), ib = nl.add("B", new Input(1), b);
        switch (kind) {
            case "NOT" -> {
                nl.add("p", new Pmos(), a, vdd, y);
                nl.add("n", new Nmos(), a, gnd, y);
            }
            case "NAND" -> { // pull-up: two PMOS in parallel; pull-down: two NMOS in series
                nl.add("pa", new Pmos(), a, vdd, y);
                nl.add("pb", new Pmos(), b, vdd, y);
                nl.add("nb", new Nmos(), b, gnd, mid);
                nl.add("na", new Nmos(), a, mid, y);
            }
            case "NOR" -> { // pull-up: two PMOS in series; pull-down: two NMOS in parallel
                nl.add("pa", new Pmos(), a, vdd, mid);
                nl.add("pb", new Pmos(), b, mid, y);
                nl.add("na", new Nmos(), a, gnd, y);
                nl.add("nb", new Nmos(), b, gnd, y);
            }
            default -> throw new IllegalArgumentException(kind);
        }
        return new Cmos(nl, new Input[]{ia, ib}, y);
    }

    private static Value model(String kind, Value a, Value b) {
        return switch (kind) {
            case "NOT" -> a.not();
            case "NAND" -> Gate.apply(Gate.Op.NAND, new Value[]{a, b});
            default -> Gate.apply(Gate.Op.NOR, new Value[]{a, b});
        };
    }

    /**
     * Exhaustive over {0,1,X,Z}: two-valued inputs match the gate model exactly. With X/Z inputs the
     * transistor circuit is sound but may be more pessimistic (X where the gate model knows the
     * answer), because a possibly-conducting transistor cannot express "1 or Z".
     */
    private static List<String> check(String kind) {
        Cmos c = build(kind);
        Simulator sim = new Simulator(c.nl);
        List<String> pessimistic = new ArrayList<>();
        int inputs = kind.equals("NOT") ? 1 : 2;
        for (Value a : FOUR)
            for (Value b : inputs == 1 ? new Value[]{Value.ZERO} : FOUR) {
                c.in[0].set(sim, a);
                c.in[1].set(sim, b);
                sim.settle();
                Value got = c.y.value(), want = model(kind, a, b);
                String label = kind + "(" + a + (inputs == 2 ? "," + b : "") + ")";
                if (a.isFullyKnown() && b.isFullyKnown()) assertEquals(want, got, label);
                else if (!got.equals(want)) {
                    assertEquals(Value.X, got, label + " must be X when it differs");
                    pessimistic.add(label);
                }
            }
        return pessimistic;
    }

    @Test
    void inverterMatchesExactly() {
        assertEquals(List.of(), check("NOT"));
    }

    @Test
    void nandMatchesOnKnownInputsAndIsSoundOnUnknown() {
        assertEquals(List.of("NAND(0,X)", "NAND(0,Z)", "NAND(X,0)", "NAND(Z,0)"), check("NAND"));
    }

    @Test
    void norMatchesOnKnownInputsAndIsSoundOnUnknown() {
        assertEquals(List.of("NOR(1,X)", "NOR(1,Z)", "NOR(X,1)", "NOR(Z,1)"), check("NOR"));
    }

    @Test
    void transistorSwitchTable() {
        PartBench n = new PartBench(new Nmos()), p = new PartBench(new Pmos());
        String[][] cases = { // gate, source, nmos drain, pmos drain
                {"1", "0", "0", "Z"}, {"1", "1", "1", "Z"}, {"1", "Z", "Z", "Z"},
                {"0", "1", "Z", "1"}, {"0", "Z", "Z", "Z"},
                {"X", "1", "X", "X"}, {"X", "Z", "Z", "Z"}, {"Z", "0", "X", "X"}};
        for (String[] c : cases) {
            assertEquals(c[2], n.apply(c[0], c[1])[0].toBinaryString(), "nmos " + c[0] + c[1]);
            assertEquals(c[3], p.apply(c[0], c[1])[0].toBinaryString(), "pmos " + c[0] + c[1]);
        }
    }
}
