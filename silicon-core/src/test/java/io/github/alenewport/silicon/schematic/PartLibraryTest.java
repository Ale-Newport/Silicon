package io.github.alenewport.silicon.schematic;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Probe;
import io.github.alenewport.silicon.logic.parts.Splitter;
import java.util.List;
import org.junit.jupiter.api.Test;

class PartLibraryTest {
    @Test
    void everyPartTypeHasPinsMatchingItsComponent() {
        for (PartType t : PartLibrary.standard().all()) {
            Part p = new Part("p", t.id(), new Point(0, 0));
            List<PartType.Pin> pins = t.pins(p);
            Point size = t.size(p);
            assertTrue(size.x() > 0 && size.y() > 0, t.id());
            Component c = t.create(p);
            if (c == null) continue;
            long ins = pins.stream().filter(x -> !x.output()).count(), outs = pins.size() - ins;
            assertEquals(c.inputCount(), ins, t.id() + " inputs");
            assertEquals(c.outputCount(), outs, t.id() + " outputs");
            int i = 0, o = 0;
            for (PartType.Pin pin : pins) {
                int want = pin.output() ? c.outputWidth(o++) : c.inputWidth(i++);
                assertEquals(want, pin.width(), t.id() + " pin " + pin.name());
            }
        }
        assertTrue(PartLibrary.standard().all().size() >= 45, "library size");
    }

    @Test
    void adderPartSimulatesInASchematic() {
        Project pr = new Project("add");
        Schematic s = pr.addCircuit(new Schematic("main"));
        s.add(new Part("a", PartLibrary.PIN_IN, new Point(-2, 1)).set("width", 8));
        s.add(new Part("b", PartLibrary.PIN_IN, new Point(-2, 3)).set("width", 8));
        s.add(new Part("add", "ADDER", new Point(0, 0)).set("width", 8));   // a(0,1) b(0,3) cin(0,5) sum(6,1) cout(6,3)
        s.add(new Part("s", PartLibrary.PIN_OUT, new Point(6, 1)).set("width", 8));
        s.add(new Part("c", PartLibrary.PIN_OUT, new Point(6, 3)));
        Elaboration e = Elaborator.elaborate(pr);
        assertEquals(List.of(), e.diagnostics());
        Simulator sim = new Simulator(e.netlist());
        e.inputs().get("a").set(sim, 200);
        e.inputs().get("b").set(sim, 100);
        sim.settle();
        assertEquals(Value.of(8, 44), ((Probe) e.component("s")).value());
        assertEquals(Value.ONE, ((Probe) e.component("c")).value());
    }

    @Test
    void badPropertiesBecomeDiagnosticsNotCrashes() {
        Project pr = new Project("bad");
        Schematic s = pr.addCircuit(new Schematic("main"));
        s.add(new Part("sp", "SPLITTER", new Point(0, 0)).set("fields", "40,40"));
        s.add(new Part("rom", "ROM", new Point(10, 0)).set("contents", "zz"));
        s.add(new Part("m", "MUX", new Point(20, 0)).set("select", 99));
        Elaboration e = Elaborator.elaborate(pr);
        assertEquals(3, e.diagnostics().size(), e.diagnostics().toString());
    }

    @Test
    void fieldWidthsThatOverflowAnIntAreRejected() {
        Project pr = new Project("overflow");
        Schematic s = pr.addCircuit(new Schematic("main"));
        s.add(new Part("sp", "SPLITTER", new Point(0, 0)).set("fields", "2147483647,2147483647,4"));
        Elaboration e = Elaborator.elaborate(pr);
        assertEquals(1, e.diagnostics().size(), e.diagnostics().toString());
        assertThrows(IllegalArgumentException.class, () -> new Splitter(Integer.MAX_VALUE, Integer.MAX_VALUE, 4));
    }

    @Test
    void layingOutALargeMemoryDoesNotAllocateIt() {
        var threads = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        for (String type : List.of("RAM", "ROM")) {
            Part p = new Part("m", type, new Point(0, 0)).set("addrBits", 20);
            PartType t = PartLibrary.standard().get(type);
            long before = threads.getCurrentThreadAllocatedBytes();
            t.pins(p);
            t.size(p);
            assertTrue(threads.getCurrentThreadAllocatedBytes() - before < 1 << 20, type + " pins and size allocate the memory");
        }
    }
}
