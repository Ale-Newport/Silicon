package io.github.alenewport.silicon.cli;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunCommandTest {
    @Test
    void runsSiliconCAssemblyObjectsAndExecutables(@TempDir Path dir) throws Exception {
        Path sc = dir.resolve("hello.sc");
        Files.writeString(sc, Cli.HELLO_SC);
        String expected = "Hello from SiliconC!\n1^2 = 1\n2^2 = 4\n3^2 = 9\n";
        assertEquals(expected, Cli.run("run", sc.toString()).ok());
        assertEquals(expected, Cli.run("run", "-O0", sc.toString()).ok());

        Path s = dir.resolve("hi.s");
        Files.writeString(s, Cli.helloAsm("hi\\n", 9));
        Cli.Result r = Cli.run("run", s.toString());
        assertEquals(9, r.code(), r.err());
        assertEquals("hi\n", r.out());

        Cli.run("asm", s.toString()).ok();
        assertEquals(9, Cli.run("run", dir.resolve("hi.o").toString()).code());
        Cli.run("link", dir.resolve("hi.o").toString(), "-o", dir.resolve("hi").toString()).ok();
        assertEquals("hi\n", Cli.run("run", dir.resolve("hi").toString()).out());

        assertEquals(9, Cli.run("run", "--rv64", s.toString()).code(), "the same source works on RV64");
    }

    @Test
    void exitStatusIsTheLowByteOfMainsResult(@TempDir Path dir) throws Exception {
        Path sc = dir.resolve("exit.sc");
        Files.writeString(sc, "int main() { return 300; }");
        assertEquals(300 & 0xFF, Cli.run("run", sc.toString()).code());
    }

    @Test
    void connectsStandardInputToTheUart(@TempDir Path dir) throws Exception {
        Path sc = dir.resolve("upper.sc");
        Files.writeString(sc, """
                int main() {
                    int lines = 0;
                    for (int c = getchar(); c != -1; c = getchar()) {
                        if (c >= 'a' && c <= 'z') c = c - 'a' + 'A';
                        if (c == '\\n') lines++;
                        putchar(c);
                    }
                    return lines;
                }
                """);
        String input = "silicon\nreads more than the sixteen bytes of the receive fifo\nthree\n";
        Cli.Result r = Cli.runWithInput(input, "run", sc.toString());
        assertEquals(3, r.code(), r.err());
        assertEquals(input.toUpperCase(java.util.Locale.ROOT), r.out());
        assertEquals(0, Cli.runWithInput("", "run", sc.toString()).code(), "empty input ends at once");
    }

    @Test
    void reportsGuestFailures(@TempDir Path dir) throws Exception {
        Path crash = dir.resolve("crash.sc");
        Files.writeString(crash, "int main() { int* p = (int*)0x40; return *p; }");
        Cli.run("run", crash.toString()).fails(125, "error: guest trap with no handler: load access fault at pc 0x8").fails(125, "(mtval 0x40)");

        Path loop = dir.resolve("loop.sc");
        Files.writeString(loop, "int main() { while (1) { } }");
        Cli.run("run", "--max-cycles", "50_000", loop.toString()).fails(124, "error: cycle budget of 50000 exhausted");

        Path idle = dir.resolve("idle.s");
        Files.writeString(idle, "_start: wfi\n j _start\n");
        Cli.run("run", idle.toString()).fails(125, "guest waits for an interrupt that can never arrive");

        Path nul = dir.resolve("null.s");
        Files.writeString(nul, "_start: jr zero\n");
        Cli.run("run", nul.toString()).fails(125, "guest jumped to address 0");
    }

    @Test
    void tracesInstructions(@TempDir Path dir) throws Exception {
        Path s = dir.resolve("hi.s");
        Files.writeString(s, Cli.helloAsm("x", 0));
        Cli.Result r = Cli.run("run", "--trace", "3", s.toString());
        assertEquals("x", r.ok());
        assertEquals("""
                trace: 80000000: 00000517  auipc a0, 0x0
                trace: 80000004: 03450513  addi a0, a0, 52
                trace: 80000008: 100002b7  lui t0, 0x10000
                """, r.err());
    }

    @Test
    void configuresRamAndTheBareMetalStackTop(@TempDir Path dir) throws Exception {
        assertEquals(64 << 20, Toolchain.parseRamSize("64M"));
        assertEquals(64 << 20, Toolchain.parseRamSize("64MiB"));
        assertEquals(1 << 20, Toolchain.parseRamSize("1048576"));

        Path sc = dir.resolve("exit.sc");
        Files.writeString(sc, "int main() { return 0; }");
        Cli.run("run", "--ram", "64M", sc.toString()).ok();

        String assembly = Toolchain.compile(java.util.List.of(sc), false, true, 64 << 20);
        int stackTop = (int) (RiscvMachine.RAM_BASE + (64L << 20));
        assertTrue(assembly.contains("li sp, " + stackTop), assembly);

        Cli.run("run", "--ram", "0", sc.toString()).fails(2, "--ram must be between 1M and 256M");
        Cli.run("run", "--ram", "1G", sc.toString()).fails(2, "--ram must be between 1M and 256M");
        Cli.run("run", "--ram", "lots", sc.toString()).fails(2, "is not a valid RAM size");
    }

    @Test
    void reportsBadInput(@TempDir Path dir) throws Exception {
        Path junk = dir.resolve("junk.bin");
        Files.writeString(junk, "hello");
        Cli.run("run", junk.toString()).fails(1, "junk.bin: not an ELF file, .s or .sc source");
        Path bad = dir.resolve("bad.sc");
        Files.writeString(bad, "int main() { return x; }");
        Cli.run("run", bad.toString()).fails(1, "bad.sc:1:21: error: undeclared identifier 'x'");
        Path badAsm = dir.resolve("bad.s");
        Files.writeString(badAsm, "  jal nowhere\n");
        Cli.run("run", badAsm.toString()).fails(1, "error: undefined symbol nowhere");
        Cli.run("run", "--max-cycles", "0", bad.toString()).fails(2, "--max-cycles must be positive");
        Cli.run("run", "--trace", "-2", bad.toString()).fails(2, "--trace must not be negative");
        Cli.run("run", dir.resolve("gone.s").toString()).fails(1, "gone.s: no such file");

        Path far = dir.resolve("far.s");
        Files.writeString(far, "_start: j _start\n");
        Cli.run("asm", far.toString()).ok();
        Cli.run("link", dir.resolve("far.o").toString(), "--base", "0x1000", "-o", dir.resolve("far").toString()).ok();
        Cli.run("run", dir.resolve("far").toString()).fails(1, "is not in RAM");
    }

    @Test
    void runsAProgramWithOnlyBss(@TempDir Path dir) throws Exception {
        Path s = dir.resolve("bss.s");
        Files.writeString(s, ".bss\n.globl buf\nbuf: .space 16\n");
        // nothing to load into RAM: the guest starts on zeroed memory and traps
        Cli.run("run", s.toString()).fails(125, "illegal instruction at pc 0x80000000");
    }
}
