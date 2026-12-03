package io.github.alenewport.silicon.cli;

import static org.junit.jupiter.api.Assertions.*;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DisasmCommandTest {
    @Test
    void listsExecutablesObjectsAndRawBinaries(@TempDir Path dir) throws Exception {
        Path src = dir.resolve("hello.s");
        Files.writeString(src, Cli.helloAsm("hi\\n", 0));
        Cli.run("asm", src.toString()).ok();
        Path exe = dir.resolve("hello");
        Cli.run("link", dir.resolve("hello.o").toString(), "-o", exe.toString()).ok();

        String listing = Cli.run("disasm", exe.toString()).ok();
        assertTrue(listing.startsWith("Disassembly of section .text:\n_start:\n80000000: 00000517  auipc a0, 0x0\n"), listing);
        assertTrue(listing.contains("80000010: 00030863  beqz t1, 16\n"), listing);
        assertTrue(listing.contains("80000030: 0000006f  j 0\n"), listing);

        String object = Cli.run("disasm", dir.resolve("hello.o").toString()).ok();
        assertTrue(object.contains("_start:\n       0: 00000517  auipc a0, 0x0\n"), object);

        Path raw = dir.resolve("code.bin");
        Files.write(raw, new byte[]{0x13, 0x05, 0x10, 0x00, 0x67, (byte) 0x80, 0x00, 0x00, 0x01});
        Cli.Result r = Cli.run("disasm", raw.toString(), "--base", "0x1000");
        assertEquals("    1000: 00100513  li a0, 1\n    1004: 00008067  ret\n", r.ok());
        assertTrue(r.err().contains("1 trailing byte(s) not shown"), r.err());

        Files.write(raw, new byte[]{0x1b, 0x05, 0x15, 0x00});
        assertTrue(Cli.run("disasm", raw.toString()).ok().contains(".word 0x0015051b"));
        assertTrue(Cli.run("disasm", "--rv64", raw.toString()).ok().contains("addiw a0, a0, 1"));
    }

    @Test
    void labelsEachCodeSectionWithItsOwnSymbols(@TempDir Path dir) throws Exception {
        Path src = dir.resolve("two.s");
        Files.writeString(src, ".text\nfirst: nop\n.section .text.b, \"ax\"\nsecond: ret\n");
        Cli.run("asm", src.toString()).ok();
        String listing = Cli.run("disasm", dir.resolve("two.o").toString()).ok();
        assertTrue(listing.contains("section .text:\nfirst:\n"), listing);
        assertTrue(listing.contains("section .text.b:\nsecond:\n"), listing);
    }

    @Test
    void reportsBadInput(@TempDir Path dir) throws Exception {
        Cli.run("disasm", dir.resolve("nothing").toString()).fails(1, "nothing: no such file");
        Path bad = dir.resolve("bad.elf");
        Files.write(bad, new byte[]{0x7F, 'E', 'L', 'F', 1, 1, 1});
        Cli.run("disasm", bad.toString()).fails(1, "bad.elf: ");
        Cli.run("disasm", bad.toString(), "--base", "0xZZ").fails(2, "'0xZZ' is not a number");

        Path huge = dir.resolve("huge.bin");
        try (RandomAccessFile f = new RandomAccessFile(huge.toFile(), "rw")) {
            f.setLength(Toolchain.MAX_INPUT + 1);
        }
        Cli.run("disasm", huge.toString()).fails(1, "huge.bin: larger than 64 MiB");
    }
}
