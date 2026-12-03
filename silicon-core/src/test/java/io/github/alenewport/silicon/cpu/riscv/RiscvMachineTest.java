package io.github.alenewport.silicon.cpu.riscv;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static io.github.alenewport.silicon.cpu.riscv.RiscvMachine.StopReason.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

class RiscvMachineTest {
    private static final int T0 = 5, T1 = 6, T2 = 7, S0 = 8, S1 = 9, A0 = 10, A1 = 11, A2 = 12;

    private static byte[] image(int... insts) {
        ByteBuffer b = ByteBuffer.allocate(insts.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i : insts) b.putInt(i);
        return b.array();
    }

    private static RiscvMachine machine(int xlen, int... insts) {
        RiscvMachine m = new RiscvMachine(xlen, 1 << 20);
        m.loadBinary(image(insts));
        return m;
    }

    /** a1 = syscon; a2 = FAIL | (a0 << 16); store. */
    private static final int[] EXIT_WITH_A0 = {lui(A1, 0x100), slli(A2, A0, 16), ori(A2, A2, 0x333), lui(T0, 0x3), or(A2, A2, T0), sw(A2, A1, 0)};

    private static int[] concat(int[]... parts) {
        return java.util.Arrays.stream(parts).flatMapToInt(java.util.Arrays::stream).toArray();
    }

    @Test
    void helloWorldThenPowerOff() {
        for (int xlen : new int[] {32, 64}) {
            RiscvMachine m = machine(xlen, lui(S0, 0x10000), addi(T0, 0, 'H'), sb(T0, S0, 0), addi(T0, 0, 'i'), sb(T0, S0, 0),
                    lui(S1, 0x100), lui(T1, 0x5), addi(T1, T1, 0x555), sw(T1, S1, 0), jal(0, 0));
            assertEquals(HALTED, m.run(1000));
            assertEquals(0, m.exitCode());
            assertEquals("Hi", new String(m.uart().takeOutput()));
            assertEquals(9, m.cpu().instret());
            assertEquals(HALTED, m.run(10)); // stays halted
        }
    }

    @Test
    void exitCodeFromFailEncoding() {
        RiscvMachine m = machine(64, concat(new int[] {addi(A0, 0, 42)}, EXIT_WITH_A0));
        assertEquals(HALTED, m.run(100));
        assertEquals(42, m.exitCode());
        assertTrue(m.cpu().isHalted());
    }

    @Test
    void budgetAndBreakpoints() {
        RiscvMachine m = machine(32, addi(T0, T0, 1), addi(T1, T1, 1), jal(0, -8));
        assertEquals(BUDGET_EXHAUSTED, m.run(30));
        assertEquals(30, m.cpu().instret());
        m.addBreakpoint(RiscvMachine.RAM_BASE + 4);
        assertEquals(BREAKPOINT, m.run(100));
        assertEquals(RiscvMachine.RAM_BASE + 4, m.cpu().pc());
        long count = m.cpu().reg(T1);
        assertEquals(BREAKPOINT, m.run(100)); // resumes past the breakpoint and stops on the next visit
        assertEquals(count + 1, m.cpu().reg(T1));
        m.removeBreakpoint(RiscvMachine.RAM_BASE + 4);
        assertEquals(BUDGET_EXHAUSTED, m.run(10));
    }

    @Test
    void trapLoopsAreBoundedByTheBudget() {
        RiscvMachine m = machine(64, 0); // illegal instruction, mtvec = 0 is unmapped: endless faults
        assertEquals(BUDGET_EXHAUSTED, m.run(1000));
        assertEquals(0, m.cpu().instret());
        assertEquals(Cause.INSTRUCTION_ACCESS_FAULT, m.cpu().readCsr(Csr.MCAUSE));
    }

    @Test
    void wfiWithNothingToWakeItIsIdle() {
        RiscvMachine m = machine(64, WFI, addi(T0, 0, 1));
        assertEquals(WFI_IDLE, m.run(100));
        assertTrue(m.cpu().isWaitingForInterrupt());
        assertEquals(RiscvMachine.RAM_BASE + 4, m.cpu().pc());
        // the host raises an external interrupt line (as a PLIC would): enabled in mie, so WFI resumes
        m.cpu().writeCsr(Csr.MIE, Csr.MEIP);
        m.cpu().setExternalInterrupt(true, false);
        assertEquals(BUDGET_EXHAUSTED, m.run(1));
        assertEquals(1, m.cpu().reg(T0));
    }

    @Test
    void clintTimerInterruptWakesWfi() {
        for (int xlen : new int[] {32, 64}) {
            int[] program = concat(new int[] {
                    auipc(T0, 0), addi(T0, T0, 64), csrrw(0, Csr.MTVEC, T0),  // 0..8: handler at +64
                    lui(S0, 0x200C), addi(S0, S0, -8), lw(T1, S0, 0),          // 12..20: t1 = mtime (low word)
                    addi(T1, T1, 1000), lui(S1, 0x2004), sw(0, S1, 4), sw(T1, S1, 0), // 24..36: mtimecmp = mtime + 1000
                    addi(T2, 0, 128), csrrs(0, Csr.MIE, T2), csrrsi(0, Csr.MSTATUS, 8), // 40..48: MTIE, MIE
                    WFI, jal(0, -4), 0},                                        // 52..60
                    new int[] {csrrs(A0, Csr.MCAUSE, 0), andi(A0, A0, 0xFF)},  // 64: handler exits with the cause
                    EXIT_WITH_A0);
            RiscvMachine m = machine(xlen, program);
            assertEquals(HALTED, m.run(1000), "xlen " + xlen);
            assertEquals(Cause.MACHINE_TIMER, m.exitCode());
            assertTrue(m.clint().mtime() >= 1000);
            assertTrue(m.cpu().instret() < 40, "WFI was fast-forwarded, not spun");
            assertEquals(RiscvMachine.RAM_BASE + 56, m.cpu().readCsr(Csr.MEPC));
            assertEquals(m.clint().mtime(), m.cpu().cycles()); // mtime ticks with guest cycles
        }
    }

    @Test
    void timeCsrReadsMtime() {
        RiscvMachine m = machine(64, addi(T0, 0, 1), addi(T0, 0, 1), csrrs(A0, Csr.TIME, 0));
        m.run(3);
        assertEquals(2, m.cpu().reg(A0));
    }

    @Test
    void uartLoopbackSeenByGuest() {
        // enable loopback, send 'Q', poll LSR.DR, read it back and exit with it
        RiscvMachine m = machine(32, concat(new int[] {
                lui(S0, 0x10000), addi(T0, 0, 0x10), sb(T0, S0, 4), addi(T0, 0, 'Q'), sb(T0, S0, 0),
                lbu(T1, S0, 5), andi(T1, T1, 1), beq(T1, 0, -8), lbu(A0, S0, 0)}, EXIT_WITH_A0));
        assertEquals(HALTED, m.run(1000));
        assertEquals('Q', m.exitCode());
        assertEquals(0, m.uart().takeOutput().length);
    }

    @Test
    void hostInputReachesGuest() {
        RiscvMachine m = machine(64, concat(new int[] {
                lui(S0, 0x10000), lbu(T1, S0, 5), andi(T1, T1, 1), beq(T1, 0, -8), lbu(A0, S0, 0)}, EXIT_WITH_A0));
        assertEquals(BUDGET_EXHAUSTED, m.run(50)); // polling, nothing received yet
        assertTrue(m.uart().receive('Z'));
        assertEquals(HALTED, m.run(50));
        assertEquals('Z', m.exitCode());
    }

    @Test
    void loadBinaryResetsTheMachine() {
        RiscvMachine m = machine(64, addi(T0, 0, 5), jal(0, 0));
        m.run(10);
        m.loadBinary(image(addi(T1, 0, 6)));
        assertEquals(0, m.cpu().reg(T0));
        assertEquals(0, m.clint().mtime());
        assertEquals(RiscvMachine.RAM_BASE, m.cpu().pc());
        assertEquals(0, m.bus().load(RiscvMachine.RAM_BASE + 4, 4)); // old image cleared
        m.run(1);
        assertEquals(6, m.cpu().reg(T1));
    }
}
