package io.github.alenewport.silicon.cpu.riscv;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static io.github.alenewport.silicon.cpu.riscv.Hart.RAM;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.machine.Stateful;
import org.junit.jupiter.api.Test;

class CpuStateTest {
    @Test
    void restoreBringsBackRegistersCsrsAndReservation() {
        Hart h = new Hart(64).reg(1, RAM + 0x2000).reg(2, 9).csr(Csr.MSCRATCH, 0x1234).csr(Csr.MTVEC, RAM + 0x100);
        h.code(lrD(3, 1), scD(4, 1, 2), scD(5, 1, 2)).run(1);
        Stateful.State s = h.cpu.saveState();
        h.run(2).csr(Csr.MSCRATCH, 7);
        assertEquals(0, h.x(4));
        assertEquals(1, h.x(5));
        h.cpu.restoreState(s);
        assertEquals(RAM + 4, h.cpu.pc());
        assertEquals(0x1234, h.csr(Csr.MSCRATCH));
        assertEquals(1, h.cpu.instret());
        h.run(1);
        assertEquals(0, h.x(4), "reservation was part of the state");
    }

    @Test
    void tlbContentsAndCountersSurviveRestore() {
        // Sv32: identity-map the first 16 pages of RAM and run them in S-mode.
        Hart h = new Hart(32);
        long root = RAM + 0x10_000, leafTable = RAM + 0x11_000;
        h.bus.store(root + 4L * (RAM >>> 22), 4, (leafTable >>> 12) << 10 | 1);
        for (int i = 0; i < 16; i++) h.bus.store(leafTable + 4L * i, 4, ((RAM >>> 12) + i) << 10 | 0xCF); // VRWX + A + D
        h.code(addi(5, 5, 1), addi(5, 5, 1), addi(5, 5, 1), addi(5, 5, 1));
        h.csr(Csr.SATP, 1L << 31 | root >>> 12).enter(Csr.PRV_S, RAM);
        h.run(1);
        Stateful.State s = h.cpu.saveState();
        long hits = h.cpu.tlbHits(), misses = h.cpu.tlbMisses();
        h.run(3);
        h.cpu.restoreState(s);
        assertEquals(hits, h.cpu.tlbHits());
        assertEquals(misses, h.cpu.tlbMisses());
        h.run(1);
        assertEquals(misses, h.cpu.tlbMisses(), "entry still cached after restore: no new walk");
    }
}
