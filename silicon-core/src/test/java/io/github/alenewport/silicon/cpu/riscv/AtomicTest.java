package io.github.alenewport.silicon.cpu.riscv;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static io.github.alenewport.silicon.cpu.riscv.Hart.RAM;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class AtomicTest {
    private static final long DATA = RAM + 0x2000;

    private static final int SWAP = 0b00001, ADD = 0b00000, XOR = 0b00100, AND = 0b01100, OR = 0b01000;
    private static final int MIN = 0b10000, MAX = 0b10100, MINU = 0b11000, MAXU = 0b11100;

    private static Hart hart(int xlen, long memValue, long operand) {
        Hart h = new Hart(xlen).reg(1, DATA).reg(2, operand);
        h.bus.store(DATA, 8, memValue);
        return h;
    }

    @Test
    void lrScSucceedsOnceThenFails() {
        Hart h = hart(32, 5, 9).code(lrW(3, 1), scW(4, 1, 2), scW(5, 1, 2)).run(3);
        assertEquals(5, h.x(3));
        assertEquals(0, h.x(4));
        assertEquals(1, h.x(5)); // reservation consumed by the first SC
        assertEquals(9, h.bus.load(DATA, 4));
    }

    @Test
    void scWithoutReservationOrToOtherAddressFails() {
        Hart h = hart(64, 5, 9).code(scD(4, 1, 2)).run(1);
        assertEquals(1, h.x(4));
        assertEquals(5, h.bus.load(DATA, 8));
        h = hart(64, 5, 9).reg(6, DATA + 8).code(lrD(3, 1), scD(4, 6, 2)).run(2);
        assertEquals(1, h.x(4));
        assertEquals(0, h.bus.load(DATA + 8, 8));
    }

    @Test
    void trapClearsReservation() {
        Hart h = hart(64, 5, 9).csr(Csr.MTVEC, RAM + 0x100).code(lrD(3, 1), ECALL);
        h.code(RAM + 0x100, scD(4, 1, 2)).run(3);
        assertEquals(1, h.x(4));
    }

    @Test
    void lrWordSignExtendsOnRv64() {
        Hart h = hart(64, 0x8000_0000L, 0).code(lrW(3, 1)).run(1);
        assertEquals(0xFFFF_FFFF_8000_0000L, h.x(3));
    }

    @Test
    void amoWordOperations() {
        long mem = 0xFFFF_FFF0L; // -16 as a word
        long[][] cases = { // op, operand, expected memory word
                {SWAP, 7, 7}, {ADD, 0x20, 0x10}, {XOR, 0xFF, 0xFFFF_FF0FL}, {AND, 0xFF, 0xF0}, {OR, 0x0F, 0xFFFF_FFFFL},
                {MIN, 3, 0xFFFF_FFF0L}, {MAX, 3, 3}, {MINU, 3, 3}, {MAXU, 3, 0xFFFF_FFF0L}};
        for (int xlen : new int[] {32, 64})
            for (long[] c : cases) {
                Hart h = hart(xlen, mem, c[1]).code(amo((int) c[0], 2, 3, 1, 2)).run(1);
                assertEquals(xlen == 32 ? 0xFFFF_FFF0L : -16L, h.x(3), "rd for op " + c[0]);
                assertEquals(c[2], h.bus.load(DATA, 4), "memory for op " + c[0] + " xlen " + xlen);
                assertEquals(0, h.bus.load(DATA + 4, 4), "neighbouring word untouched");
            }
    }

    @Test
    void amoDoubleOperations() {
        long[][] cases = {
                {SWAP, 7, 7}, {ADD, 1, Long.MIN_VALUE}, {MIN, -1, -1}, {MAX, -1, Long.MAX_VALUE},
                {MINU, -1, Long.MAX_VALUE}, {MAXU, -1, -1}};
        for (long[] c : cases) {
            Hart h = hart(64, Long.MAX_VALUE, c[1]).code(amo((int) c[0], 3, 3, 1, 2)).run(1);
            assertEquals(Long.MAX_VALUE, h.x(3));
            assertEquals(c[2], h.bus.load(DATA, 8), "op " + c[0]);
        }
    }

    @Test
    void amoFaults() {
        Hart h = hart(64, 0, 0).reg(1, DATA + 4).code(amo(ADD, 3, 3, 1, 2)).run(1);
        assertEquals(Cause.STORE_MISALIGNED, h.csr(Csr.MCAUSE));
        assertEquals(DATA + 4, h.csr(Csr.MTVAL));
        h = hart(64, 0, 0).reg(1, DATA + 2).code(lrW(3, 1)).run(1);
        assertEquals(Cause.LOAD_MISALIGNED, h.csr(Csr.MCAUSE));
        h = hart(64, 0, 0).reg(1, 0x1000).code(amo(ADD, 2, 3, 1, 2)).run(1);
        assertEquals(Cause.STORE_ACCESS_FAULT, h.csr(Csr.MCAUSE));
        assertEquals(0x1000, h.csr(Csr.MTVAL));
        assertEquals(0, h.x(3));
        InstructionTest.assertTrap(32, amo(ADD, 3, 3, 1, 2), Cause.ILLEGAL_INSTRUCTION); // .d on RV32
        InstructionTest.assertTrap(64, amo(0b00010, 2, 3, 1, 2), Cause.ILLEGAL_INSTRUCTION); // lr with rs2 != 0
        InstructionTest.assertTrap(64, amo(0b00101, 2, 3, 1, 2), Cause.ILLEGAL_INSTRUCTION);
    }
}
