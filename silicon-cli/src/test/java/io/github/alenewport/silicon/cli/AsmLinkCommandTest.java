package io.github.alenewport.silicon.cli;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.elf.ElfFile;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AsmLinkCommandTest {
    private static final String MAIN = """
                .text
                .globl _start
            _start:
                li a0, 1
                call helper
            1:  j 1b
            """;
    private static final String LIB = """
                .text
                .globl helper
            helper:
                addi a0, a0, 1
                ret
            """;

    @Test
    void assemblesAndLinksObjects(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("main.s"), MAIN);
        Files.writeString(dir.resolve("lib.s"), LIB);
        Cli.run("asm", dir.resolve("main.s").toString()).ok();
        Cli.run("asm", dir.resolve("lib.s").toString(), "-o", dir.resolve("helper.o").toString()).ok();
        ElfFile obj = ElfFile.read(dir.resolve("main.o"));
        assertEquals(ElfFile.ET_REL, obj.type());
        assertEquals(32, obj.xlen());

        Path exe = dir.resolve("prog");
        Cli.run("link", dir.resolve("main.o").toString(), dir.resolve("helper.o").toString(), "-o", exe.toString()).ok();
        ElfFile elf = ElfFile.read(exe);
        assertEquals(ElfFile.ET_EXEC, elf.type());
        assertEquals(0x8000_0000L, elf.entry());

        Cli.run("link", dir.resolve("helper.o").toString(), dir.resolve("main.o").toString(), "-o", exe.toString(),
                "--base", "0x8000_1000", "--entry", "helper").ok();
        assertEquals(0x8000_1000L, ElfFile.read(exe).entry());
    }

    @Test
    void assemblesForRv64(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("main.s"), MAIN + "    ld a1, 0(sp)\n");
        Files.writeString(dir.resolve("lib.s"), LIB);
        Cli.run("asm", "--rv64", dir.resolve("main.s").toString()).ok();
        assertEquals(64, ElfFile.read(dir.resolve("main.o")).xlen());
        Cli.run("asm", dir.resolve("lib.s").toString()).ok();
        Cli.run("link", dir.resolve("main.o").toString(), dir.resolve("lib.o").toString(), "-o", dir.resolve("x").toString())
                .fails(1, "lib.o is RV32 but").fails(1, "main.o is RV64");
        Files.writeString(dir.resolve("main.s"), MAIN + "    ld a1, 0(sp)\n");
        Cli.run("asm", dir.resolve("main.s").toString()).fails(1, "main.s:7:");
    }

    @Test
    void reportsErrorsOnOneLineEach(@TempDir Path dir) throws Exception {
        Path bad = dir.resolve("bad.s");
        Files.writeString(bad, "  addi a0, a0\n  frob x1\n");
        Cli.Result r = Cli.run("asm", bad.toString()).fails(1, bad + ":1:");
        assertTrue(r.err().contains(bad + ":2:3: error: unknown instruction 'frob'"), r.err());
        assertFalse(Files.exists(dir.resolve("bad.o")));

        Cli.run("asm", dir.resolve("missing.s").toString()).fails(1, "missing.s: no such file");
        Cli.run("asm", dir.toString()).fails(1, "is a directory");
        Files.write(dir.resolve("bin.s"), new byte[]{(byte) 0xC3, 0x28});
        Cli.run("asm", dir.resolve("bin.s").toString()).fails(1, "not UTF-8 text");

        Files.writeString(dir.resolve("main.s"), MAIN);
        Cli.run("asm", dir.resolve("main.s").toString()).ok();
        String obj = dir.resolve("main.o").toString();
        Cli.run("link", obj, "-o", dir.resolve("a.out").toString()).fails(1, "error: undefined symbol helper (referenced by " + obj);
        Cli.run("link", dir.resolve("main.s").toString()).fails(1, "main.s: not an ELF file");
        Files.writeString(dir.resolve("lib.s"), LIB);
        Cli.run("asm", dir.resolve("lib.s").toString()).ok();
        Cli.run("link", dir.resolve("lib.o").toString(), "--entry", "nowhere", "-o", dir.resolve("a.out").toString())
                .fails(1, "error: entry symbol nowhere is not defined");
        Cli.run("link", obj, "--base", "lots").fails(2, "'lots' is not a number");
        Cli.run("link").fails(2, "Missing required parameter");
        Cli.run("asm").fails(2, "silicon asm --help");
    }
}
