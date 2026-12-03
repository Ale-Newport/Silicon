package io.github.alenewport.silicon.isa;

import static io.github.alenewport.silicon.isa.TestIsas.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.machine.Cpu;
import io.github.alenewport.silicon.machine.ExecutionListener;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IsaCpuTest {
    static final IsaSpec BYTE = IsaLoader.bundled("byte8");

    @Test
    void cyclesCountMicroOpsAndScheduleCosts() {
        IsaCpu cpu = cpu(BYTE, "CALL f\nHLT\nf: LD r0, #1\nRET");
        assertEquals(IsaCpu.Stop.HALTED, cpu.run(100));
        // CALL = 3 micro-ops, LD # = 2 cycles, RET = 2 micro-ops, HLT = 1
        assertEquals(8, cpu.cycles());
        assertEquals(4, cpu.instret());
        IsaSpec.Instruction call = BYTE.instructions().stream().filter(i -> i.mnemonic().equals("CALL")).findFirst().orElseThrow();
        assertTrue(call.microcoded());
        assertEquals(3, call.cycles());
    }

    @Test
    void listenersSeeRetiredInstructionsWithMemoryAccesses() {
        IsaCpu cpu = cpu(BYTE, "LD r1, #7\nST [0x40], r1\nPUSH r1\nHLT");
        List<ExecutionListener.Retired> seen = new ArrayList<>();
        cpu.addListener(seen::add);
        cpu.run(10);
        assertEquals(4, seen.size());
        assertEquals(new ExecutionListener.Retired(0, 0x07E4, 2, -1, 0, false), seen.get(0));
        ExecutionListener.Retired st = seen.get(1);
        assertEquals(0x40, st.memAddr());
        assertEquals(1, st.memSize());
        assertTrue(st.memWrite());
        assertEquals(0xFF, seen.get(2).memAddr(), "push writes below SP");
        assertEquals(7, cpu.readMemory(0x40));
    }

    @Test
    void illegalInstructionFaults() {
        IsaCpu cpu = new IsaCpu(BYTE);
        cpu.writeMemory(5, 0x0F);
        cpu.reset(5);
        assertEquals(IsaCpu.Stop.FAULT, cpu.run(10));
        assertEquals("illegal instruction at 0x5", cpu.fault());
        assertEquals(5, cpu.pc());
        assertEquals(0, cpu.instret());
        cpu.step();
        assertEquals(5, cpu.pc(), "a halted CPU does not move");
        IsaCpu trunc = new IsaCpu(BYTE);
        trunc.writeMemory(255, 0x03); // JMP needs a second byte past the end of memory
        trunc.reset(255);
        assertEquals(IsaCpu.Stop.FAULT, trunc.run(1));
    }

    @Test
    void memoryFaultsHaltWithMessage() {
        IsaSpec small = IsaLoader.load(machine("little", tInstruction("R[rd] = M[R[2]];")).replace("\"cells\": 65536", "\"cells\": 100"));
        IsaCpu cpu = cpu(small, "T r1, 0");
        cpu.setRegister("r2", 0x200);
        assertEquals(IsaCpu.Stop.FAULT, cpu.run(5));
        assertTrue(cpu.fault().startsWith("load from 0x200 outside memory"), cpu.fault());
    }

    @Test
    void boundedRunsStop() {
        IsaCpu cpu = cpu(BYTE, "loop: JMP loop");
        assertEquals(IsaCpu.Stop.LIMIT, cpu.run(1000));
        assertEquals(1000, cpu.instret());
        assertEquals(2000, cpu.cycles());
        assertFalse(cpu.isHalted());
    }

    @Test
    void inspectionAndReset() {
        IsaCpu cpu = cpu(BYTE, "LD r2, #0x80\nCMP r2, #1\nHLT");
        cpu.run(10);
        assertEquals("byte8", cpu.isa());
        assertEquals(8, cpu.xlen());
        assertEquals(List.of("PC", "SP", "F", "r0", "r1", "r2", "r3"), cpu.registers().stream().map(Cpu.Register::name).toList());
        assertEquals(0x80, cpu.register("R2"), "register-file names are case-insensitive");
        assertEquals(0, cpu.register("C"));
        assertEquals(1, cpu.register("V"), "0x80 - 1 overflows");
        assertEquals(0, cpu.register("N"));
        assertEquals("CMP rd, #imm", cpu.instructionAt(2));
        cpu.setRegister("Z", 1);
        assertEquals(1, cpu.register("Z"));
        assertThrows(IllegalArgumentException.class, () -> cpu.register("nope"));
        cpu.reset(2);
        assertEquals(2, cpu.pc());
        assertEquals(0, cpu.register("r2"));
        assertEquals(0, cpu.cycles());
        assertFalse(cpu.isHalted());
        assertEquals(0xE8, cpu.readMemory(0), "reset keeps memory");
    }

    @Test
    void reportsThroughput() {
        IsaSpec word = IsaLoader.bundled("word16");
        IsaCpu cpu = cpu(word, "LI r1, 0\nLI r2, 1\nloop: ADD r1, r1, r2\nJMP loop");
        cpu.run(200_000);
        long t0 = System.nanoTime();
        cpu.run(2_000_000);
        double mips = 2.0 / ((System.nanoTime() - t0) / 1e9);
        System.out.printf("IsaCpu word16: %.1f million instructions/s%n", mips);
        assertTrue(mips > 0.1, "sanity");
    }
}
