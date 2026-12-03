package io.github.alenewport.silicon.isa;

import static io.github.alenewport.silicon.isa.TestIsas.*;
import static org.junit.jupiter.api.Assertions.*;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

/** Behaviour of the register-transfer language, run through the generic CPU. */
class SemanticsTest {
    /** Runs {@code T r1, imm} once with r1 = {@code r1} and r2 = {@code r2}; returns the CPU. */
    private static IsaCpu exec(String semantics, long r1, long r2, int imm) {
        IsaCpu cpu = cpu(withSemantics(semantics), "T r1, " + imm + "\nHLT");
        cpu.setRegister("r1", r1);
        cpu.setRegister("r2", r2);
        cpu.step();
        assertNull(cpu.fault());
        return cpu;
    }

    private static long r1(String semantics, long r1, long r2, int imm) { return exec(semantics, r1, r2, imm).register("r1"); }

    @Test
    void signedImmediateIsSignExtendedWhenWidened() {
        assertEquals(0xFFFD, r1("R[rd] = imm;", 0, 0, -3));
        assertEquals(7, r1("R[rd] = R[rd] + imm;", 10, 0, -3));
        assertEquals(0x00FD, r1("R[rd] = zext(imm, 16);", 0, 0, -3));
        assertEquals(0xFFFD, r1("R[rd] = sext(imm[7:0], 16);", 0, 0, -3), "slices are unsigned; sext re-signs");
    }

    @Test
    void literalsTakeTheirMinimalWidth() {
        assertEquals(0xFFFF, r1("R[rd] = R[rd] + -1;", 0, 0, 0), "-1 sign-extends");
        assertEquals(0x100, r1("R[rd] = 0x80 + 0x80;", 0, 0, 0), "constants fold exactly");
        assertEquals(0, r1("R[rd] = (R[rd] + 1)[15:0];", 0xFFFF, 0, 0), "arithmetic wraps at operand width");
    }

    @Test
    void carryBorrowAndOverflowHelpers() {
        String s = "let a = R[1]; let b = R[2]; C = carry(a, b); V = vadd(a, b); R[3] = a + b; Z = R[3] == 0; N = R[3][15];";
        IsaCpu c = exec(s, 0xFFFF, 1, 0);
        assertEquals(1, c.register("C"));
        assertEquals(0, c.register("V"));
        assertEquals(1, c.register("Z"));
        c = exec(s, 0x7FFF, 1, 0);
        assertEquals(0, c.register("C"));
        assertEquals(1, c.register("V"));
        assertEquals(1, c.register("N"));
        String sub = "C = borrow(R[1], R[2]); V = vsub(R[1], R[2]);";
        c = exec(sub, 1, 2, 0);
        assertEquals(1, c.register("C"));
        assertEquals(0, c.register("V"));
        c = exec(sub, 0x8000, 1, 0);
        assertEquals(0, c.register("C"));
        assertEquals(1, c.register("V"));
        assertEquals(1, exec("C = carry(R[1], R[2], 1);", 0xFFFE, 1, 0).register("C"), "carry-in");
        assertEquals(1, exec("C = borrow(R[1], R[2], 1);", 1, 1, 0).register("C"), "borrow-in");
    }

    @Property(tries = 200)
    void helpersAgreeWithWideArithmetic(@ForAll @IntRange(max = 0xFFFF) int a, @ForAll @IntRange(max = 0xFFFF) int b) {
        IsaCpu c = exec("C = carry(R[1], R[2]); V = vadd(R[1], R[2]); Z = borrow(R[1], R[2]); N = vsub(R[1], R[2]);", a, b, 0);
        assertEquals(a + b > 0xFFFF ? 1 : 0, c.register("C"));
        assertEquals(a < b ? 1 : 0, c.register("Z"));
        int sa = (short) a, sb = (short) b;
        assertEquals(sa + sb != (short) (sa + sb) ? 1 : 0, c.register("V"));
        assertEquals(sa - sb != (short) (sa - sb) ? 1 : 0, c.register("N"));
    }

    @Test
    void comparisonsAreUnsignedUnlessExplicit() {
        assertEquals(0, r1("R[rd] = R[2] < 1;", 0, 0xFFFF, 0));
        assertEquals(1, r1("R[rd] = slt(R[2], 1);", 0, 0xFFFF, 0));
        assertEquals(1, r1("R[rd] = sge(R[2], R[2]);", 0, 5, 0));
        assertEquals(0, r1("R[rd] = sgt(R[2], 0);", 0, 0x8000, 0));
        assertEquals(1, r1("R[rd] = sle(R[2], 0);", 0, 0x8000, 0));
    }

    @Test
    void shiftsSlicesConcatAndTernary() {
        assertEquals(0xF800, r1("R[rd] = sra(R[2], 4);", 0, 0x8000, 0));
        assertEquals(0xFFFF, r1("R[rd] = sra(R[2], 40);", 0, 0x8000, 0));
        assertEquals(0, r1("R[rd] = R[2] << 16;", 0, 1, 0), "over-wide shifts give 0");
        assertEquals(0x0800, r1("R[rd] = R[2] >> 4;", 0, 0x8000, 0));
        assertEquals(0x34AB, r1("R[rd] = cat(R[2][7:0], 0xAB);", 0, 0x1234, 0));
        assertEquals(1, r1("R[rd] = R[2][12];", 0, 0x1000, 0));
        assertEquals(7, r1("R[rd] = R[2] == 0 ? 7 : 9;", 0, 0, 0));
        assertEquals(9, r1("R[rd] = R[2] == 0 ? 7 : 9;", 0, 1, 0));
        assertEquals(1, r1("R[rd] = !R[2] && (R[3] == 0 || Z);", 0, 0, 0));
    }

    @Test
    void divisionByZeroIsDefined() {
        assertEquals(0xFFFF, r1("R[rd] = R[1] / R[2];", 9, 0, 0));
        assertEquals(9, r1("R[rd] = R[1] % R[2];", 9, 0, 0));
        assertEquals(4, r1("R[rd] = R[1] / R[2];", 9, 2, 0));
    }

    @Test
    void controlFlowAndTemporaries() {
        String s = "if (R[2] == 1) { R[rd] = 10; } else if (R[2] == 2) R[rd] = 20; else { let t = R[2] * 3; R[rd] = t; }";
        assertEquals(10, r1(s, 0, 1, 0));
        assertEquals(20, r1(s, 0, 2, 0));
        assertEquals(15, r1(s, 0, 5, 0));
    }

    @Test
    void memoryAccessFollowsEndianness() {
        for (String endian : new String[]{"little", "big"}) {
            IsaSpec spec = IsaLoader.load(machine(endian, tInstruction("M2[0x100] = R[2]; R[rd] = M[0x100]; R[3] = M2[0x100]; R[4] = M4[0x100][31:16];")));
            IsaCpu cpu = cpu(spec, ".org 0x40\nHLT\n.org 0\nT r1, 0");
            cpu.setRegister("r2", 0x1234);
            cpu.step();
            boolean little = endian.equals("little");
            assertEquals(little ? 0x34 : 0x12, cpu.register("r1"), endian);
            assertEquals(0x1234, cpu.register("r3"), endian);
            assertEquals(little ? 0 : 0x1234, cpu.register("r4"), endian);
        }
    }

    @Test
    void bigEndianInstructionsEncodeAndDecode() {
        IsaSpec spec = IsaLoader.load(machine("big", tInstruction("R[rd] = imm;")));
        Program p = Assembler.assembleOrThrow(spec, "T r2, 5");
        assertEquals(0x12, p.image()[0], "high byte first");
        assertEquals(0x05, p.image()[1]);
        IsaCpu cpu = cpu(spec, "T r2, 5");
        cpu.step();
        assertEquals(5, cpu.register("r2"));
    }

    @Test
    void pushPopAndPc() {
        IsaCpu cpu = exec("push(R[2]); pop(R[rd]); R[3] = PC;", 0, 0xBEEF, 0);
        assertEquals(0xBEEF, cpu.register("r1"));
        assertEquals(0, cpu.register("SP"), "balanced");
        assertEquals(0xEF, cpu.readMemory(0xFFFE), "push stores little-endian below SP");
        assertEquals(2, cpu.register("r3"), "PC reads as the next instruction's address");
    }

    @Test
    void haltAndRuntimeFaults() {
        IsaCpu cpu = cpu(withSemantics("halt; R[rd] = 1;"), "T r1, 0");
        cpu.step();
        assertTrue(cpu.isHalted());
        assertEquals(1, cpu.register("r1"), "halt takes effect after the instruction");
        IsaCpu bad = cpu(withSemantics("R[rd] = R[R[2]];"), "T r1, 0");
        bad.setRegister("r2", 99);
        bad.step();
        assertTrue(bad.isHalted());
        assertTrue(bad.fault().contains("register index 99 out of range"), bad.fault());
        assertEquals(0, bad.pc(), "PC stays on the faulting instruction");
    }
}
