package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/** Wires one component to an Input per input pin and runs it in the event simulator. */
final class PartBench {
    final Netlist netlist = new Netlist();
    final Input[] inputs;
    final Net[] outputs;
    final Simulator sim;

    PartBench(Component c) {
        int ni = c.inputCount(), no = c.outputCount();
        inputs = new Input[ni];
        outputs = new Net[no];
        Net[] pins = new Net[ni + no];
        for (int i = 0; i < ni; i++) {
            pins[i] = netlist.net("in" + i, c.inputWidth(i));
            inputs[i] = netlist.add("I" + i, new Input(c.inputWidth(i)), pins[i]);
        }
        for (int i = 0; i < no; i++) pins[ni + i] = outputs[i] = netlist.net("out" + i, c.outputWidth(i));
        netlist.add("dut", c, pins);
        sim = new Simulator(netlist);
        sim.settle();
    }

    /** Applies the given input values (null keeps the current one) and settles. */
    Value[] apply(Value... in) {
        for (int i = 0; i < in.length; i++) if (in[i] != null) inputs[i].set(sim, in[i]);
        sim.settle();
        return outs();
    }

    /** Applies values parsed from 0/1/X/Z strings. */
    Value[] apply(String... in) {
        Value[] v = new Value[in.length];
        for (int i = 0; i < in.length; i++) v[i] = in[i] == null ? null : Value.parse(in[i]);
        return apply(v);
    }

    Value[] outs() {
        Value[] r = new Value[outputs.length];
        for (int i = 0; i < r.length; i++) r[i] = outputs[i].value();
        return r;
    }

    String out(int i) { return outputs[i].value().toBinaryString(); }

    /** Pulses input {@code clk} 0 -> 1 -> 0, settling after each change. */
    void clock(int clk) {
        inputs[clk].set(sim, 1);
        sim.settle();
        inputs[clk].set(sim, 0);
        sim.settle();
    }
}
