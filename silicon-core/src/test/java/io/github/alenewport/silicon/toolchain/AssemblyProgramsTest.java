package io.github.alenewport.silicon.toolchain;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine.StopReason;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Hand-written assembly through assembler, ELF object, linker, ELF executable and loader on the RISC-V machine. */
class AssemblyProgramsTest {
    /** Prints a string with a byte loop, then exits with code 3; the same source works on RV32 and RV64. */
    private static final String HELLO = """
                .equ UART, 0x10000000
                .equ SYSCON, 0x00100000
                .text
                .globl _start
            _start:
                la a0, msg
                li t0, UART
            1:  lbu t1, 0(a0)
                beqz t1, 2f
                sb t1, 0(t0)
                addi a0, a0, 1
                j 1b
            2:  li t0, SYSCON
                li t1, 0x33333          # 0x3333 | 3 << 16
                sw t1, 0(t0)
            3:  j 3b
                .section .rodata
            msg: .asciz "hello from assembly\\n"
            """;

    @ParameterizedTest
    @ValueSource(ints = {32, 64})
    void helloWorld(int xlen) {
        Pipeline.Run r = Pipeline.run(Pipeline.build(xlen, HELLO), "");
        assertEquals(StopReason.HALTED, r.stop());
        assertEquals("hello from assembly\n", r.out());
        assertEquals(3, r.exitCode());
    }

    @Test
    void crossFileCallsDataAndBss() {
        String main = """
                    .text
                    .globl _start
                _start:
                    li sp, 0x80100000
                    la s0, table            # .data in this file
                    lw a0, 0(s0)
                    lw a1, 4(s0)
                    call add_and_count      # defined in the other file
                    mv s1, a0
                    lui t0, %hi(word)       # absolute addressing of the other file's data
                    lw t1, %lo(word)(t0)
                    add s1, s1, t1
                    call add_and_count      # second call: counter in .bss becomes 2
                    lw t2, calls            # pc-relative load pseudo-instruction
                    slli t2, t2, 8
                    add s1, s1, t2
                    li t0, 0x00100000
                    slli s1, s1, 16
                    ori s1, s1, 0x333
                    li t1, 0x3000
                    or s1, s1, t1
                    sw s1, 0(t0)
                1:  j 1b
                    .data
                table: .word 20, 22
                """;
        String lib = """
                    .text
                    .globl add_and_count
                add_and_count:
                    la t0, calls
                    lw t1, 0(t0)
                    addi t1, t1, 1
                    sw t1, 0(t0)
                    add a0, a0, a1
                    ret
                    .section .rodata
                    .globl word
                    .balign 4
                word: .word 100
                    .bss
                    .globl calls
                    .balign 4
                calls: .zero 4
                """;
        Pipeline.Run r = Pipeline.run(Pipeline.build(main, lib), "");
        assertEquals(StopReason.HALTED, r.stop());
        assertEquals(2 * 256 + 42 + 100, r.exitCode());
    }

    @Test
    void siliconCLinkedWithTheAssemblyCsrLibrary() throws IOException {
        String csrS;
        try (InputStream in = Source.class.getResourceAsStream("/silicon/cc/lib/csr.s")) {
            csrS = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String program = """
                int main() {
                    uint misa = csr_read_misa();
                    uint before = csr_read_instret();
                    csr_write_mscratch(0xC0FFEEu);
                    if (csr_read_mscratch() != 0xC0FFEEu) return 1;
                    fmt_printf(putchar, "misa=%08x\\n", misa);
                    return csr_read_instret() > before ? 42 : 2;
                }
                """;
        for (SiliconC.Options level : new SiliconC.Options[]{SiliconC.Options.O0, SiliconC.Options.O1}) {
            String asm = Pipeline.compile(level, new Source("csr-demo.sc", program), Source.resource("lib/csr.sc"));
            Pipeline.Run r = Pipeline.run(Pipeline.build(asm, csrS), "");
            assertEquals(StopReason.HALTED, r.stop());
            assertEquals(42, r.exitCode());
            assertEquals("misa=40141101\n", r.out());
        }
    }
}
