package io.github.alenewport.silicon.logic.hier;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.parts.Gate;
import io.github.alenewport.silicon.logic.parts.Not;
import java.util.List;
import org.junit.jupiter.api.Test;

class ElaborationTest {
    @Test
    void flattensWithHierarchicalNamesAndDrillDown() {
        CircuitDef top = new CircuitDef("top").input("x", 4).input("y", 4).output("s", 4).output("c", 1)
                .sub("add0", ExampleCircuits.rippleAdder(4), "x", "y", null, "s", "c");
        Elaboration e = top.elaborate();
        assertSame(top, e.definitionAt("top"));
        assertEquals("ripple4", e.definitionAt("top/add0").name());
        assertEquals("fa", e.definitionAt("top/add0/fa3").name());
        assertEquals(List.of("top", "top/add0", "top/add0/fa0", "top/add0/fa1", "top/add0/fa2", "top/add0/fa3"), List.copyOf(e.instances().keySet()));
        assertNotNull(e.netlist().find("top/add0/fa3/x"), "internal wire gets a full path");
        assertSame(e.port("s"), e.net("top/add0/sum"), "a port is the parent's net");
        assertSame(e.net("top/add0/c2"), e.net("top/add0/fa2/cin"));
        assertSame(e.net("top/add0/c2"), e.net("top/add0/fa1/cout"));
        assertNotNull(e.net("top/add0/cin"), "open port gets its own net");
        assertEquals(5, e.componentsUnder("top/add0/fa1").size());
        assertTrue(e.netlist().components().stream().anyMatch(c -> c.name().equals("top/add0/fa1/o1")));
    }

    @Test
    void elaboratedAdderAdds() {
        Elaboration e = ExampleCircuits.rippleAdder(4).elaborate();
        Simulator sim = new Simulator(e.netlist());
        e.input("a").set(sim, 9);
        e.input("b").set(sim, 8);
        e.input("cin").set(sim, 1);
        sim.settle();
        assertEquals(2, e.port("sum").value().asLong());
        assertEquals(1, e.port("cout").value().asLong());
        assertTrue(e.netlist().diagnostics().isEmpty(), e.netlist().diagnostics().toString());
    }

    @Test
    void eachElaborationGetsFreshComponents() {
        CircuitDef d = ExampleCircuits.fullAdderFromGates();
        Elaboration a = d.elaborate(), b = d.elaborate();
        assertNotSame(a.netlist().components().get(0), b.netlist().components().get(0));
        Gate shared = new Gate(Gate.Op.AND);
        CircuitDef bad = new CircuitDef("bad").input("a", 1).output("y", 1).wire("w", 1)
                .part("g1", () -> shared, "a", "a", "y").part("g2", () -> shared, "a", "a", "w");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, bad::elaborate);
        assertTrue(ex.getMessage().contains("bad/g2"), ex.getMessage());
    }

    @Test
    void detectsRecursiveInstantiation() {
        CircuitDef a = new CircuitDef("A").input("i", 1).output("o", 1);
        CircuitDef b = new CircuitDef("B").input("i", 1).output("o", 1).sub("a", a, "i", "o");
        a.sub("b", b, "i", "o");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, a::elaborate);
        assertTrue(ex.getMessage().contains("A -> B -> A"), ex.getMessage());
        CircuitDef self = new CircuitDef("S").input("i", 1);
        self.sub("me", self, "i");
        assertThrows(IllegalArgumentException.class, self::elaborate);
    }

    @Test
    void rejectsBadDefinitions() {
        CircuitDef d = new CircuitDef("d").input("a", 1).output("y", 2);
        assertThrows(IllegalArgumentException.class, () -> d.wire("a", 1), "duplicate net");
        assertThrows(IllegalArgumentException.class, () -> d.wire("p/q", 1), "slash in name");
        assertThrows(IllegalArgumentException.class, () -> d.part("n", Not::new, "a", "nope"), "undeclared net");
        CircuitDef inv = new CircuitDef("inv").input("a", 1).output("y", 1).part("n", Not::new, "a", "y");
        assertThrows(IllegalArgumentException.class, () -> d.sub("i", inv, "a"), "pin count");
        assertThrows(IllegalArgumentException.class, () -> d.sub("i", inv, "a", "y"), "width mismatch");
        d.part("n", Not::new, "a", "y");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, d::elaborate);
        assertTrue(ex.getMessage().startsWith("d/n:"), ex.getMessage());
        assertThrows(IllegalArgumentException.class, () -> d.part("n", Not::new, "a", "a"), "duplicate instance");
    }

    @Test
    void boundsDesignSize() {
        CircuitDef leaf = new CircuitDef("leaf").input("a", 1).output("y", 1).part("n", Not::new, "a", "y");
        CircuitDef level = leaf;
        for (int i = 0; i < 12; i++) {
            CircuitDef next = new CircuitDef("l" + i).input("a", 1).output("y", 1).wire("m", 1);
            next.sub("s0", level, "a", "m").sub("s1", level, "m", "y");
            level = next;
        }
        CircuitDef big = level;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> Elaboration.of(big, 1000));
        assertTrue(ex.getMessage().contains("exceeds"), ex.getMessage());
        assertEquals(4096 + 1, Elaboration.of(big).netlist().components().size(), "4096 inverters + 1 input");
    }
}
