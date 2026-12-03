package io.github.alenewport.silicon.isa;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Runs every bundled example program and checks the computed results. */
class BundledProgramsTest {
    static final IsaSpec NIBBLE = IsaLoader.bundled("nibble4");

    record Loaded(IsaCpu cpu, Program program) {
        long sym(String name) { return program.symbol(name); }

        long word(long addr) { return cpu.readMemory(addr) | cpu.readMemory(addr + 1) << 8; }

        void setWord(long addr, long v) {
            cpu.writeMemory(addr, v & 0xFF);
            cpu.writeMemory(addr + 1, (v >> 8) & 0xFF);
        }

        void runToHalt(long limit) {
            assertEquals(IsaCpu.Stop.HALTED, cpu.run(limit), () -> "fault: " + cpu.fault());
        }
    }

    static Loaded load(IsaSpec spec, String example) {
        Program p = Assembler.assembleOrThrow(spec, IsaLoader.resource("examples/" + example));
        IsaCpu cpu = new IsaCpu(spec);
        cpu.load(p);
        cpu.reset(p.entry());
        return new Loaded(cpu, p);
    }

    @Test
    void nibble4Fibonacci() {
        int[] fib = {0, 1, 1, 2, 3, 5, 8, 13};
        for (int n = 0; n <= 7; n++) {
            Loaded l = load(NIBBLE, "nibble4-fib.asm");
            l.cpu.writeMemory(0xF3, n);
            l.runToHalt(1000);
            assertEquals(fib[n], l.cpu.readMemory(0xF4), "F(" + n + ")");
        }
    }

    @Test
    void nibble4ShiftAddMultiply() {
        for (int x = 0; x < 16; x++)
            for (int y = 0; y < 16; y++) {
                Loaded l = load(NIBBLE, "nibble4-mul.asm");
                l.cpu.writeMemory(0xF0, x);
                l.cpu.writeMemory(0xF1, y);
                l.runToHalt(1000);
                assertEquals((x * y) & 15, l.cpu.readMemory(0xF2), x + "*" + y);
            }
    }
}
