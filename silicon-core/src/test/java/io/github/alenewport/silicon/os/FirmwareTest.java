package io.github.alenewport.silicon.os;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.dev.DiskImage;
import io.github.alenewport.silicon.elf.Linker;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The SiliconOS firmware with small S-mode test kernels instead of the real one. */
class FirmwareTest {
    /** Boots the firmware with a disk holding {@code kernelAsm} and returns the computer after it halts. */
    static RiscvComputer boot(String kernelAsm, StringBuilder out) {
        byte[] kernel = Linker.link(List.of(Assembler.assemble("k.s", kernelAsm, 32)), SiliconOs.KERNEL_BASE, "_start").image();
        RiscvComputer c = new RiscvComputer(DiskImage.of(SfsImage.build(kernel, Map.of(), Set.of(), 64, 1)));
        c.machine().loadBinary(SiliconOs.firmware());
        c.machine().uart().setTransmitListener(b -> out.append((char) b));
        assertTrue(c.machine().uart().receive('x'));
        assertEquals(RiscvMachine.StopReason.HALTED, c.run(2_000_000), out::toString);
        return c;
    }

    @Test
    void loadsTheKernelAndServesSbiCalls() {
        StringBuilder out = new StringBuilder();
        RiscvComputer c = boot("""
                    .section .text.init
                    .globl _start
                _start:
                    mv s0, a1              # RAM size from the firmware
                    li a7, 1               # console_putchar
                    li a0, 'K'
                    ecall
                1:  li a7, 2               # console_getchar until the byte arrives
                    ecall
                    bltz a0, 1b
                    li a7, 1
                    ecall
                    la t0, trap            # delegated exception: illegal instruction lands here
                    csrw stvec, t0
                    .word 0
                    j fail
                trap:
                    csrr t0, scause
                    li t1, 2
                    bne t0, t1, fail
                    rdtime t0              # set_timer 1000 cycles ahead, wait for the S timer
                    addi a0, t0, 1000
                    li a1, 0
                    li a7, 0
                    ecall
                    li t0, 0x20
                    csrw sie, t0
                    wfi
                    csrr t1, sip
                    andi t1, t1, 0x20
                    beqz t1, fail
                    li a7, 1
                    li a0, 'T'
                    ecall
                    li a0, -1              # re-arming the timer clears the pending interrupt
                    li a1, -1
                    li a7, 0
                    ecall
                    csrr t1, sip
                    andi t1, t1, 0x20
                    bnez t1, fail
                    rdcycle t0             # counters are enabled for S-mode
                    li a7, 77              # unsupported function
                    ecall
                    li t1, -2
                    bne a0, t1, fail
                    srli a0, s0, 20        # shutdown(RAM size in MiB)
                    li a7, 8
                    ecall
                fail:
                    li a0, 99
                    li a7, 8
                    ecall
                """, out);
        assertEquals(64, c.machine().exitCode(), out::toString);
        assertTrue(out.toString().startsWith("SiliconOS firmware\nfirmware: RAM 64 MiB, kernel "), out::toString);
        assertTrue(out.toString().endsWith("at 80100000\nKxT"), out::toString);
    }

    @Test
    void refusesADiskWithoutFileSystem() {
        RiscvComputer c = new RiscvComputer(DiskImage.blank(64));
        c.machine().loadBinary(SiliconOs.firmware());
        StringBuilder out = new StringBuilder();
        c.machine().uart().setTransmitListener(b -> out.append((char) b));
        assertEquals(RiscvMachine.StopReason.HALTED, c.run(1_000_000));
        assertEquals(1, c.machine().exitCode());
        assertTrue(out.toString().contains("firmware: the disk is not an SFS image"), out::toString);
    }
}
