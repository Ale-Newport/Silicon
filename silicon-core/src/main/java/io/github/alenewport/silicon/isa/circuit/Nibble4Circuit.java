package io.github.alenewport.silicon.isa.circuit;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Gate;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.logic.parts.Not;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * The Nibble-4 processor built from gates and D flip-flops: a single-cycle datapath where one
 * rising clock edge executes one instruction. Program memory is two {@link Rom} ports (at PC and
 * PC+1, for the jump address byte); the 16 data nibbles at 0xF0-0xFF are 64 flip-flops with a
 * decoder for writes and an AND-OR multiplexer for reads.
 *
 * <p>Differences from the schema model: instruction fetch always reads the ROM image, so stores
 * never change code (programs must not execute from 0xF0-0xFF), and the reserved operand bits of
 * SHL/SHR/NOP/HLT and jumps are ignored instead of being illegal.
 *
 * <p>Inspectable nets: {@code pc.q0..7}, {@code a.q0..3}, {@code flags.c.q0}, {@code flags.z.q0},
 * {@code halt.q0}, {@code fetch.i0..7} (instruction), {@code fetch.t0..7} (jump target),
 * {@code ctrl.op0..15} (decoded opcode), {@code ctrl.wa/wc/jump}, {@code alu.sum0..3},
 * {@code alu.cout}, {@code alu.res0..3}, {@code ram.sel0..15}, {@code ram.w<k>.q0..3},
 * {@code ram.rd0..3}, {@code next.pc0..7}, and the inputs {@code clk} and {@code rst}.
 */
public final class Nibble4Circuit {
    private static final int LDI = 1, LD = 2, ST = 3, ADD = 4, SUB = 5, AND = 6, OR = 7, XOR = 8, ADDI = 9, SHL = 10,
            SHR = 11, JMP = 12, JZ = 13, JC = 14, HLT = 15;

    private final Netlist nl = new Netlist();
    private final Simulator sim;
    private final Input clk, rst;
    private final Net[] pc, a;
    private final Net[][] ram;
    private final Net c, z, halted;

    /**
     * @param image   256 memory cells (program bytes; cells 0xF0-0xFF seed the data nibbles)
     * @param startPc address the PC takes on reset
     */
    public Nibble4Circuit(long[] image, int startPc) {
        if (image.length != 256) throw new IllegalArgumentException("Nibble-4 images have 256 cells");
        CircuitBuilder b = new CircuitBuilder(nl);
        Net clkN = b.net("clk"), rstN = b.net("rst");
        clk = nl.add("clk", new Input(1), clkN);
        rst = nl.add("rst", new Input(1), rstN);

        // State elements are declared first so their outputs can feed the combinational logic.
        Net[] pcD = b.bus("next.pc", 8), aD = b.scope("alu").bus("res", 4);
        Net run = b.net("ctrl.run"), wa = b.net("ctrl.wa"), wc = b.net("ctrl.wc"), cD = b.net("alu.cnext"), zD = b.net("alu.znext");
        Net haltEn = b.net("ctrl.haltEn");
        pc = b.register("pc", pcD, clkN, run, rstN, startPc);
        a = b.register("a", aD, clkN, wa, rstN, 0);
        c = b.scope("flags").register("c", new Net[]{cD}, clkN, wc, rstN, 0)[0];
        z = b.scope("flags").register("z", new Net[]{zD}, clkN, wa, rstN, 0)[0];
        halted = b.register("halt", new Net[]{b.one()}, clkN, haltEn, rstN, 0)[0];

        // Fetch: instruction byte at PC, jump-target byte at PC+1.
        CircuitBuilder fetch = b.scope("fetch");
        Net[] pc1 = fetch.scope("pc1").increment(pc);
        Net[] pc2hi = fetch.scope("pc2").increment(Arrays.copyOfRange(pc, 1, 8));
        Net[] pc2 = new Net[8];
        pc2[0] = pc[0];
        System.arraycopy(pc2hi, 0, pc2, 1, 7);
        Net[] ins = fetch.bus("i", 8), target = fetch.bus("t", 8);
        rom(fetch, "rom0", image, pc, ins);
        rom(fetch, "rom1", image, pc1, target);
        Net[] n = Arrays.copyOfRange(ins, 0, 4), opBits = Arrays.copyOfRange(ins, 4, 8);

        // Control: one-hot opcode decode and enables.
        CircuitBuilder ctrl = b.scope("ctrl");
        Net[] op = ctrl.decoder("op", opBits);
        nl.add("ctrl.run", new Not(), halted, run);
        and(b, wa, run, ctrl.or(op[LDI], op[LD], op[ADD], op[SUB], op[AND], op[OR], op[XOR], op[ADDI], op[SHL], op[SHR]));
        and(b, wc, run, ctrl.or(op[ADD], op[SUB], op[ADDI], op[SHL], op[SHR]));
        and(b, haltEn, run, op[HLT]);
        Net jump = ctrl.gate(Gate.Op.OR, "jump", op[JMP], ctrl.and(op[JZ], z), ctrl.and(op[JC], c));
        Net twoBytes = ctrl.or(op[JMP], op[JZ], op[JC]);

        // Data RAM: 16 words x 4 bits.
        CircuitBuilder rb = b.scope("ram");
        Net[] sel = rb.decoder("sel", n);
        Net store = rb.and(run, op[ST]);
        ram = new Net[16][];
        for (int k = 0; k < 16; k++)
            ram[k] = rb.register("w" + k, a, clkN, rb.and(store, sel[k]), rstN, image[0xF0 + k] & 0xF);
        Net[] rd = new Net[4];
        for (int bit = 0; bit < 4; bit++) {
            Net[] terms = new Net[16];
            for (int k = 0; k < 16; k++) terms[k] = rb.and(sel[k], ram[k][bit]);
            rd[bit] = rb.gate(Gate.Op.OR, "rd" + bit, terms);
        }

        // ALU: operand select, adder/subtractor, logic, shifts, result select, flags.
        CircuitBuilder alu = b.scope("alu");
        Net[] bOp = alu.mux(alu.or(op[LDI], op[ADDI]), rd, n);
        Net sub = op[SUB];
        Net[] bx = new Net[4];
        for (int i = 0; i < 4; i++) bx[i] = alu.xor(bOp[i], sub);
        Net[] sum = alu.adder(a, bx, sub);
        Net cout = sum[4];
        Net load = alu.or(op[LDI], op[LD]), arith = alu.or(op[ADD], op[SUB], op[ADDI]);
        for (int i = 0; i < 4; i++) {
            Net shl = i == 0 ? null : a[i - 1], shr = i == 3 ? null : a[i + 1];
            Net t1 = alu.and(load, bOp[i]), t2 = alu.and(arith, sum[i]);
            Net t3 = alu.and(op[AND], a[i], bOp[i]), t4 = alu.and(op[OR], alu.or(a[i], bOp[i])), t5 = alu.and(op[XOR], alu.xor(a[i], bOp[i]));
            Net t6 = shl == null ? null : alu.and(op[SHL], shl), t7 = shr == null ? null : alu.and(op[SHR], shr);
            Net[] terms = Stream.of(t1, t2, t3, t4, t5, t6, t7).filter(Objects::nonNull).toArray(Net[]::new);
            or(b, aD[i], terms);
        }
        or(b, cD, alu.and(alu.or(op[ADD], op[ADDI]), cout), alu.and(sub, alu.not(cout)), alu.and(op[SHL], a[3]), alu.and(op[SHR], a[0]));
        nl.add(zD.name(), new Gate(Gate.Op.NOR, 4, 1), aD[0], aD[1], aD[2], aD[3], zD);

        // Next PC.
        CircuitBuilder nx = b.scope("next");
        Net[] seq = nx.mux(twoBytes, pc1, pc2);
        Net[] next = nx.mux(jump, seq, target);
        for (int i = 0; i < 8; i++) or(b, pcD[i], next[i]);

        sim = new Simulator(nl);
        reset();
    }

    private static void rom(CircuitBuilder b, String name, long[] image, Net[] addr, Net[] data) {
        Net[] pins = new Net[16];
        System.arraycopy(addr, 0, pins, 0, 8);
        System.arraycopy(data, 0, pins, 8, 8);
        b.netlist().add("fetch." + name, new Rom(8, 8, image), pins);
    }

    /** Drives the pre-declared net {@code out} with the AND of {@code in}. */
    private static void and(CircuitBuilder b, Net out, Net... in) { drive(b, Gate.Op.AND, out, in); }

    private static void or(CircuitBuilder b, Net out, Net... in) { drive(b, Gate.Op.OR, out, in); }

    private static void drive(CircuitBuilder b, Gate.Op op, Net out, Net... in) {
        Net[] ins = in.length == 1 ? new Net[]{in[0], in[0]} : in;
        Net[] pins = Arrays.copyOf(ins, ins.length + 1);
        pins[ins.length] = out;
        b.netlist().add(out.name(), new Gate(op, ins.length, 1), pins);
    }

    public Netlist netlist() { return nl; }

    public Simulator simulator() { return sim; }

    /** Pulses the asynchronous reset: PC = start, A and flags 0, data nibbles from the image. */
    public void reset() {
        sim.reset();
        clk.set(sim, 0);
        rst.set(sim, 1);
        sim.settle();
        rst.set(sim, 0);
        sim.settle();
    }

    /** One clock cycle (rising then falling edge), which executes one instruction. */
    public void step() {
        clk.set(sim, 1);
        sim.settle();
        clk.set(sim, 0);
        sim.settle();
    }

    private static int read(Net[] bits) {
        int v = 0;
        for (int i = 0; i < bits.length; i++) {
            Value b = bits[i].value();
            if (!b.isFullyKnown()) throw new IllegalStateException("net " + bits[i].name() + " is " + b);
            v |= (int) b.asLong() << i;
        }
        return v;
    }

    public int pc() { return read(pc); }

    public int a() { return read(a); }

    public int carry() { return read(new Net[]{c}); }

    public int zero() { return read(new Net[]{z}); }

    public boolean halted() { return read(new Net[]{halted}) == 1; }

    /** Data nibble {@code k} (address 0xF0 + k). */
    public int ram(int k) { return read(ram[k]); }

    /** Component counts by type (AND, OR, XOR, NOR, NOT, DFF, ROM, Constant, Input). */
    public Map<String, Integer> gateCounts() {
        Map<String, Integer> m = new TreeMap<>();
        for (Component comp : nl.components()) m.merge(comp.typeName(), 1, Integer::sum);
        return m;
    }
}
