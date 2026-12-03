package io.github.alenewport.silicon.cpu.riscv;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.dev.DiskImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

class RiscvComputerTest {
    private static final int T0 = 5, T1 = 6, T2 = 7, S0 = 8, S1 = 9, A0 = 10;
    private static final int WFI = 0x10500073, MTVEC = 0x305, MIE = 0x304, MSTATUS = 0x300;

    /** Enables keyboard IRQ 2 in the PLIC, sleeps, and on the interrupt echoes the key to the UART and powers off. */
    private static final int[] PROGRAM = {
        lui(S0, 0x0C000), addi(T0, 0, 1), sw(T0, S0, 8),                 // priority[2] = 1
        lui(T1, 0x2), add(T1, T1, S0), addi(T0, 0, 4), sw(T0, T1, 0),    // enable source 2 for context 0
        lui(T1, 0x200), add(T1, T1, S0), sw(0, T1, 0),                    // threshold 0; t1 = context 0 base
        lui(S1, 0x10001), addi(T0, 0, 1), sw(T0, S1, 8),                  // keyboard CTRL: interrupt enable
        auipc(T2, 0), addi(T2, T2, 36), csrrw(0, MTVEC, T2),             // mtvec = handler
        lui(T0, 0x1), addi(T0, T0, -2048), csrrs(0, MIE, T0),            // mie.MEIE
        csrrsi(0, MSTATUS, 8),                                            // mstatus.MIE
        WFI, jal(0, -4),
        // handler
        lw(A0, T1, 4),                                                    // claim
        lw(T0, S1, 4), lui(S1, 0x10000), sb(T0, S1, 0),                  // read key, write UART
        sw(A0, T1, 4),                                                    // complete
        lui(S1, 0x100), lui(T0, 0x5), addi(T0, T0, 0x555), sw(T0, S1, 0), jal(0, 0)
    };

    @Test
    void keyboardInterruptWakesTheHartThroughThePlic() {
        RiscvComputer c = new RiscvComputer(DiskImage.blank(16));
        ByteBuffer b = ByteBuffer.allocate(PROGRAM.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i : PROGRAM) b.putInt(i);
        c.machine().loadBinary(b.array());
        assertEquals(RiscvMachine.StopReason.BUDGET_EXHAUSTED, c.run(5_000), "sleeps waiting for input");
        assertTrue(c.cpu().isWaitingForInterrupt());
        c.keyboard().press('A');
        assertEquals(RiscvMachine.StopReason.HALTED, c.run(5_000));
        assertEquals("A", new String(c.machine().uart().takeOutput()));
        assertEquals(0, c.plic().pending(), "interrupt was claimed and completed");
    }
}
