package io.github.alenewport.silicon.os;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.dev.Keyboard;
import io.github.alenewport.silicon.elf.ElfFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Boots the real SiliconOS disk and drives the shell through the UART and the keyboard. */
class SiliconOsTest {
    @Test
    void diskHoldsKernelProgramsAndFiles() {
        byte[] disk = SiliconOs.buildDisk();
        assertEquals(SiliconOs.DISK_SECTORS * 512, disk.length);
        assertArrayEquals(SiliconOs.kernel(), SfsImage.kernel(disk));
        Map<String, byte[]> files = SfsImage.read(disk);
        for (String p : SiliconOs.PROGRAMS) {
            ElfFile elf = ElfFile.parse(files.get(p));
            assertEquals(ElfFile.ET_EXEC, elf.type(), p);
            assertEquals(SiliconOs.USER_BASE, elf.entry(), p + ": _start comes first");
        }
        assertTrue(new String(files.get("readme.txt"), StandardCharsets.UTF_8).startsWith("Welcome to SiliconOS."));
        assertTrue(SfsImage.list(disk).stream().allMatch(f -> SiliconOs.PROGRAMS.contains(f.name()) == (f.flags() == SfsImage.FLAG_EXEC)));
    }

    @Test
    void buildIsDeterministic() {
        assertArrayEquals(SiliconOs.program("shell"), SiliconOs.program("shell"));
        assertArrayEquals(SiliconOs.buildDisk(), SiliconOs.buildDisk());
    }

    @Test
    void bootsToTheShellPrompt() {
        Guest g = Guest.booted();
        String log = g.output();
        assertTrue(log.startsWith("SiliconOS firmware\nfirmware: RAM 64 MiB"), log);
        assertTrue(log.contains("SiliconOS kernel (hart 0)\nmem: 65536 KiB RAM"), log);
        assertTrue(log.contains("framebuffer 320x240"), log);
        assertTrue(log.endsWith("SiliconOS shell. Type 'help' for commands.\n$ "), log);
        assertTrue(g.steps <= Guest.BOOT_BUDGET);
        // The kernel cleared the screen while booting.
        assertEquals(0xFF202040, g.computer.framebuffer().frame()[0]);
    }

    @Test
    void listsAndPrintsFilesFromTheDisk() {
        Guest g = Guest.booted();
        String ls = g.command("ls");
        assertTrue(ls.matches("(?s)shell +\\d+  \\*\nhello +\\d+  \\*\n.*readme\\.txt +295\n\\d+ files, \\d+ bytes\n"), ls);
        assertEquals(new String(SfsImage.read(SiliconOs.buildDisk()).get("readme.txt"), StandardCharsets.UTF_8), g.command("cat readme.txt"));
        assertEquals("cat: nothing: no such file\n", g.command("cat nothing"));
        assertTrue(g.command("help").contains("built-ins: help ls cat echo ps rm clear exit"));
    }

    @Test
    void runsProgramsByNameWithArgumentsAndWaits() {
        Guest g = Guest.booted();
        assertEquals("Hello from SiliconOS user space! (pid 2)\nargv[1] = one\nargv[2] = two\n", g.command("hello one   two"));
        assertEquals("Hello from SiliconOS user space! (pid 3)\n", g.command("hello"));
        assertEquals("sh: nope: no such file\n", g.command("nope"));
        assertEquals("sh: readme.txt: not an executable\n", g.command("readme.txt"));
        String ps = g.command("ps");
        assertEquals("  PID  PPID STATE     PAGES NAME\n    1     0 running      20 shell\n", ps);
    }

    @Test
    void lineEditingHandlesBackspace() {
        Guest g = Guest.booted();
        g.type("hellx\b\u007flo\n");
        String echo = g.until(Guest.PROMPT, 3_000_000);
        assertTrue(echo.startsWith("hellx\b \b\b \blo\nHello from SiliconOS"), echo);
    }

    @Test
    void echoWritesFilesThatReachTheDisk() {
        Guest g = Guest.booted();
        assertEquals("", g.command("echo first line > note.txt"));
        assertEquals("", g.command("echo second >> note.txt"));
        assertEquals("first line\nsecond\n", g.command("cat note.txt"));
        assertTrue(g.command("ls").matches("(?s).*\nnote\\.txt +18\n.*"));
        byte[] disk = g.computer.disk().disk().bytes();
        assertEquals("first line\nsecond\n", new String(SfsImage.read(disk).get("note.txt"), StandardCharsets.UTF_8));
        // Truncating moves it to the end of the disk; appending within its last sector still works
        // after another file was created behind it (growing past the sector does not: see errtest).
        assertEquals("", g.command("echo short > note.txt"));
        assertEquals("", g.command("echo other > other.txt"));
        assertEquals("", g.command("echo more >> note.txt"));
        assertEquals("short\nmore\n", g.command("cat note.txt"));
        assertEquals("", g.command("rm note.txt"));
        assertEquals("rm: note.txt: no such file\n", g.command("rm note.txt"));
        assertFalse(SfsImage.read(g.computer.disk().disk().bytes()).containsKey("note.txt"));
        assertEquals("other\n", new String(SfsImage.read(g.computer.disk().disk().bytes()).get("other.txt"), StandardCharsets.UTF_8));
    }

    @Test
    void keyboardTypesIntoTheConsole() {
        Guest g = Guest.booted();
        Keyboard kb = g.computer.keyboard();
        kb.press(Keyboard.SHIFT);
        kb.press('h');
        kb.release(Keyboard.SHIFT);
        kb.release('h');
        for (char ch : "ello x".toCharArray()) kb.press(ch);
        kb.press(Keyboard.BACKSPACE);
        kb.press('k');
        kb.press(Keyboard.ENTER);
        String out = g.until(Guest.PROMPT, 3_000_000);
        assertTrue(out.startsWith("Hello x\b \bk\nsh: Hello: no such file\n"), out);
    }

    @Test
    void exitPowersTheMachineOff() {
        Guest g = Guest.booted();
        g.type("exit 7\n");
        g.until("powering off\n", 1_000_000);
        assertEquals(RiscvMachine.StopReason.HALTED, g.run(100_000));
        assertEquals(7, g.computer.machine().exitCode());
        assertTrue(g.output().endsWith("bye\n[kernel] init exited with status 7, powering off\n"));
    }

    @Test
    void programsAreCompiledFromTheBundledSources() {
        assertThrows(IllegalStateException.class, () -> SiliconOs.program("no-such-program"));
        assertTrue(Arrays.equals(SiliconOs.firmware(), SiliconOs.firmware()));
    }
}
