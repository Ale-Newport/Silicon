package io.github.alenewport.silicon.cpu.riscv;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static io.github.alenewport.silicon.cpu.riscv.Csr.*;
import static io.github.alenewport.silicon.cpu.riscv.Hart.RAM;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class PrivilegedTest {
    private static final long MTVEC_ADDR = RAM + 0x400, STVEC_ADDR = RAM + 0x800, USER = RAM + 0x1000;
    private static final long INT64 = Long.MIN_VALUE;

    private static Hart hart(int xlen) {
        return new Hart(xlen).csr(MTVEC, MTVEC_ADDR).csr(STVEC, STVEC_ADDR);
    }

    // ---- CSR instructions ----

    @Test
    void csrReadModifyWrite() {
        Hart h = hart(64).reg(1, 0xF0).reg(2, 0x30).code(
                csrrw(3, MSCRATCH, 1), csrrs(4, MSCRATCH, 2), csrrc(5, MSCRATCH, 1), csrrwi(6, MSCRATCH, 31), csrrsi(7, MSCRATCH, 0),
                csrrci(8, MSCRATCH, 1)).run(6);
        assertEquals(0, h.x(3));
        assertEquals(0xF0, h.x(4));
        assertEquals(0xF0, h.x(5));
        assertEquals(0, h.x(6));
        assertEquals(31, h.x(7));
        assertEquals(31, h.x(8));
        assertEquals(30, h.csr(MSCRATCH));
    }

    @Test
    void readOnlyAndUnknownCsrs() {
        InstructionTest.assertTrap(64, csrrw(3, MVENDORID, 1), Cause.ILLEGAL_INSTRUCTION);
        InstructionTest.assertTrap(64, csrrsi(3, CYCLE, 1), Cause.ILLEGAL_INSTRUCTION);
        InstructionTest.assertTrap(64, csrrs(3, 0x7C0, 0), Cause.ILLEGAL_INSTRUCTION);
        InstructionTest.assertTrap(64, csrrs(3, CYCLEH, 0), Cause.ILLEGAL_INSTRUCTION); // RV32 only
        InstructionTest.assertTrap(64, csrrs(3, MSTATUSH, 0), Cause.ILLEGAL_INSTRUCTION);
        InstructionTest.assertTrap(64, csrrs(3, PMPCFG0 + 1, 0), Cause.ILLEGAL_INSTRUCTION); // odd pmpcfg on RV64
        // reading a read-only CSR with csrrs x0 is fine
        Hart h = hart(64).code(csrrs(3, MHARTID, 0), csrrs(4, PMPADDR0 + 5, 0), csrrs(5, 0xB05, 0)).run(3);
        assertEquals(3, h.cpu.instret());
        assertEquals(0, h.x(3) | h.x(4) | h.x(5));
        h = hart(32).code(csrrs(3, CYCLEH, 0), csrrs(4, PMPCFG0 + 1, 0)).run(2);
        assertEquals(2, h.cpu.instret());
    }

    @Test
    void misaReportsIsa() {
        assertEquals(2L << 62 | 1 | 1 << 8 | 1 << 12 | 1 << 18 | 1 << 20, hart(64).csr(MISA));
        assertEquals(1L << 30 | 1 | 1 << 8 | 1 << 12 | 1 << 18 | 1 << 20, hart(32).csr(MISA));
        Hart h = hart(64).code(csrrw(0, MISA, 0)).run(1);
        assertEquals(1, h.cpu.instret()); // writes are ignored, not illegal
        assertNotEquals(0, h.csr(MISA));
        assertEquals("rv64ima_zicsr_zifencei", h.cpu.isa());
    }

    @Test
    void lowerPrivilegeCannotTouchHigherCsrs() {
        Hart h = hart(64).code(USER, csrrs(3, MSTATUS, 0)).enter(PRV_S, USER).run(1);
        assertEquals(Cause.ILLEGAL_INSTRUCTION, h.csr(MCAUSE));
        assertEquals(PRV_S, (h.csr(MSTATUS) & MPP) >>> MPP_SHIFT);
        h = hart(64).code(USER, csrrs(3, SSTATUS, 0)).enter(PRV_U, USER).run(1);
        assertEquals(Cause.ILLEGAL_INSTRUCTION, h.csr(MCAUSE));
    }

    @Test
    void sstatusIsARestrictedView() {
        Hart h = hart(64).reg(1, -1L).code(USER, csrrw(0, SSTATUS, 1), csrrs(3, SSTATUS, 0)).enter(PRV_S, USER).run(2);
        long writable = SIE_BIT | SPIE | SPP | SUM | MXR;
        assertEquals(writable | UXL & (2L << 32), h.x(3));
        assertEquals(0, h.csr(MSTATUS) & (MIE_BIT | MPRV | TVM | TW | TSR)); // MPIE is 1 after the mret
    }

    @Test
    void mstatusWarlFields() {
        Hart h = hart(64).csr(MSTATUS, 3L << MPP_SHIFT).csr(MSTATUS, 2L << MPP_SHIFT); // MPP=2 is reserved
        assertEquals(3L << MPP_SHIFT, h.csr(MSTATUS) & MPP);
        assertEquals((2L << 32) | (2L << 34), h.csr(MSTATUS) & (UXL | SXL));
        h.csr(MEDELEG, -1L).csr(MIDELEG, -1L);
        assertEquals(0xB3FF, h.csr(MEDELEG)); // ecall-from-M is never delegable
        assertEquals(SSIP | STIP | SEIP, h.csr(MIDELEG));
        h.csr(MTVEC, RAM + 0x102); // mode 2 reserved: write ignored
        assertEquals(MTVEC_ADDR, h.csr(MTVEC));
        h.csr(MEPC, RAM + 7);
        assertEquals(RAM + 4, h.csr(MEPC)); // IALIGN=32
        h.csr(SATP, 9L << 60 | 5); // Sv48 unsupported: whole write ignored
        assertEquals(0, h.csr(SATP));
        h.csr(SATP, 8L << 60 | 0xFFFFL << 44 | 5); // ASID bits read as zero
        assertEquals(8L << 60 | 5, h.csr(SATP));
    }

    // ---- exceptions ----

    @Test
    void ecallFromEachMode() {
        Hart h = hart(64).code(ECALL).run(1);
        assertEquals(Cause.ECALL_FROM_M, h.csr(MCAUSE));
        assertEquals(RAM, h.csr(MEPC));
        assertEquals(MTVEC_ADDR, h.cpu.pc());
        assertEquals(0, h.csr(MTVAL));
        assertEquals(0, h.cpu.instret()); // ecall does not retire
        h = hart(32).code(USER, ECALL).enter(PRV_S, USER).run(1);
        assertEquals(Cause.ECALL_FROM_S, h.csr(MCAUSE));
        assertEquals(PRV_M, h.cpu.privilege());
        assertEquals((long) PRV_S << MPP_SHIFT, h.csr(MSTATUS) & MPP);
        h = hart(64).code(USER, ECALL).enter(PRV_U, USER).run(1);
        assertEquals(Cause.ECALL_FROM_U, h.csr(MCAUSE));
        assertEquals(USER, h.csr(MEPC));
    }

    @Test
    void ebreakReportsPc() {
        Hart h = hart(32).code(addi(1, 0, 1), EBREAK).run(2);
        assertEquals(Cause.BREAKPOINT, h.csr(MCAUSE));
        assertEquals(RAM + 4, h.csr(MEPC));
        assertEquals(RAM + 4, h.csr(MTVAL));
    }

    @Test
    void misalignedJumpTrapsOnTheJump() {
        Hart h = hart(64).code(jal(1, 6)).run(1);
        assertEquals(Cause.INSTRUCTION_MISALIGNED, h.csr(MCAUSE));
        assertEquals(RAM, h.csr(MEPC));
        assertEquals(RAM + 6, h.csr(MTVAL));
        assertEquals(0, h.x(1)); // rd not written
        h = hart(32).reg(2, RAM + 2).code(jalr(1, 2, 0)).run(1);
        assertEquals(Cause.INSTRUCTION_MISALIGNED, h.csr(MCAUSE));
        h = hart(32).code(beq(0, 0, 2)).run(1);
        assertEquals(Cause.INSTRUCTION_MISALIGNED, h.csr(MCAUSE));
        h = hart(32).code(bne(0, 0, 2), addi(3, 0, 1)).run(2); // not taken: no trap
        assertEquals(1, h.x(3));
        h = hart(64);
        h.cpu.setPc(RAM + 2);
        h.run(1);
        assertEquals(Cause.INSTRUCTION_MISALIGNED, h.csr(MCAUSE));
        assertEquals(RAM + 2, h.csr(MTVAL));
    }

    @Test
    void misalignedDataAccessTraps() {
        Hart h = hart(64).reg(1, RAM + 0x2001).reg(3, 77).code(lw(3, 1, 0)).run(1);
        assertEquals(Cause.LOAD_MISALIGNED, h.csr(MCAUSE));
        assertEquals(RAM + 0x2001, h.csr(MTVAL));
        assertEquals(77, h.x(3));
        h = hart(32).reg(1, RAM + 0x2002).code(sw(0, 1, 0)).run(1);
        assertEquals(Cause.STORE_MISALIGNED, h.csr(MCAUSE));
        h = hart(64).reg(1, RAM + 0x2004).code(ld(3, 1, 0)).run(1);
        assertEquals(Cause.LOAD_MISALIGNED, h.csr(MCAUSE));
        h = hart(64).reg(1, RAM + 0x2001).code(lbu(3, 1, 0)).run(1);
        assertEquals(1, h.cpu.instret()); // bytes are never misaligned
    }

    @Test
    void accessFaultsFromUnmappedAddresses() {
        Hart h = hart(64).reg(1, 0x1000).code(lw(3, 1, 8)).run(1);
        assertEquals(Cause.LOAD_ACCESS_FAULT, h.csr(MCAUSE));
        assertEquals(0x1008, h.csr(MTVAL));
        h = hart(32).reg(1, 0x1000).code(sb(3, 1, 0)).run(1);
        assertEquals(Cause.STORE_ACCESS_FAULT, h.csr(MCAUSE));
        h = hart(64).reg(1, 0x1000).code(jalr(0, 1, 0)).run(2);
        assertEquals(Cause.INSTRUCTION_ACCESS_FAULT, h.csr(MCAUSE));
        assertEquals(0x1000, h.csr(MEPC));
        assertEquals(0x1000, h.csr(MTVAL));
    }

    @Test
    void trapEntryAndMretUpdateMstatus() {
        Hart h = hart(64).csr(MSTATUS, MIE_BIT).code(ECALL).code(MTVEC_ADDR, csrrw(0, MEPC, 5), MRET).reg(5, RAM + 0x40).run(1);
        assertEquals(0, h.csr(MSTATUS) & MIE_BIT);
        assertEquals(MPIE, h.csr(MSTATUS) & MPIE);
        assertEquals(3L << MPP_SHIFT, h.csr(MSTATUS) & MPP);
        h.run(2);
        assertEquals(RAM + 0x40, h.cpu.pc());
        assertEquals(MIE_BIT | MPIE, h.csr(MSTATUS) & (MIE_BIT | MPIE));
        assertEquals(0, h.csr(MSTATUS) & MPP); // MPP becomes U after mret
        assertEquals(PRV_M, h.cpu.privilege());
    }

    @Test
    void mretToLowerModeClearsMprv() {
        Hart h = hart(64).csr(MSTATUS, MPRV).enter(PRV_U, USER);
        assertEquals(0, h.csr(MSTATUS) & MPRV);
    }

    // ---- delegation ----

    @Test
    void delegatedExceptionGoesToSupervisor() {
        Hart h = hart(64).csr(MEDELEG, 1L << Cause.ECALL_FROM_U).csr(MSTATUS, SIE_BIT).code(USER, ECALL).enter(PRV_U, USER).run(1);
        assertEquals(PRV_S, h.cpu.privilege());
        assertEquals(STVEC_ADDR, h.cpu.pc());
        assertEquals(Cause.ECALL_FROM_U, h.csr(SCAUSE));
        assertEquals(USER, h.csr(SEPC));
        assertEquals(0, h.csr(MCAUSE));
        long s = h.csr(SSTATUS);
        assertEquals(0, s & SPP);
        assertEquals(SPIE, s & SPIE);
        assertEquals(0, s & SIE_BIT);
        // sret back to U
        h.code(STVEC_ADDR, SRET).run(1);
        assertEquals(PRV_U, h.cpu.privilege());
        assertEquals(USER, h.cpu.pc());
        assertEquals(SIE_BIT | SPIE, h.csr(SSTATUS) & (SIE_BIT | SPIE));
    }

    @Test
    void delegationNeverAppliesToMachineMode() {
        Hart h = hart(64).csr(MEDELEG, 0xB3FF).code(0).run(1);
        assertEquals(PRV_M, h.cpu.privilege());
        assertEquals(Cause.ILLEGAL_INSTRUCTION, h.csr(MCAUSE));
        assertEquals(0, h.csr(SCAUSE));
    }

    @Test
    void sModeExceptionDelegatedRecordsSpp() {
        Hart h = hart(32).csr(MEDELEG, 1L << Cause.ILLEGAL_INSTRUCTION).code(USER, 0).enter(PRV_S, USER).run(1);
        assertEquals(PRV_S, h.cpu.privilege());
        assertEquals(SPP, h.csr(SSTATUS) & SPP);
        assertEquals(Cause.ILLEGAL_INSTRUCTION, h.csr(SCAUSE));
        h.code(STVEC_ADDR, SRET).run(1);
        assertEquals(PRV_S, h.cpu.privilege());
    }

    @Test
    void privilegedInstructionRules() {
        assertIllegalIn(PRV_U, SRET, 0);
        assertIllegalIn(PRV_S, MRET, 0);
        assertIllegalIn(PRV_U, WFI, 0);
        assertIllegalIn(PRV_U, sfenceVma(0, 0), 0);
        assertIllegalIn(PRV_S, SRET, TSR);
        assertIllegalIn(PRV_S, WFI, TW);
        assertIllegalIn(PRV_S, sfenceVma(0, 0), TVM);
        assertIllegalIn(PRV_S, csrrs(3, SATP, 0), TVM);
        // allowed without the trap bits
        for (int inst : new int[] {sfenceVma(0, 0), csrrs(3, SATP, 0)}) {
            Hart h = hart(64).code(USER, inst).enter(PRV_S, USER).run(1);
            assertEquals(USER + 4, h.cpu.pc());
        }
    }

    private static void assertIllegalIn(int priv, int inst, long mstatusBits) {
        Hart h = hart(64).csr(MSTATUS, mstatusBits).code(USER, inst).enter(priv, USER).run(1);
        assertEquals(Cause.ILLEGAL_INSTRUCTION, h.csr(MCAUSE), "0x" + Integer.toHexString(inst) + " in mode " + priv);
        assertEquals(USER, h.csr(MEPC));
    }

    // ---- interrupts ----

    @Test
    void machineTimerInterrupt() {
        Hart h = hart(64).csr(MIE, MTIP).code(addi(1, 0, 1), addi(2, 0, 2), addi(3, 0, 3)).run(1);
        h.cpu.setMachineTimerInterrupt(true);
        h.run(1);
        assertEquals(RAM + 8, h.cpu.pc()); // globally disabled in M-mode
        h.csr(MSTATUS, MIE_BIT).run(1);
        assertEquals(MTVEC_ADDR, h.cpu.pc());
        assertEquals(INT64 | Cause.MACHINE_TIMER, h.csr(MCAUSE));
        assertEquals(RAM + 8, h.csr(MEPC));
        assertEquals(2, h.cpu.instret());
        assertEquals(MTIP, h.csr(MIP) & MTIP);
    }

    @Test
    void machineInterruptsAreAlwaysEnabledInLowerModes() {
        Hart h = hart(32).csr(MIE, MSIP).code(USER, addi(1, 0, 1)).enter(PRV_U, USER);
        h.cpu.setMachineSoftwareInterrupt(true);
        h.run(1);
        assertEquals(PRV_M, h.cpu.privilege());
        assertEquals(0x8000_0000L | Cause.MACHINE_SOFTWARE, h.csr(MCAUSE));
        assertEquals(USER, h.csr(MEPC));
    }

    @Test
    void interruptPriority() {
        Hart h = hart(64).csr(MIE, -1L).csr(MSTATUS, MIE_BIT).csr(MIP, STIP | SSIP | SEIP);
        h.cpu.setMachineTimerInterrupt(true);
        h.cpu.setMachineSoftwareInterrupt(true);
        h.cpu.setExternalInterrupt(true, true);
        int[] expected = {Cause.MACHINE_EXTERNAL, Cause.MACHINE_SOFTWARE, Cause.MACHINE_TIMER, Cause.SUPERVISOR_EXTERNAL,
                Cause.SUPERVISOR_SOFTWARE, Cause.SUPERVISOR_TIMER};
        for (int cause : expected) {
            h.csr(MSTATUS, MIE_BIT).run(1);
            assertEquals(INT64 | cause, h.csr(MCAUSE));
            h.csr(MIE, h.csr(MIE) & ~(1L << cause));
        }
    }

    @Test
    void delegatedSupervisorInterrupts() {
        Hart h = hart(64).csr(MIDELEG, STIP).csr(MIE, STIP).csr(MSTATUS, MIE_BIT).csr(MIP, STIP).code(addi(1, 0, 1));
        h.code(USER, addi(1, 0, 1));
        h.run(1);
        assertEquals(RAM + 4, h.cpu.pc()); // delegated interrupts are never taken in M-mode
        h.enter(PRV_U, USER).run(1);
        assertEquals(PRV_S, h.cpu.privilege());
        assertEquals(INT64 | Cause.SUPERVISOR_TIMER, h.csr(SCAUSE));
        assertEquals(USER, h.csr(SEPC));
        // in S-mode they need SIE
        h = hart(64).csr(MIDELEG, STIP).csr(MIE, STIP).csr(MIP, STIP).code(USER, addi(1, 0, 1), addi(1, 0, 2)).enter(PRV_S, USER).run(1);
        assertEquals(USER + 4, h.cpu.pc());
        h.csr(SSTATUS, SIE_BIT).run(1);
        assertEquals(STVEC_ADDR, h.cpu.pc());
        assertEquals(SPP, h.csr(SSTATUS) & SPP);
    }

    @Test
    void sieAndSipShowOnlyDelegatedBits() {
        Hart h = hart(64).csr(MIE, MTIP | STIP).csr(MIP, STIP | SSIP);
        assertEquals(0, h.csr(SIE));
        assertEquals(0, h.csr(SIP));
        h.csr(MIDELEG, STIP | SSIP);
        assertEquals(STIP, h.csr(SIE));
        assertEquals(STIP | SSIP, h.csr(SIP));
        h.csr(SIP, 0); // only SSIP is writable through sip
        assertEquals(STIP, h.csr(MIP));
        h.csr(SIE, -1L);
        assertEquals(MTIP | STIP | SSIP, h.csr(MIE));
    }

    @Test
    void externalSeipIsNotLatchedByCsrrs() {
        Hart h = hart(64).reg(1, SSIP).code(csrrs(3, MIP, 1)).run(0);
        h.cpu.setExternalInterrupt(false, true);
        h.run(1);
        assertEquals(SEIP, h.x(3) & SEIP);
        h.cpu.setExternalInterrupt(false, false);
        assertEquals(SSIP, h.csr(MIP)); // software SEIP stayed clear
    }

    @Test
    void vectoredModeOffsetsInterruptsOnly() {
        Hart h = hart(64).csr(MTVEC, MTVEC_ADDR | 1).csr(MIE, MTIP).csr(MSTATUS, MIE_BIT);
        h.cpu.setMachineTimerInterrupt(true);
        h.run(1);
        assertEquals(MTVEC_ADDR + 4 * Cause.MACHINE_TIMER, h.cpu.pc());
        h = hart(64).csr(MTVEC, MTVEC_ADDR | 1).code(ECALL).run(1);
        assertEquals(MTVEC_ADDR, h.cpu.pc());
    }

    @Test
    void wfiWaitsAndWakesWithoutGlobalEnable() {
        Hart h = hart(64).csr(MIE, MTIP).code(WFI, addi(1, 0, 1)).run(1);
        assertTrue(h.cpu.isWaitingForInterrupt());
        long cycles = h.cpu.cycles();
        h.run(5);
        assertEquals(RAM + 4, h.cpu.pc());
        assertEquals(cycles + 5, h.cpu.cycles());
        assertEquals(1, h.cpu.instret());
        h.cpu.setMachineTimerInterrupt(true);
        h.run(1); // MIE=0: wakes up and continues without trapping
        assertFalse(h.cpu.isWaitingForInterrupt());
        assertEquals(1, h.x(1));
        // with MIE=1 the interrupt is taken with mepc after the wfi
        h = hart(64).csr(MIE, MTIP).csr(MSTATUS, MIE_BIT).code(WFI).run(1);
        h.cpu.setMachineTimerInterrupt(true);
        h.run(1);
        assertEquals(RAM + 4, h.csr(MEPC));
        assertEquals(INT64 | Cause.MACHINE_TIMER, h.csr(MCAUSE));
    }

    // ---- counters ----

    @Test
    void counterAccessIsGatedByCounteren() {
        Hart h = hart(64).code(USER, csrrs(3, CYCLE, 0)).enter(PRV_U, USER).run(1);
        assertEquals(Cause.ILLEGAL_INSTRUCTION, h.csr(MCAUSE));
        h = hart(64).csr(MCOUNTEREN, 1).code(USER, csrrs(3, CYCLE, 0)).enter(PRV_U, USER).run(1);
        assertEquals(Cause.ILLEGAL_INSTRUCTION, h.csr(MCAUSE)); // scounteren also needed for U
        h = hart(64).csr(MCOUNTEREN, 7).csr(SCOUNTEREN, 7).code(USER, csrrs(3, CYCLE, 0), csrrs(4, INSTRET, 0), csrrs(5, TIME, 0))
                .enter(PRV_U, USER).run(3);
        assertEquals(USER + 12, h.cpu.pc());
        assertEquals(2, h.x(4)); // the mret and the cycle read
        assertTrue(h.x(3) > 0);
        assertEquals(h.x(3) + 2, h.x(5)); // time defaults to the cycle counter
        h = hart(64).csr(MCOUNTEREN, 2).code(USER, csrrs(5, TIME, 0)).enter(PRV_S, USER).run(1);
        assertEquals(USER + 4, h.cpu.pc());
    }

    @Test
    void counterWrites() {
        Hart h = hart(64).reg(1, 1000).code(csrrw(0, MINSTRET, 1), csrrs(3, MINSTRET, 0), csrrw(0, MCYCLE, 1), csrrs(4, MCYCLE, 0)).run(4);
        assertEquals(1000, h.x(3));
        assertEquals(1001, h.x(4));
        assertEquals(4, h.cpu.instret()); // the Cpu view is unaffected
        h = hart(32).reg(1, 5).code(csrrw(0, MINSTRETH, 1), csrrs(3, INSTRETH, 0), csrrs(4, INSTRET, 0)).run(3);
        assertEquals(5, h.x(3));
        assertEquals(1, h.x(4));
    }

    @Test
    void timeComesFromTheTimeSource() {
        Hart h = hart(32).code(csrrs(3, TIME, 0), csrrs(4, TIMEH, 0)).run(0);
        h.cpu.setTimeSource(() -> 0x1_2345_6789L);
        h.run(2);
        assertEquals(0x2345_6789L, h.x(3));
        assertEquals(1, h.x(4));
    }
}
