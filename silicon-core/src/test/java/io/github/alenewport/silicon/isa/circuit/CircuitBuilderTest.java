package io.github.alenewport.silicon.isa.circuit;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Input;
import org.junit.jupiter.api.Test;

class CircuitBuilderTest {
    private static Input[] inputs(Netlist nl, Net[] nets) {
        Input[] in = new Input[nets.length];
        for (int i = 0; i < nets.length; i++) in[i] = nl.add("in." + nets[i].name(), new Input(1), nets[i]);
        return in;
    }

    private static void set(Simulator sim, Input[] in, long v) {
        for (int i = 0; i < in.length; i++) in[i].set(sim, (v >>> i) & 1);
    }

    private static long get(Net[] bits) {
        long v = 0;
        for (int i = 0; i < bits.length; i++) v |= bits[i].value().asLong() << i;
        return v;
    }

    @Test
    void adderIsExhaustivelyCorrect() {
        Netlist nl = new Netlist();
        CircuitBuilder b = new CircuitBuilder(nl);
        Net[] x = b.bus("x", 4), y = b.bus("y", 4);
        Net cin = b.net("cin");
        Input[] ix = inputs(nl, x), iy = inputs(nl, y), ic = inputs(nl, new Net[]{cin});
        Net[] sum = b.scope("add").adder(x, y, cin);
        Simulator sim = new Simulator(nl);
        for (int a = 0; a < 16; a++)
            for (int c = 0; c < 16; c++)
                for (int ci = 0; ci < 2; ci++) {
                    set(sim, ix, a);
                    set(sim, iy, c);
                    set(sim, ic, ci);
                    sim.settle();
                    assertEquals(a + c + ci, get(sum), a + "+" + c + "+" + ci);
                }
        assertEquals("add.cout", sum[4].name());
    }

    @Test
    void incrementDecoderAndMux() {
        Netlist nl = new Netlist();
        CircuitBuilder b = new CircuitBuilder(nl);
        Net[] x = b.bus("x", 3);
        Net s = b.net("s");
        Input[] ix = inputs(nl, x), is = inputs(nl, new Net[]{s});
        Net[] inc = b.scope("inc").increment(x);
        Net[] dec = b.decoder("d", x);
        Net[] mux = b.mux(s, x, inc);
        Simulator sim = new Simulator(nl);
        for (int v = 0; v < 8; v++)
            for (int sel = 0; sel < 2; sel++) {
                set(sim, ix, v);
                set(sim, is, sel);
                sim.settle();
                assertEquals((v + 1) & 7, get(inc));
                assertEquals(1L << v, get(dec));
                assertEquals(sel == 0 ? v : (v + 1) & 7, get(mux));
            }
    }

    @Test
    void registerLoadsOnEnabledRisingEdgeAndResets() {
        Netlist nl = new Netlist();
        CircuitBuilder b = new CircuitBuilder(nl);
        Net[] d = b.bus("d", 4);
        Net clk = b.net("clk"), en = b.net("en"), rst = b.net("rst");
        Input[] id = inputs(nl, d), ic = inputs(nl, new Net[]{clk}), ie = inputs(nl, new Net[]{en}), ir = inputs(nl, new Net[]{rst});
        Net[] q = b.register("r", d, clk, en, rst, 0b1010);
        Simulator sim = new Simulator(nl);
        set(sim, ir, 1);
        sim.settle();
        assertEquals(0b1010, get(q));
        set(sim, ir, 0);
        set(sim, id, 0b0110);
        set(sim, ic, 1);
        sim.settle();
        assertEquals(0b1010, get(q), "disabled");
        set(sim, ic, 0);
        set(sim, ie, 1);
        sim.settle();
        set(sim, ic, 1);
        sim.settle();
        assertEquals(0b0110, get(q));
        assertEquals("r.q3", q[3].name());
    }

    @Test
    void romReadsContentsAndPropagatesUnknownAddresses() {
        Netlist nl = new Netlist();
        CircuitBuilder b = new CircuitBuilder(nl);
        Net[] addr = b.bus("a", 2), data = b.bus("q", 4);
        Input[] ia = inputs(nl, addr);
        Net[] pins = {addr[0], addr[1], data[0], data[1], data[2], data[3]};
        nl.add("rom", new Rom(2, 4, new long[]{3, 9, 15}), pins);
        Simulator sim = new Simulator(nl);
        long[] want = {3, 9, 15, 0};
        for (int a = 0; a < 4; a++) {
            set(sim, ia, a);
            sim.settle();
            assertEquals(want[a], get(data));
        }
        ia[0].set(sim, Value.X);
        sim.settle();
        assertEquals(Value.X, data[0].value());
    }
}
