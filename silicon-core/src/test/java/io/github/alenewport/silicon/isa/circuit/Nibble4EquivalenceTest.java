package io.github.alenewport.silicon.isa.circuit;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.isa.Assembler;
import io.github.alenewport.silicon.isa.IsaCpu;
import io.github.alenewport.silicon.isa.IsaLoader;
import io.github.alenewport.silicon.isa.IsaSpec;
import io.github.alenewport.silicon.isa.Program;
import java.util.Map;
import java.util.Random;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

/** Runs programs on the gate-level Nibble-4 and the schema-driven IsaCpu in lock step. */
class Nibble4EquivalenceTest {
    static final IsaSpec NIBBLE = IsaLoader.bundled("nibble4");

    /** Steps both models; compares PC, A, flags, halt and all 16 data nibbles after each instruction. */
    static int lockStep(Program p, Map<Integer, Integer> ramInit, int maxSteps) {
        long[] image = p.image();
        for (Map.Entry<Integer, Integer> e : ramInit.entrySet()) image[0xF0 + e.getKey()] = e.getValue();
        IsaCpu cpu = new IsaCpu(NIBBLE);
        System.arraycopy(image, 0, cpu.memory(), 0, image.length);
        cpu.reset(p.entry());
        Nibble4Circuit hw = new Nibble4Circuit(image, (int) p.entry());
        compare(cpu, hw, 0);
        int steps = 0;
        while (!cpu.isHalted() && steps < maxSteps) {
            cpu.step();
            hw.step();
            steps++;
            assertNull(cpu.fault());
            compare(cpu, hw, steps);
        }
        return steps;
    }

    private static void compare(IsaCpu cpu, Nibble4Circuit hw, int step) {
        String at = "after instruction " + step + " (pc 0x" + Long.toHexString(cpu.pc()) + ")";
        assertEquals(cpu.pc(), hw.pc(), "PC " + at);
        assertEquals(cpu.register("A"), hw.a(), "A " + at);
        assertEquals(cpu.register("C"), hw.carry(), "C " + at);
        assertEquals(cpu.register("Z"), hw.zero(), "Z " + at);
        assertEquals(cpu.isHalted(), hw.halted(), "halt " + at);
        for (int k = 0; k < 16; k++) assertEquals(cpu.readMemory(0xF0 + k) & 0xF, hw.ram(k), "RAM[" + k + "] " + at);
    }

    private static Program example(String name) {
        return Assembler.assembleOrThrow(NIBBLE, IsaLoader.resource("examples/" + name));
    }

    @Test
    void fibonacciMatchesOnEveryInstruction() {
        for (int n = 0; n <= 7; n++) {
            int steps = lockStep(example("nibble4-fib.asm"), Map.of(3, n), 1000);
            assertTrue(steps > 5);
        }
    }

    @Test
    void multiplyMatchesOnEveryInstruction() {
        for (int x : new int[]{0, 3, 7, 15})
            for (int y : new int[]{0, 1, 5, 15})
                lockStep(example("nibble4-mul.asm"), Map.of(0, x, 1, y), 1000);
    }

    @Test
    void everyInstructionAndFlagPath() {
        Program p = Assembler.assembleOrThrow(NIBBLE, """
                    LDI 9
                    ST 0
                    LDI 12
                    ADD 0       ; 12 + 9 = 21: carry, A = 5
                    JC c1
                    HLT
                c1: SUB 0       ; 5 - 9: borrow
                    JC c2
                    HLT
                c2: AND 0
                    OR 1
                    XOR 0
                    ADDI 15
                    SHL
                    SHR
                    JZ z1
                    NOP
                z1: ST 2
                    LDI 0
                    JZ z2
                    HLT
                z2: JMP end
                    HLT
                end: HLT
                """);
        lockStep(p, Map.of(1, 6), 100);
    }

    /** Random valid programs: jumps go to instruction boundaries, a HLT ends the code. */
    @Property(tries = 60)
    void randomProgramsMatch(@ForAll long seed) {
        Random r = new Random(seed);
        int count = 1 + r.nextInt(40);
        StringBuilder src = new StringBuilder();
        String[] ops = {"NOP", "LDI", "LD", "ST", "ADD", "SUB", "AND", "OR", "XOR", "ADDI", "SHL", "SHR", "JMP", "JZ", "JC", "HLT"};
        for (int i = 0; i < count; i++) {
            String op = ops[r.nextInt(ops.length)];
            src.append("l").append(i).append(": ").append(op);
            if (op.startsWith("J")) src.append(" l").append(r.nextInt(count + 1));
            else if (!op.equals("NOP") && !op.equals("HLT") && !op.startsWith("SH")) src.append(' ').append(r.nextInt(16));
            src.append('\n');
        }
        src.append("l").append(count).append(": HLT\n");
        Map<Integer, Integer> ram = new java.util.HashMap<>();
        for (int k = 0; k < 16; k++) ram.put(k, r.nextInt(16));
        lockStep(Assembler.assembleOrThrow(NIBBLE, src.toString()), ram, 300);
    }

    @Test
    void reportsGateCountsAndSpeed() {
        Program p = example("nibble4-mul.asm");
        Nibble4Circuit hw = new Nibble4Circuit(p.image(), 0);
        Map<String, Integer> counts = hw.gateCounts();
        int gates = counts.entrySet().stream().filter(e -> !e.getKey().equals("DFF") && !e.getKey().equals("ROM")
                && !e.getKey().equals("Input") && !e.getKey().equals("Constant")).mapToInt(Map.Entry::getValue).sum();
        assertEquals(8 + 4 + 2 + 1 + 64, counts.get("DFF"), "PC, A, C, Z, halt, 16x4 RAM");
        assertEquals(2, counts.get("ROM"));
        assertTrue(hw.netlist().diagnostics().isEmpty(), hw.netlist().diagnostics().toString());
        assertTrue(hw.netlist().combinationalCycles().isEmpty(), "single-cycle datapath has no combinational loops");
        assertNotNull(hw.netlist().find("alu.sum3"));
        assertNotNull(hw.netlist().find("ram.w15.q3"));
        assertNotNull(hw.netlist().find("ctrl.op12"));

        int instructions = 0;
        long t0 = System.nanoTime();
        for (int rep = 0; rep < 20; rep++) {
            hw.reset();
            while (!hw.halted()) { hw.step(); instructions++; }
        }
        double secs = (System.nanoTime() - t0) / 1e9;
        System.out.printf("Nibble-4 gates: %d logic gates %s; %.0f instructions/s, %d events total%n",
                gates, counts, instructions / secs, hw.simulator().eventsProcessed());
        assertEquals(15, hw.ram(2), "3 * 5");
    }
}
