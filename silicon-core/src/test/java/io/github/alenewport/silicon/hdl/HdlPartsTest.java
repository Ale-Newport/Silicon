package io.github.alenewport.silicon.hdl;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Probe;
import io.github.alenewport.silicon.schematic.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class HdlPartsTest {
    static PartLibrary library() {
        PartLibrary lib = new PartLibrary();
        PartLibrary.standard().all().forEach(lib::register);
        return lib;
    }

    /** Places an HDL part at the origin with PIN_IN/PIN_OUT parts touching each of its pins. */
    static Elaboration place(PartLibrary lib, PartType t) {
        Project p = new Project("p");
        Schematic s = p.addCircuit(new Schematic("main"));
        s.add(new Part("u", t.id(), new Point(0, 0)));
        for (PartType.Pin pin : t.pins(s.part("u"))) {
            Point at = pin.offset();
            s.add(pin.output()
                    ? new Part(pin.name(), PartLibrary.PIN_OUT, at).set("width", pin.width()).set("label", pin.name())
                    : new Part(pin.name(), PartLibrary.PIN_IN, new Point(at.x() - 2, at.y())).set("width", pin.width()).set("label", pin.name()));
        }
        Elaboration e = Elaborator.elaborate(p, "main", lib);
        assertEquals(List.of(), e.diagnostics());
        return e;
    }

    static Value probe(Elaboration e, String id) { return ((Probe) e.component(id)).value(); }

    @Test
    void combinationalModuleBehavesLikeItsSource() {
        PartLibrary lib = library();
        PartType t = HdlParts.register(lib, HdlExamplesTest.example("ripple_adder4"), "ripple_adder4");
        assertEquals("HDL:ripple_adder4", t.id());
        assertSame(t, lib.get("HDL:ripple_adder4"));
        Elaboration e = place(lib, t);
        assertFalse(e.netlist().components().stream().anyMatch(c -> c.isSequential()));
        Simulator sim = new Simulator(e.netlist());
        for (int v = 0; v < 512; v++) {
            e.inputs().get("a").set(sim, v & 15);
            e.inputs().get("b").set(sim, v >> 4 & 15);
            e.inputs().get("cin").set(sim, v >> 8);
            sim.settle();
            int sum = (v & 15) + (v >> 4 & 15) + (v >> 8);
            assertEquals(Value.of(4, sum & 15), probe(e, "sum"), "vector " + v);
            assertEquals(Value.of(sum > 15), probe(e, "cout"), "vector " + v);
        }
    }

    @Test
    void sequentialModuleAndInternalDelaysFollowCircuitTime() {
        PartLibrary lib = library();
        String src = HdlExamplesTest.example("counter4") + "\nmodule slow(input a, output y); assign #3 y = ~a; endmodule\n";
        Elaboration e = place(lib, HdlParts.register(lib, src, "counter4"));
        Simulator sim = new Simulator(e.netlist());
        e.inputs().get("rst").set(sim, 1);
        sim.settle();
        e.inputs().get("rst").set(sim, 0);
        e.inputs().get("en").set(sim, 1);
        for (int i = 0; i < 17; i++) {
            e.inputs().get("clk").set(sim, 1);
            sim.settle();
            e.inputs().get("clk").set(sim, 0);
            sim.settle();
        }
        assertEquals(Value.of(4, 1), probe(e, "count"));

        PartLibrary lib2 = library();
        Elaboration d = place(lib2, HdlParts.register(lib2, src, "slow"));
        Simulator s2 = new Simulator(d.netlist());
        s2.run(10);
        assertEquals(Value.ONE, probe(d, "y"));
        d.inputs().get("a").set(s2, 1);
        s2.run(2);
        assertEquals(Value.ONE, probe(d, "y"), "not yet");
        s2.run(1);
        assertEquals(Value.ZERO, probe(d, "y"), "after the module's own #3");
    }

    @Test
    void badSourcesAndInoutsAreRejected() {
        PartLibrary lib = library();
        assertThrows(HdlException.class, () -> HdlParts.register(lib, "module m(input a); assign b = a; endmodule", "m"));
        HdlException e = assertThrows(HdlException.class, () -> HdlParts.register(lib, "module m(inout a); endmodule", "m"));
        assertTrue(e.getMessage().contains("inout"), e.getMessage());
        HdlParts.register(lib, "module m(input a, output y); assign y = a; endmodule", "m");
        assertThrows(IllegalArgumentException.class, () -> HdlParts.register(lib, "module m(input a, output y); assign y = a; endmodule", "m"));
    }
}
