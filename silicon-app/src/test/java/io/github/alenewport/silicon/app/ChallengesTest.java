package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.app.Challenges.CircuitChallenge;
import io.github.alenewport.silicon.app.Challenges.ProgramChallenge;
import io.github.alenewport.silicon.app.Challenges.Result;
import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import io.github.alenewport.silicon.schematic.Schematic;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The learning path's validators: references pass, starters and common mistakes fail with a reason. */
class ChallengesTest {
    private static Result check(Challenges.Challenge c, boolean reference) {
        return switch (c) {
            case CircuitChallenge cc -> Challenges.check(cc, roundTrip(reference ? cc.reference().get() : cc.starter()));
            case ProgramChallenge pc -> Challenges.check(pc, reference ? pc.reference() : pc.starter());
        };
    }

    /** What the app checks: the project as saved, not the object that built it. */
    private static Project roundTrip(Project p) { return ProjectIO.fromJson(ProjectIO.toJson(p)); }

    private static CircuitChallenge circuit(String id) { return (CircuitChallenge) Challenges.byId(id); }

    @Test
    void everyReferenceSolutionPassesAndEveryStarterFails() {
        Set<String> ids = new HashSet<>();
        for (Challenges.Challenge c : Challenges.all()) {
            assertTrue(ids.add(c.id()), "unique id " + c.id());
            Result ref = check(c, true);
            assertTrue(ref.passed(), c.id() + ": " + ref.message());
            Result start = check(c, false);
            assertFalse(start.passed(), c.id() + " starter must not pass");
            assertFalse(start.message().isBlank(), c.id());
        }
        assertEquals(12, ids.size());
        assertEquals("not-from-nand", Challenges.all().getFirst().id(), "gates come first");
        assertInstanceOf(ProgramChallenge.class, Challenges.all().getLast(), "programs come last");
    }

    @Test
    void referenceCircuitsShowNoWarningsInTheEditor() {
        try (SimEngine engine = new SimEngine()) {
            for (Challenges.Challenge c : Challenges.all())
                if (c instanceof CircuitChallenge cc) {
                    Project p = cc.reference().get();
                    engine.load(ProjectIO.toJson(p), p.mainCircuit(), 1);
                    engine.sync();
                    assertEquals(List.of(), engine.frame().diagnostics(), c.id());
                }
        }
    }

    @Test
    void startersExplainWhatIsMissing() {
        assertEquals("Output \"y\" is not driven by anything: connect it to your circuit.", check(circuit("xor"), false).message());
        assertTrue(check(Challenges.byId("sum-array"), false).message().contains("main returned 0 instead of 14"), check(Challenges.byId("sum-array"), false).message());
        assertTrue(check(Challenges.byId("fibonacci"), false).message().contains("With n = 1, main returned 0 instead of 1"));
        assertTrue(check(Challenges.byId("reverse"), false).message().contains("printed \"\" instead of \"olleh\\n\""), check(Challenges.byId("reverse"), false).message());
    }

    @Test
    void forbiddenPartsAreRejectedEvenInsideSubcircuits() {
        CircuitChallenge xor = circuit("xor");
        Project p = xor.starter();
        Schematic inner = p.addCircuit(new Schematic("helper"));
        inner.add(new Part("g", "XOR", new Point(0, 0)));
        p.circuit(p.mainCircuit()).add(new Part("u1", PartLibrary.SUB, new Point(10, 10)).set("circuit", "helper"));
        Result r = Challenges.check(xor, roundTrip(p));
        assertFalse(r.passed());
        assertEquals("This challenge does not allow the XOR gate part (on sheet \"helper\"). Build it from simpler parts.", r.message());

        Project nand = circuit("not-from-nand").starter();
        nand.circuit(nand.mainCircuit()).add(new Part("n", "NOT", new Point(10, 0)));
        assertTrue(Challenges.check(circuit("not-from-nand"), nand).message().contains("NOT gate"));
    }

    @Test
    void wrongOrMissingPinsAreReported() {
        CircuitChallenge add = circuit("adder-4");
        Project p = add.reference().get();
        p.circuit(p.mainCircuit()).part("a").set("width", 3);
        assertEquals("The input pin \"a\" must be 4 bits wide, not 3.", Challenges.check(add, roundTrip(p)).message());
        Project q = add.reference().get();
        q.circuit(q.mainCircuit()).parts().remove(q.circuit(q.mainCircuit()).part("cout"));
        assertEquals("Add an output pin labelled \"cout\" to the main circuit.", Challenges.check(add, roundTrip(q)).message());
    }

    @Test
    void wrongBehaviourNamesTheFailingInputs() {
        // A half adder whose carry is an OR gate: wrong only for a=1 b=1.
        Project p = circuit("half-adder").reference().get();
        Schematic s = p.circuit(p.mainCircuit());
        Part and = s.parts().stream().filter(x -> x.type().equals("AND")).findFirst().orElseThrow();
        s.parts().set(s.parts().indexOf(and), new Part(and.id(), "OR", and.position()));
        Result r = Challenges.check(circuit("half-adder"), roundTrip(p));
        assertFalse(r.passed());
        assertEquals("With a=1 b=0: carry should be 0 but is 1.", r.message());
    }

    @Test
    void oscillationIsReportedInsteadOfHanging() {
        CircuitChallenge c = circuit("not-from-nand");
        Project p = c.starter();
        Schematic s = p.circuit(p.mainCircuit());
        // y = NAND(a, y): oscillates while a = 1.
        s.add(new Part("g", "NAND", new Point(10, 0)));
        s.wire(2, 0, 10, 0).wire(14, 1, 20, 1).wire(20, 0, 20, 1).wire(20, 0, 36, 0);
        s.wire(20, 1, 20, 6).wire(20, 6, 8, 6).wire(8, 6, 8, 2).wire(8, 2, 10, 2);
        Result r = Challenges.check(c, roundTrip(p));
        assertFalse(r.passed());
        assertTrue(r.message().contains("oscillates"), r.message());
    }

    @Test
    void programsThatNeverFinishOrCrashAreReported() {
        ProgramChallenge sum = (ProgramChallenge) Challenges.byId("sum-array");
        assertTrue(Challenges.check(sum, sum.starter().replace("li a0, 0                # replace with the sum\n", "1: j 1b\n")).message()
                .contains("did not finish within"));
        assertTrue(Challenges.check(sum, sum.starter().replace("li a0, 0                # replace with the sum\n", "lw a0, 0(zero)\n")).message()
                .contains("it crashed: trap"));
        assertTrue(Challenges.check(sum, sum.starter().replace("count:", "total:").replace(".globl count", ".globl total")).message()
                .startsWith("Keep the count and array labels"));
        assertTrue(Challenges.check(sum, "main: oops\n").message().startsWith("It does not build yet: sum.s:1:"));
        ProgramChallenge rev = (ProgramChallenge) Challenges.byId("reverse");
        assertTrue(Challenges.check(rev, rev.reference().replace("if (c == '\\n') break;", "")).message().contains("still waiting for console input"));
    }
}
