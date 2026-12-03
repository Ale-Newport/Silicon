package io.github.alenewport.silicon.perf.pipeline;

import static io.github.alenewport.silicon.perf.pipeline.Rv.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.perf.pipeline.Insn.Kind;
import org.junit.jupiter.api.Test;

class InsnTest {
    @Test
    void decodesOperandsAndClasses() {
        assertEquals(new Insn(Kind.ALU, 3, 1, 2, 4, -1), Insn.decode(0, add(3, 1, 2)));
        assertEquals(new Insn(Kind.MUL, 5, 6, 7, 4, -1), Insn.decode(0, mul(5, 6, 7)));
        assertEquals(new Insn(Kind.DIV, 5, 6, 7, 4, -1), Insn.decode(0, div(5, 6, 7)));
        assertEquals(new Insn(Kind.ALU, 1, 2, 0, 4, -1), Insn.decode(0, addi(1, 2, -5)));
        assertEquals(new Insn(Kind.LOAD, 4, 2, 0, 4, -1), Insn.decode(0, lw(4, 2, 8)));
        assertEquals(new Insn(Kind.STORE, 0, 2, 4, 4, -1), Insn.decode(0, sw(4, 2, -8)));
        assertEquals(new Insn(Kind.JALR, 1, 5, 0, 4, -1), Insn.decode(0, jalr(1, 5, 0)));
        assertEquals(new Insn(Kind.ALU, 7, 0, 0, 4, -1), Insn.decode(0, 0x12345 << 12 | 7 << 7 | 0x37), "LUI");
        assertEquals(new Insn(Kind.ALU, 7, 1, 2, 4, -1), Insn.decode(0, r(0, 2, 1, 0, 7, 0x3B)), "ADDW");
        assertEquals(new Insn(Kind.LOAD, 7, 1, 2, 4, -1), Insn.decode(0, r(0, 2, 1, 2, 7, 0x2F)), "AMO");
        assertEquals(new Insn(Kind.OTHER, 0, 0, 0, 4, -1), Insn.decode(0, ecall()));
        assertEquals(new Insn(Kind.OTHER, 3, 1, 0, 4, -1), Insn.decode(0, i(0x300, 1, 1, 3, 0x73)), "csrrw");
        assertEquals(new Insn(Kind.OTHER, 3, 0, 0, 4, -1), Insn.decode(0, i(0x300, 1, 5, 3, 0x73)), "csrrwi");
        assertEquals(new Insn(Kind.OTHER, 0, 0, 0, 2, -1), Insn.decode(0, 0x4501), "compressed");
        assertEquals(new Insn(Kind.OTHER, 0, 0, 0, 4, -1), Insn.decode(0, 0x0FF0000F), "fence");
    }

    @Test
    void decodesBranchAndJumpTargets() {
        for (int off : new int[] {-4096, -8, 4, 2046, 4094}) {
            assertEquals(0x1000 + off, Insn.decode(0x1000, bne(1, 2, off)).target(), "branch " + off);
            assertEquals(Kind.BRANCH, Insn.decode(0x1000, beq(1, 2, off)).kind());
        }
        for (int off : new int[] {-1048576, -2048, 2048, 4096, 1048574})
            assertEquals(0x200000L + off, Insn.decode(0x200000, jal(1, off)).target(), "jal " + off);
        assertTrue(Insn.decode(0, lw(1, 2, 0)).isMemory());
        assertFalse(Insn.decode(0, add(1, 2, 3)).isMemory());
    }
}
