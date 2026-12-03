package io.github.alenewport.silicon.cli;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.elf.ElfFile;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CcCommandTest {
    @Test
    void compilesToAssembly(@TempDir Path dir) throws Exception {
        Path src = dir.resolve("hello.sc");
        Files.writeString(src, Cli.HELLO_SC);
        Cli.run("cc", "-S", src.toString()).ok();
        String o1 = Files.readString(dir.resolve("hello.s"));
        assertTrue(o1.contains("_start:\n") && o1.contains("\nmain:\n") && o1.contains("\nfmt_printf:\n"), o1);

        String o0 = Cli.run("cc", "-S", "-O0", src.toString(), "-o", "-").ok();
        assertTrue(o0.contains("\nsquare:\n"), o0);
        assertNotEquals(o1, o0, "-O0 and -O1 differ");

        Path plain = dir.resolve("plain.s");
        Files.writeString(dir.resolve("plain.sc"), "int main() { return 3; }");
        Cli.run("cc", "-S", "--nostdlib", dir.resolve("plain.sc").toString(), "-o", plain.toString()).ok();
        assertFalse(Files.readString(plain).contains("fmt_printf"));
    }

    @Test
    void buildsARunnableExecutableFromSeveralFiles(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("main.sc"), "int main() { fmt_printf(putchar, \"%s=%d\\n\", NAME, twice(21)); return csr_read_misa() != 0 ? 5 : 1; }");
        Files.writeString(dir.resolve("util.sc"), "const char* NAME = \"answer\";\nint twice(int x) { return 2 * x; }");
        Path exe = dir.resolve("answer.elf");
        Cli.run("cc", dir.resolve("main.sc").toString(), dir.resolve("util.sc").toString(), "-O0", "-o", exe.toString()).ok();
        ElfFile elf = ElfFile.read(exe);
        assertEquals(ElfFile.ET_EXEC, elf.type());
        assertEquals(0x8000_0000L, elf.entry());

        Cli.Result r = Cli.run("run", exe.toString());
        assertEquals(5, r.code(), r.err());
        assertEquals("answer=42\n", r.out());
    }

    @Test
    void reportsCompileErrorsAndBadOptions(@TempDir Path dir) throws Exception {
        Path src = dir.resolve("bad.sc");
        Files.writeString(src, "int main() {\n  return missing + 1;\n}\nint f() { int unused; return 0; }\n");
        Cli.Result r = Cli.run("cc", src.toString(), "-o", dir.resolve("bad.elf").toString()).fails(1, src + ":2:10: error: undeclared identifier 'missing'");
        assertTrue(r.err().contains(src + ":4:15: warning:"), r.err());
        assertFalse(Files.exists(dir.resolve("bad.elf")));

        Files.writeString(src, Cli.HELLO_SC);
        Cli.run("cc", "--nostdlib", src.toString(), "-S", "-o", "-").fails(1, "undeclared identifier 'puts'");
        Cli.run("cc", "-O2", src.toString()).fails(2, "unsupported optimization level -O2");
        Cli.run("cc", dir.resolve("none.sc").toString()).fails(1, "none.sc: no such file");
        Cli.run("cc").fails(2, "silicon cc --help");
    }
}
