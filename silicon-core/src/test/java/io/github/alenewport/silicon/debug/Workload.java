package io.github.alenewport.silicon.debug;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;

import io.github.alenewport.silicon.cpu.riscv.Prog;
import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.dev.DiskImage;
import io.github.alenewport.silicon.gpu.Gpu;

/** Guest programs that keep every device busy, for snapshot and replay tests. */
final class Workload {
    static final int T0 = 5, T1 = 6, T2 = 7, S0 = 8, S1 = 9, S2 = 18, S3 = 19, S4 = 20, S5 = 21, S6 = 22, T3 = 28, T4 = 29;
    static final int MTVEC = 0x305, MIE = 0x304, MSTATUS = 0x300;

    private Workload() { }

    /**
     * Endless loop on a {@link RiscvComputer}: echoes keys to the UART, stores mouse events and
     * squares in RAM, writes framebuffer pixels, prints a dot and DMA-writes a disk sector every 64
     * iterations. A disk read is started at boot and the GPU has 40 fill/present commands queued.
     */
    static RiscvComputer computer() {
        Prog p = new Prog()
                .li(S0, 0x8000_4000).li(S1, 0x1000_0000).li(S2, 0x1000_1000).li(S3, 0x2000_1000).li(S5, 0x1000_3000).li(S6, 0x1000_2000)
                .emit(sw(0, S5, 4)).li(T0, 4).emit(sw(T0, S5, 8)).li(T0, 0x8001_0000).emit(sw(T0, S5, 12))
                .emit(addi(T0, 0, 1), sw(T0, S5, 16), addi(S4, 0, 0))
                .label("loop")
                .emit(lw(T0, S2, 0), andi(T0, T0, 1)).to("nokey", o -> beq(T0, 0, o))
                .emit(lw(T1, S2, 4), sb(T1, S1, 0))
                .label("nokey")
                .emit(lw(T0, S6, 0x18)).to("nomouse", o -> beq(T0, 0, o))
                .emit(lw(T1, S6, 0x10), sw(T1, S0, 2032))
                .label("nomouse")
                .emit(andi(T2, S4, 1023), slli(T2, T2, 2), add(T2, T2, S0), mul(T3, S4, S4), sw(T3, T2, 0))
                .emit(addi(T4, 0, 7), mul(T2, S4, T4), lui(T4, 0x10), addi(T4, T4, -1), and(T2, T2, T4), slli(T2, T2, 2),
                        add(T2, T2, S3), sw(S4, T2, 0))
                .emit(andi(T0, S4, 63)).to("skip", o -> bne(T0, 0, o))
                .emit(addi(T1, 0, '.'), sb(T1, S1, 0))
                .emit(lw(T0, S5, 0x14), addi(T1, 0, 1)).to("skip", o -> beq(T0, T1, o))
                .emit(srli(T0, S4, 6), andi(T0, T0, 7), sw(T0, S5, 4), addi(T1, 0, 1), sw(T1, S5, 8), sw(S0, S5, 12),
                        addi(T1, 0, 2), sw(T1, S5, 16))
                .label("skip")
                .emit(addi(S4, S4, 1)).to("loop", o -> jal(0, o));
        byte[] disk = new byte[64 * DiskImage.SECTOR_SIZE];
        for (int i = 0; i < disk.length; i++) disk[i] = (byte) (i * 31 + 7);
        RiscvComputer c = new RiscvComputer(32, 1 << 20, DiskImage.of(disk), 320, 240);
        c.machine().loadBinary(p.bytes());
        Gpu g = c.gpu();
        g.write(Gpu.RING_BASE, 4, 0);
        g.write(Gpu.RING_SIZE, 4, 64 * 1024);
        int[] ring = new int[1024];
        int n = 0;
        n = cmd(ring, n, Gpu.OP_SET_TARGET, 0x10000, 64, 64);
        for (int k = 0; k < 40; k++) {
            n = cmd(ring, n, Gpu.OP_FILL_RECT, k, k, 24, 24, 0x010203 * k);
            n = cmd(ring, n, Gpu.OP_PRESENT, 0);
        }
        for (int i = 0; i < n; i++) g.write(Gpu.VRAM + 4L * i, 4, ring[i] & 0xFFFFFFFFL);
        g.write(Gpu.RING_TAIL, 4, 4L * n);
        return c;
    }

    private static int cmd(int[] ring, int n, int op, int... args) {
        ring[n++] = op | args.length << 16;
        for (int a : args) ring[n++] = a;
        return n;
    }

    /**
     * A {@link RiscvMachine} program driven by CLINT timer interrupts: it sleeps in WFI, and every
     * 500 cycles the handler echoes received UART bytes (also storing them in RAM), prints a digit and
     * re-arms the timer; after 200 interrupts it powers off with exit code 0.
     */
    static RiscvMachine machine() {
        Prog p = new Prog()
                .li(S1, 0x1000_0000).li(S0, 0x8000_4000).emit(lui(S3, 0x2004))
                .emit(auipc(T0, 0)).to("handler", o -> addi(T0, T0, o + 4)).emit(csrrw(0, MTVEC, T0))
                .emit(addi(T0, 0, 500), sw(T0, S3, 0), sw(0, S3, 4))
                .emit(addi(T0, 0, 0x80), csrrs(0, MIE, T0), csrrsi(0, MSTATUS, 8))
                .label("idle").emit(WFI).to("idle", o -> jal(0, o))
                .label("handler").emit(addi(S4, S4, 1))
                .label("rx").emit(lbu(T0, S1, 5), andi(T0, T0, 1)).to("norx", o -> beq(T0, 0, o))
                .emit(lbu(T1, S1, 0), sb(T1, S1, 0), sw(T1, S0, 0), addi(S0, S0, 4)).to("rx", o -> jal(0, o))
                .label("norx").emit(andi(T1, S4, 7), addi(T1, T1, '0'), sb(T1, S1, 0))
                .emit(lw(T0, S3, 0), addi(T0, T0, 500), sw(T0, S3, 0))
                .emit(addi(T1, 0, 200)).to("ret", o -> bne(S4, T1, o))
                .li(T0, 0x10_0000).li(T1, 0x5555).emit(sw(T1, T0, 0))
                .label("ret").emit(MRET);
        RiscvMachine m = new RiscvMachine(32, 1 << 20);
        m.loadBinary(p.bytes());
        return m;
    }
}
