package io.github.alenewport.silicon.cpu.riscv;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static io.github.alenewport.silicon.cpu.riscv.Hart.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.machine.ExecutionListener;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class InstructionTest {
    private static final long MIN32 = 0x8000_0000L, ALL32 = 0xFFFF_FFFFL;

    @Test
    void addSubWrapAround() {
        assertEquals(MIN32, exec(32, add(3, 1, 2), 0x7FFF_FFFF, 1));
        assertEquals(0, exec(32, add(3, 1, 2), ALL32, 1));
        assertEquals(ALL32, exec(32, sub(3, 1, 2), 0, 1));
        assertEquals(Long.MIN_VALUE, exec(64, add(3, 1, 2), Long.MAX_VALUE, 1));
        assertEquals(-1L, exec(64, sub(3, 1, 2), 0, 1));
        assertEquals(0x1_0000_0000L, exec(64, add(3, 1, 2), ALL32, 1)); // no 32-bit wrap on RV64
    }

    @Test
    void immediatesAreSignExtended() {
        assertEquals(ALL32, exec(32, addi(3, 1, -1), 0, 0));
        assertEquals(-1L, exec(64, addi(3, 1, -1), 0, 0));
        assertEquals(0xFFFF_F800L, exec(32, addi(3, 0, -2048), 0, 0));
        assertEquals(1, exec(32, slti(3, 1, -1), -2, 0));
        assertEquals(0, exec(64, sltiu(3, 1, -1), -1, 0)); // -1 is the largest unsigned value
        assertEquals(1, exec(64, sltiu(3, 1, -1), 5, 0));
        assertEquals(0xFFFF_FF00L, exec(32, xori(3, 1, -1), 0xFF, 0));
        assertEquals(0x0F, exec(64, andi(3, 1, 0x0F), 0xFF, 0));
        assertEquals(-1L, exec(64, ori(3, 1, -2048), 0x7FF, 0));
    }

    @Test
    void comparisons() {
        assertEquals(1, exec(32, slt(3, 1, 2), -1, 0));
        assertEquals(0, exec(32, sltu(3, 1, 2), -1, 0));
        assertEquals(1, exec(32, sltu(3, 1, 2), 0, MIN32));
        assertEquals(1, exec(64, sltu(3, 1, 2), 0x7FFF_FFFF_FFFF_FFFFL, Long.MIN_VALUE));
        assertEquals(0, exec(64, slt(3, 1, 2), 0x7FFF_FFFF_FFFF_FFFFL, Long.MIN_VALUE));
    }

    @Test
    void shifts() {
        assertEquals(MIN32, exec(32, slli(3, 1, 31), 1, 0));
        assertEquals(1, exec(32, srli(3, 1, 31), MIN32, 0));
        assertEquals(ALL32, exec(32, srai(3, 1, 31), MIN32, 0));
        assertEquals(Long.MIN_VALUE, exec(64, slli(3, 1, 63), 1, 0));
        assertEquals(1, exec(64, srli(3, 1, 63), Long.MIN_VALUE, 0));
        assertEquals(-1L, exec(64, srai(3, 1, 63), Long.MIN_VALUE, 0));
        assertEquals(0x0000_0000_8000_0000L, exec(64, srli(3, 1, 32), Long.MIN_VALUE, 0));
        // register shift amounts use only the low log2(XLEN) bits
        assertEquals(2, exec(32, sll(3, 1, 2), 1, 33));
        assertEquals(2, exec(64, sll(3, 1, 2), 1, 65));
        assertEquals(0x4000_0000L, exec(32, srl(3, 1, 2), MIN32, 0x21));
        assertEquals(0xC000_0000L, exec(32, sra(3, 1, 2), MIN32, 0x21));
        assertEquals(1, exec(64, srl(3, 1, 2), Long.MIN_VALUE, 127));
    }

    @Test
    void shiftImmediateEncodingLimits() {
        // shamt bit 5 is illegal on RV32 but a valid shift on RV64
        assertTrap(32, slli(3, 1, 32), Cause.ILLEGAL_INSTRUCTION);
        assertEquals(1L << 32, exec(64, slli(3, 1, 32), 1, 0));
        assertTrap(64, i(0x800 | 1, 1, 1, 3, 0x13), Cause.ILLEGAL_INSTRUCTION); // slli with funct6 != 0
        assertTrap(64, srai(3, 1, 0) | 1 << 31, Cause.ILLEGAL_INSTRUCTION);
    }

    @Test
    void wordOpsOnRv64() {
        assertEquals(0xFFFF_FFFF_8000_0000L, exec(64, addw(3, 1, 2), 0x7FFF_FFFF, 1));
        assertEquals(0, exec(64, addw(3, 1, 2), 0x1_0000_0000L, 0)); // upper bits ignored
        assertEquals(0xFFFF_FFFF_FFFF_FFFFL, exec(64, subw(3, 1, 2), 0, 1));
        assertEquals(0xFFFF_FFFF_FFFF_FFFFL, exec(64, addiw(3, 1, -1), 0, 0));
        assertEquals(0xFFFF_FFFF_8000_0000L, exec(64, slliw(3, 1, 31), 1, 0));
        assertEquals(1, exec(64, srliw(3, 1, 31), 0xFFFF_FFFF_8000_0000L, 0));
        assertEquals(-1L, exec(64, sraiw(3, 1, 31), 0x8000_0000L, 0));
        // W shifts by register use only 5 bits, so 32..63 wrap
        assertEquals(2, exec(64, sllw(3, 1, 2), 1, 33));
        assertEquals(0x4000_0000L, exec(64, srlw(3, 1, 2), 0x8000_0000L, 33));
        assertEquals(0xFFFF_FFFF_C000_0000L, exec(64, sraw(3, 1, 2), 0x8000_0000L, 33));
        assertEquals(0xFFFF_FFFF_8000_0000L, exec(64, sllw(3, 1, 2), 1, 63));
        // slliw with shamt[5] set is reserved
        assertTrap(64, slliw(3, 1, 32), Cause.ILLEGAL_INSTRUCTION);
        assertTrap(32, addw(3, 1, 2), Cause.ILLEGAL_INSTRUCTION);
        assertTrap(32, addiw(3, 1, 0), Cause.ILLEGAL_INSTRUCTION);
    }

    @Test
    void multiply() {
        assertEquals(0xFFFF_FFFEL, exec(32, mul(3, 1, 2), -1, 2));
        assertEquals(0xFFFF_FFFFL, exec(32, mulh(3, 1, 2), -1, 1));
        assertEquals(0, exec(32, mulhu(3, 1, 2), 2, 3));
        assertEquals(0xFFFF_FFFEL, exec(32, mulhu(3, 1, 2), -1, -1));
        assertEquals(0xFFFF_FFFFL, exec(32, mulhsu(3, 1, 2), -1, -1)); // -1 * (2^32-1)
        assertEquals(0x4000_0000L, exec(32, mulh(3, 1, 2), MIN32, MIN32));
        assertEquals(1, exec(64, mul(3, 1, 2), -1, -1));
        assertEquals(0, exec(64, mulh(3, 1, 2), -1, -1));
        assertEquals(-2L, exec(64, mulhu(3, 1, 2), -1, -1));
        assertEquals(-1L, exec(64, mulhsu(3, 1, 2), -1, -1));
        assertEquals(0x4000_0000_0000_0000L, exec(64, mulh(3, 1, 2), Long.MIN_VALUE, Long.MIN_VALUE));
        assertEquals(1, exec(64, mulhsu(3, 1, 2), 2, Long.MIN_VALUE));
        assertEquals(0xFFFF_FFFF_FFFF_FFFEL, exec(64, mulw(3, 1, 2), 0x1_FFFF_FFFFL, 2));
    }

    @Test
    void divisionEdgeCases() {
        // by zero: quotient all ones, remainder = dividend
        assertEquals(ALL32, exec(32, div(3, 1, 2), 7, 0));
        assertEquals(ALL32, exec(32, divu(3, 1, 2), 7, 0));
        assertEquals(7, exec(32, rem(3, 1, 2), 7, 0));
        assertEquals(ALL32, exec(32, remu(3, 1, 2), -1, 0));
        assertEquals(-1L, exec(64, div(3, 1, 2), 7, 0));
        assertEquals(-1L, exec(64, divu(3, 1, 2), 7, 0));
        assertEquals(-7L, exec(64, rem(3, 1, 2), -7, 0));
        // overflow: MIN / -1 = MIN, remainder 0
        assertEquals(MIN32, exec(32, div(3, 1, 2), MIN32, -1));
        assertEquals(0, exec(32, rem(3, 1, 2), MIN32, -1));
        assertEquals(Long.MIN_VALUE, exec(64, div(3, 1, 2), Long.MIN_VALUE, -1));
        assertEquals(0, exec(64, rem(3, 1, 2), Long.MIN_VALUE, -1));
        // sign rules: quotient rounds toward zero, remainder takes the dividend's sign
        assertEquals(-2L, exec(64, div(3, 1, 2), -7, 3));
        assertEquals(-1L, exec(64, rem(3, 1, 2), -7, 3));
        assertEquals(0x7FFF_FFFFL, exec(32, divu(3, 1, 2), -1, 2));
        assertEquals(1, exec(32, remu(3, 1, 2), -1, 2));
        assertEquals(Long.MAX_VALUE, exec(64, divu(3, 1, 2), -1, 2));
        // word forms
        assertEquals(0xFFFF_FFFF_8000_0000L, exec(64, divw(3, 1, 2), 0x8000_0000L, -1));
        assertEquals(0, exec(64, remw(3, 1, 2), 0x8000_0000L, -1));
        assertEquals(-1L, exec(64, divw(3, 1, 2), 5, 0x1_0000_0000L)); // divisor's low word is zero
        assertEquals(-1L, exec(64, divuw(3, 1, 2), 5, 0));
        assertEquals(0xFFFF_FFFF_8000_0000L, exec(64, remuw(3, 1, 2), 0x8000_0000L, 0));
        assertEquals(0x7FFF_FFFFL, exec(64, divuw(3, 1, 2), 0xFFFF_FFFFL, 2));
    }

    @Test
    void x0IsHardwiredToZero() {
        Hart h = new Hart(64).code(addi(0, 0, 5), lui(0, 1), jal(0, 8), 0, add(3, 0, 0)).run(4);
        assertEquals(0, h.x(0));
        assertEquals(0, h.x(3));
        h.cpu.setReg(0, 42);
        assertEquals(0, h.x(0));
    }

    @Test
    void luiAuipc() {
        assertEquals(0xFFFF_F000L, new Hart(32).code(lui(3, 0xFFFFF)).run(1).x(3));
        assertEquals(0xFFFF_FFFF_8000_0000L, new Hart(64).code(lui(3, 0x80000)).run(1).x(3));
        assertEquals(RAM + 0x1000, new Hart(32).code(auipc(3, 1)).run(1).x(3));
        assertEquals(RAM - 0x1000, new Hart(64).code(auipc(3, 0xFFFFF)).run(1).x(3));
    }

    @Test
    void jumpsLinkAndTarget() {
        Hart h = new Hart(32).code(jal(1, 12)).run(1);
        assertEquals(RAM + 12, h.cpu.pc());
        assertEquals(RAM + 4, h.x(1));
        h = new Hart(64).code(jal(1, -4)).run(1);
        assertEquals(RAM - 4, h.cpu.pc());
        // jalr clears bit 0 and computes the target before writing rd (rd == rs1)
        h = new Hart(64).code(jalr(5, 5, 9)).reg(5, RAM + 0x100).run(1);
        assertEquals(RAM + 0x108, h.cpu.pc());
        assertEquals(RAM + 4, h.x(5));
        assertTrap(32, i(0, 1, 1, 3, 0x67), Cause.ILLEGAL_INSTRUCTION); // jalr funct3 != 0
    }

    @Test
    void branches() {
        long[][] cases = { // a, b, expected beq bne blt bge bltu bgeu
                {1, 1, 1, 0, 0, 1, 0, 1}, {-1, 1, 0, 1, 1, 0, 0, 1}, {1, -1, 0, 1, 0, 1, 1, 0}};
        int[] f3 = {0, 1, 4, 5, 6, 7};
        for (int xlen : new int[] {32, 64})
            for (long[] c : cases)
                for (int k = 0; k < 6; k++) {
                    Hart h = new Hart(xlen).code(b(16, 2, 1, f3[k])).reg(1, c[0]).reg(2, c[1]).run(1);
                    assertEquals(c[2 + k] == 1 ? RAM + 16 : RAM + 4, h.cpu.pc(), "f3=" + f3[k] + " a=" + c[0] + " b=" + c[1]);
                }
        Hart h = new Hart(32).code(b(-8, 0, 0, 0)).run(1);
        assertEquals(RAM - 8, h.cpu.pc());
        assertTrap(32, b(8, 0, 0, 2), Cause.ILLEGAL_INSTRUCTION);
    }

    @Test
    void loadsAndStoresExtendCorrectly() {
        for (int xlen : new int[] {32, 64}) {
            long mask = xlen == 32 ? ALL32 : -1L;
            Hart h = new Hart(xlen).reg(1, RAM + 0x1000).reg(2, 0x8182_8384_8586_8788L)
                    .code(sd32or64(xlen), lb(3, 1, 0), lbu(4, 1, 0), lh(5, 1, 0), lhu(6, 1, 0), lw(7, 1, 0), sb(2, 1, 9), sh(2, 1, 10))
                    .run(8);
            assertEquals(0xFFFF_FFFF_FFFF_FF88L & mask, h.x(3));
            assertEquals(0x88, h.x(4));
            assertEquals(0xFFFF_FFFF_FFFF_8788L & mask, h.x(5));
            assertEquals(0x8788, h.x(6));
            assertEquals(0xFFFF_FFFF_8586_8788L & mask, h.x(7));
            assertEquals(0x88, h.bus.load(RAM + 0x1009, 1));
            assertEquals(0x8788, h.bus.load(RAM + 0x100A, 2));
        }
        Hart h = new Hart(64).reg(1, RAM + 0x1000).reg(2, 0x8182_8384_8586_8788L).code(sd(2, 1, 8), ld(3, 1, 8), lwu(4, 1, 12)).run(3);
        assertEquals(0x8182_8384_8586_8788L, h.x(3));
        assertEquals(0x8182_8384L, h.x(4));
        assertTrap(32, ld(3, 0, 0), Cause.ILLEGAL_INSTRUCTION);
        assertTrap(32, lwu(3, 0, 0), Cause.ILLEGAL_INSTRUCTION);
        assertTrap(32, sd(3, 0, 0), Cause.ILLEGAL_INSTRUCTION);
        assertTrap(64, load(7, 3, 0, 0), Cause.ILLEGAL_INSTRUCTION);
    }

    private static int sd32or64(int xlen) { return xlen == 32 ? sw(2, 1, 0) : sd(2, 1, 0); }

    @Test
    void rv32AddressesAreZeroExtended() {
        // x1 holds 0x8000_0010, kept sign-extended internally; the effective address must be 0x8000_0000
        Hart h = new Hart(32).reg(1, RAM + 0x10).reg(2, 0x1234).code(sw(2, 1, -16 + 0x100)).run(1);
        assertEquals(0x1234, h.bus.load(RAM + 0x100, 4));
        assertEquals(RAM + 4, h.cpu.pc());
    }

    @Test
    void fencesAreNoOps() {
        Hart h = new Hart(64).code(FENCE, FENCE_I, addi(3, 0, 1)).run(3);
        assertEquals(1, h.x(3));
        assertTrap(64, 0x0000_200F, Cause.ILLEGAL_INSTRUCTION);
    }

    @Test
    void selfModifyingCodeIsSeenAfterFenceI() {
        // store "addi x3, x0, 7" over the instruction at +12, fence.i, then execute it
        Hart h = new Hart(32).reg(1, RAM).reg(2, addi(3, 0, 7)).code(sw(2, 1, 12), FENCE_I, addi(0, 0, 0), addi(3, 0, 1)).run(4);
        assertEquals(7, h.x(3));
    }

    @Test
    void undefinedOpcodesAreIllegal() {
        assertTrap(64, 0, Cause.ILLEGAL_INSTRUCTION);
        assertTrap(64, -1, Cause.ILLEGAL_INSTRUCTION);
        assertTrap(64, op(2, 0, 3, 1, 2), Cause.ILLEGAL_INSTRUCTION);
        assertTrap(64, op(0x20, 1, 3, 1, 2), Cause.ILLEGAL_INSTRUCTION);
        assertTrap(64, op32(1, 1, 3, 1, 2), Cause.ILLEGAL_INSTRUCTION);
    }

    @Test
    void listenersSeeRetiredInstructions() {
        Hart h = new Hart(64).reg(1, RAM + 0x800).code(addi(2, 0, 1), sw(2, 1, 4), lw(3, 1, 4), jal(0, -12));
        List<ExecutionListener.Retired> seen = new ArrayList<>();
        ExecutionListener listener = seen::add;
        h.cpu.addListener(listener);
        h.run(4);
        assertEquals(new ExecutionListener.Retired(RAM, addi(2, 0, 1), RAM + 4, -1, 0, false), seen.get(0));
        assertEquals(new ExecutionListener.Retired(RAM + 4, sw(2, 1, 4), RAM + 8, RAM + 0x804, 4, true), seen.get(1));
        assertEquals(new ExecutionListener.Retired(RAM + 8, lw(3, 1, 4), RAM + 12, RAM + 0x804, 4, false), seen.get(2));
        assertEquals(RAM, seen.get(3).nextPc());
        h.cpu.removeListener(listener);
        h.run(1);
        assertEquals(4, seen.size());
    }

    @Test
    void cycleModel() {
        Hart h = new Hart(64).reg(1, RAM + 0x800).code(addi(2, 0, 1), lw(3, 1, 0), mul(4, 2, 2), div(5, 2, 2)).run(4);
        assertEquals(1 + 2 + 3 + 33, h.cpu.cycles());
        assertEquals(4, h.cpu.instret());
    }

    static void assertTrap(int xlen, int inst, int cause) {
        Hart h = new Hart(xlen).code(inst).reg(1, 3).reg(2, 5).run(1);
        assertEquals(cause, h.cpu.readCsr(Csr.MCAUSE), "mcause for 0x" + Integer.toHexString(inst));
        assertEquals(RAM, h.cpu.readCsr(Csr.MEPC));
        assertEquals(0, h.cpu.instret());
        if (cause == Cause.ILLEGAL_INSTRUCTION) assertEquals(inst & (xlen == 32 ? ALL32 : 0xFFFF_FFFFL), h.cpu.readCsr(Csr.MTVAL));
    }
}
