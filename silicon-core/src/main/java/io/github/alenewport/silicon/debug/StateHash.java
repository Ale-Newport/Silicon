package io.github.alenewport.silicon.debug;

import io.github.alenewport.silicon.cpu.riscv.Csr;
import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvCpu;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.dev.Keyboard;
import io.github.alenewport.silicon.dev.Mouse;
import io.github.alenewport.silicon.machine.Cpu;
import java.util.Arrays;

/**
 * A 64-bit fingerprint of everything a guest or host can observe without side effects: registers,
 * CSRs, counters, RAM, UART output, CLINT and syscon, and for a {@link RiscvComputer} also pixels,
 * VRAM, GPU counters, disk contents, RTC, PLIC pending bits and the input FIFO levels. Equal states
 * give equal hashes; used to check that replay is exact. Not a cryptographic hash.
 */
public final class StateHash {
    private static final int[] CSRS = {Csr.MSTATUS, Csr.MEDELEG, Csr.MIDELEG, Csr.MIE, Csr.MTVEC, Csr.MCOUNTEREN, Csr.MSCRATCH,
            Csr.MEPC, Csr.MCAUSE, Csr.MTVAL, Csr.MIP, Csr.STVEC, Csr.SCOUNTEREN, Csr.SSCRATCH, Csr.SEPC, Csr.SCAUSE, Csr.STVAL,
            Csr.SATP, Csr.MCYCLE, Csr.MINSTRET, Csr.TIME, Csr.MHARTID};

    private long h = 0xcbf2_9ce4_8422_2325L;

    private StateHash() { }

    private StateHash add(long v) {
        h = (h ^ v) * 0x0100_0000_01b3L;
        h ^= h >>> 29;
        return this;
    }

    public static long of(RiscvMachine m) {
        StateHash s = new StateHash();
        RiscvCpu cpu = m.cpu();
        for (Cpu.Register r : cpu.registers()) s.add(r.value());
        s.add(cpu.cycles()).add(cpu.instret()).add(cpu.isHalted() ? 1 : 0).add(cpu.isWaitingForInterrupt() ? 1 : 0);
        for (int c : CSRS) s.add(cpu.readCsr(c));
        s.add(Arrays.hashCode(m.ram().data()));
        s.add(Arrays.hashCode(m.uart().output())).add(m.uart().droppedOutput()).add(m.uart().rxFree());
        s.add(m.clint().mtime()).add(m.clint().mtimecmp());
        s.add(m.syscon().isPoweredOff() ? 1 : 0).add(m.syscon().exitCode());
        return s.h;
    }

    public static long of(RiscvComputer c) {
        StateHash s = new StateHash().add(of(c.machine()));
        s.add(Arrays.hashCode(c.framebuffer().pixels())).add(c.framebuffer().frontPage()).add(c.framebuffer().vsyncCount());
        s.add(Arrays.hashCode(c.gpu().vram())).add(c.gpu().stats().hashCode()).add(c.gpu().errorCode()).add(c.gpu().isBusy() ? 1 : 0);
        s.add(Arrays.hashCode(c.disk().disk().bytes())).add(c.rtc().cycles()).add(c.plic().pending());
        // Status and count registers have no read side effects.
        s.add(c.keyboard().read(Keyboard.STATUS, 4)).add(c.keyboard().read(Keyboard.COUNT, 4));
        for (int r : new int[] {Mouse.STATUS, Mouse.X, Mouse.Y, Mouse.BUTTONS, Mouse.COUNT}) s.add(c.mouse().read(r, 4));
        return s.h;
    }
}
