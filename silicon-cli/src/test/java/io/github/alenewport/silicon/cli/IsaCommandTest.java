package io.github.alenewport.silicon.cli;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.isa.IsaLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IsaCommandTest {
    private static Path example(Path dir, String name) throws Exception {
        Path p = dir.resolve(name + ".asm");
        Files.writeString(p, IsaLoader.resource("examples/" + name + ".asm"));
        return p;
    }

    @Test
    void listsTheBundledCpus() {
        String out = Cli.run("isa", "list").ok();
        assertEquals(3, out.lines().count(), out);
        assertTrue(out.startsWith("nibble4  Nibble-4   4-bit words,     256 x  8-bit memory cells, 16 instructions: "), out);
        assertTrue(out.contains("\nbyte8    Byte-8 ") && out.contains("\nword16   Word-16 "), out);
    }

    @Test
    void runsProgramsAndPrintsRegistersAndMemory(@TempDir Path dir) throws Exception {
        String out = Cli.run("isa", "run", "--cpu", "byte8", example(dir, "byte8-sort").toString(), "--dump", "data:8", "--dump", "0x1e").ok();
        assertTrue(out.startsWith("halted after 412 instructions, 745 cycles\nPC     = 0x1d  (29)\n"), out);
        assertTrue(out.contains("\nr3     = 0xc8  (200)\n"), out);
        assertTrue(out.endsWith("mem[0x1e..0x25]: 0 1 3 5 17 17 99 200\nmem[0x1e..0x1e]: 0\n"), out);

        String fib = Cli.run("isa", "run", "--cpu", "nibble4", example(dir, "nibble4-fib").toString(), "--dump", "0xF4").ok();
        assertTrue(fib.contains("\nA      = 0xd  (13)\n") && fib.endsWith("mem[0xf4..0xf4]: 13\n"), fib);

        assertTrue(Cli.run("isa", "run", "--cpu", "word16", example(dir, "word16-factorial").toString()).ok().startsWith("halted after "));
    }

    @Test
    void reportsErrors(@TempDir Path dir) throws Exception {
        Path sort = example(dir, "byte8-sort");
        Cli.Result limit = Cli.run("isa", "run", "--cpu", "byte8", sort.toString(), "--max-steps", "10")
                .fails(124, "error: step budget of 10 exhausted");
        assertTrue(limit.out().startsWith("stopped after 10 instructions"), limit.out());

        Cli.run("isa", "run", "--cpu", "byte8", example(dir, "word16-fib").toString()).fails(1, "word16-fib.asm:5:9: error: unknown instruction 'LI'");
        Cli.run("isa", "run", "--cpu", "z80", sort.toString()).fails(2, "unknown CPU 'z80'; have nibble4, byte8, word16");
        Cli.run("isa", "run", sort.toString()).fails(2, "Missing required option: '--cpu=NAME'");
        Cli.run("isa", "run", "--cpu", "byte8", sort.toString(), "--dump", "nope").fails(2, "no label 'nope'");
        Cli.run("isa", "run", "--cpu", "byte8", sort.toString(), "--dump", "0xFF:2").fails(2, "outside memory");
        Cli.run("isa", "run", "--cpu", "byte8", sort.toString(), "--dump", "0x7ffffffffffffffe:4096").fails(2, "outside memory");
        Cli.run("isa", "run", "--cpu", "byte8", sort.toString(), "--dump", "data:abc").fails(2, "'abc' is not a number");
        Cli.run("isa", "run", "--cpu", "byte8", dir.resolve("gone.asm").toString()).fails(1, "gone.asm: no such file");
        Cli.run("isa").fails(2, "missing subcommand: list or run");

        Path wild = dir.resolve("wild.asm");
        Files.writeString(wild, "        LDI 3\n        .byte 0xA1      ; SHL with a non-zero operand is not an instruction\n");
        Cli.Result fault = Cli.run("isa", "run", "--cpu", "nibble4", wild.toString()).fails(125, "error: CPU fault: ");
        assertTrue(fault.out().contains("\nA      = 0x3  (3)\n"), fault.out());
    }
}
