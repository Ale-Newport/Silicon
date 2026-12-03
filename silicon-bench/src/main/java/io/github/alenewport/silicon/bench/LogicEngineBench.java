package io.github.alenewport.silicon.bench;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.parts.Gate;
import io.github.alenewport.silicon.logic.parts.Input;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/**
 * Event-driven engine throughput: a gate-level 64-bit ripple-carry adder (5 gates per bit) whose
 * inputs change every operation, so each op propagates a full carry chain.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 2)
@Fork(1)
public class LogicEngineBench {
    @Param({"64"})
    int bits;

    private Simulator sim;
    private Input[] ia, ib;
    private long x = 1;

    @Setup
    public void setup() {
        Netlist flat = new Netlist();
        Net carry = flat.net("c0", 1);
        flat.add("cin", new Input(1), carry);
        ia = new Input[bits];
        ib = new Input[bits];
        for (int i = 0; i < bits; i++) {
            Net na = flat.net("a" + i, 1), nb = flat.net("b" + i, 1);
            ia[i] = flat.add("A" + i, new Input(1), na);
            ib[i] = flat.add("B" + i, new Input(1), nb);
            Net p = flat.net(1), g = flat.net(1), t = flat.net(1), s = flat.net("s" + i, 1), co = flat.net("c" + (i + 1), 1);
            flat.add("x1_" + i, new Gate(Gate.Op.XOR), na, nb, p);
            flat.add("x2_" + i, new Gate(Gate.Op.XOR), p, carry, s);
            flat.add("a1_" + i, new Gate(Gate.Op.AND), na, nb, g);
            flat.add("a2_" + i, new Gate(Gate.Op.AND), p, carry, t);
            flat.add("o_" + i, new Gate(Gate.Op.OR), g, t, co);
            carry = co;
        }
        sim = new Simulator(flat);
        sim.settle();
    }

    /** One 64-bit addition with fresh operands: drive inputs, settle the carry chain. */
    @Benchmark
    public long rippleAdd() {
        x = x * 6364136223846793005L + 1442695040888963407L;
        for (int i = 0; i < bits; i++) {
            ia[i].set(sim, x >>> i & 1);
            ib[i].set(sim, ~x >>> i & 1);
        }
        sim.settle();
        return sim.eventsProcessed();
    }
}
