package io.github.alenewport.silicon.logic.hier;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.hier.Equivalence.Engine;
import io.github.alenewport.silicon.logic.hier.Equivalence.Mismatch;
import io.github.alenewport.silicon.logic.parts.Constant;
import io.github.alenewport.silicon.logic.parts.Counter;
import io.github.alenewport.silicon.logic.parts.Gate;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class EquivalenceTest {
    @Test
    void rippleAdderEqualsAdderExhaustivelyForWidthsOneToEight() {
        for (int n = 1; n <= 8; n++) {
            Optional<Mismatch> m = Equivalence.exhaustive(ExampleCircuits.rippleAdder(n), ExampleCircuits.behavioralAdder(n), Engine.COMPILED);
            assertEquals(Optional.empty(), m, "width " + n);
        }
        assertEquals(Optional.empty(), Equivalence.exhaustive(ExampleCircuits.rippleAdder(4), ExampleCircuits.behavioralAdder(4), Engine.EVENT));
    }

    @Test
    void rippleAdderEqualsAdderOnRandomVectorsAt32Bits() {
        CircuitDef ripple = ExampleCircuits.rippleAdder(32), adder = ExampleCircuits.behavioralAdder(32);
        assertEquals(Optional.empty(), Equivalence.random(ripple, adder, 42, 5000, Engine.COMPILED));
        assertEquals(Optional.empty(), Equivalence.random(ripple, adder, 7, 500, Engine.EVENT));
    }

    @Test
    void flipFlopCounterEqualsCounterInLockStep() {
        for (Engine e : Engine.values())
            assertEquals(Optional.empty(), Equivalence.sequential(ExampleCircuits.counterFromFlipFlops(4), ExampleCircuits.behavioralCounter(4), "clk", 1, 40, e), e.name());
    }

    @Test
    void findsABrokenCarry() {
        CircuitDef badFa = new CircuitDef("fa")
                .input("a", 1).input("b", 1).input("cin", 1).output("sum", 1).output("cout", 1)
                .wire("x", 1).wire("g", 1).wire("p", 1)
                .part("x1", () -> new Gate(Gate.Op.XOR), "a", "b", "x")
                .part("x2", () -> new Gate(Gate.Op.XOR), "x", "cin", "sum")
                .part("a1", () -> new Gate(Gate.Op.AND), "a", "b", "g")
                .part("a2", () -> new Gate(Gate.Op.AND), "x", "cin", "p")
                .part("o1", () -> new Gate(Gate.Op.AND), "g", "p", "cout"); // should be OR
        CircuitDef good = ExampleCircuits.fullAdderFromGates();
        Mismatch m = Equivalence.exhaustive(good, badFa, Engine.EVENT).orElseThrow();
        assertEquals("cout", m.output());
        assertEquals(Value.ONE, m.expected());
        assertEquals(Value.ZERO, m.actual());
        assertTrue(m.toString().contains("cout"), m.toString());
        assertTrue(Equivalence.random(good, badFa, 3, 100, Engine.COMPILED).isPresent());
    }

    @Test
    void findsASequentialDifference() {
        CircuitDef down = new CircuitDef("down").input("clk", 1).output("q", 4).wire("zero", 1)
                .part("gnd", () -> new Constant(Value.ZERO), "zero")
                .part("cnt", () -> new Counter(4), "clk", null, "zero", null, null, null, "q", null);
        Mismatch m = Equivalence.sequential(ExampleCircuits.behavioralCounter(4), down, "clk", 1, 10, Engine.COMPILED).orElseThrow();
        assertEquals(1, m.cycle());
        assertEquals(1, m.expected().asLong());
        assertEquals(15, m.actual().asLong());
    }

    @Test
    void rejectsIncompatibleDesigns() {
        assertThrows(IllegalArgumentException.class,
                () -> Equivalence.exhaustive(ExampleCircuits.rippleAdder(2), ExampleCircuits.behavioralAdder(3), Engine.EVENT));
        assertThrows(IllegalArgumentException.class,
                () -> Equivalence.exhaustive(ExampleCircuits.rippleAdder(16), ExampleCircuits.behavioralAdder(16), Engine.EVENT));
        assertThrows(IllegalArgumentException.class,
                () -> Equivalence.sequential(ExampleCircuits.rippleAdder(2), ExampleCircuits.behavioralAdder(2), "clk", 1, 1, Engine.EVENT));
    }
}
