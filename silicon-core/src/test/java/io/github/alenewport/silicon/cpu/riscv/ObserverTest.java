package io.github.alenewport.silicon.cpu.riscv;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static io.github.alenewport.silicon.cpu.riscv.Hart.RAM;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ObserverTest {
    @Test
    void trapListenerSeesEntryAndReturn() {
        Hart h = new Hart(32).csr(Csr.MTVEC, RAM + 0x100);
        h.code(ECALL, addi(5, 0, 1));
        h.code(RAM + 0x100, csrrs(6, Csr.MEPC, 0), addi(6, 6, 4), csrrw(0, Csr.MEPC, 6), MRET);
        List<RiscvCpu.TrapEvent> events = new ArrayList<>();
        h.cpu.setTrapListener(events::add);
        h.run(6);
        assertEquals(List.of(
                new RiscvCpu.TrapEvent(false, Cause.ECALL_FROM_M, RAM, 0, Csr.PRV_M, Csr.PRV_M, RAM + 0x100),
                new RiscvCpu.TrapEvent(false, -1, RAM + 0x10C, 0, Csr.PRV_M, Csr.PRV_M, RAM + 4)), events);
        assertEquals(1, h.x(5));
    }

    @Test
    void hartIdAndSnoopedStoresToTheReservationGranule() {
        long data = RAM + 0x2000;
        Hart h = new Hart(32).reg(1, data).reg(2, 3);
        h.cpu.setHartId(5);
        assertEquals(5, h.csr(Csr.MHARTID));
        h.code(lrW(3, 1), scW(4, 1, 2), lrW(3, 1), scW(5, 1, 2)).run(1);
        h.cpu.snoopStore(data + 8, 4); // next granule: reservation kept
        h.run(2);
        assertEquals(0, h.x(4));
        h.cpu.snoopStore(data + 7, 1); // same 8-byte granule: reservation lost
        h.run(1);
        assertEquals(1, h.x(5));
    }

    @Test
    void memoryObserverReportsPhysicalDataAccesses() {
        long data = RAM + 0x2000;
        Hart h = new Hart(32).reg(1, data).reg(2, 3);
        h.code(lw(3, 1, 0), sw(2, 1, 4), amo(0, 2, 4, 1, 2), lrW(5, 1), scW(6, 1, 2), scW(7, 1, 2));
        List<String> seen = new ArrayList<>();
        h.cpu.setMemoryObserver((pa, size, write) -> seen.add(Long.toHexString(pa) + (write ? " w" : " r") + size));
        h.run(6);
        String d = Long.toHexString(data);
        assertEquals(List.of(d + " r4", Long.toHexString(data + 4) + " w4", d + " r4", d + " w4", d + " r4", d + " w4"), seen,
                "fetches are not reported; a failed SC accesses nothing");
    }
}
