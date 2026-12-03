package io.github.alenewport.silicon.cli;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BootCommandTest {
    @TempDir
    Path dir;

    @Test
    void bootsRunsShellCommandsAndPowersOffWithTheExitCode() {
        Cli.Result r = Cli.runWithInput("ls\nhello there\nexit 3\n", "boot");
        assertEquals(3, r.code(), r.err());
        assertTrue(r.out().contains("SiliconOS kernel"), r.out());
        assertTrue(r.out().contains("readme.txt"), r.out());
        assertTrue(r.out().contains("argv[1] = there"), r.out());
    }

    @Test
    void savedDiskKeepsFilesTheGuestWrote() throws Exception {
        Path disk = dir.resolve("disk.img");
        Cli.run("boot", "--write-disk", disk.toString()).ok();
        assertEquals(3, Cli.runWithInput("echo persisted > note.txt\nexit 3\n", "boot", "--disk", disk.toString(), "--save-disk", disk.toString()).code());
        Cli.Result r = Cli.runWithInput("cat note.txt\nexit 0\n", "boot", "--disk", disk.toString());
        assertTrue(r.ok().contains("persisted"), r.out());
    }

    @Test
    void stopsWhenInputEndsAndTheGuestFallsSilent() {
        assertTrue(Cli.runWithInput("", "boot", "--idle-cycles", "20000000").ok().contains("$ "));
    }

    @Test
    void rejectsBadDisksAndBudgets() throws Exception {
        Path junk = Files.writeString(dir.resolve("junk.img"), "not a disk");
        Cli.run("boot", "--disk", junk.toString()).fails(1, "not a usable disk image");
        Cli.run("boot", "--max-cycles", "1000").fails(124, "cycle budget");
    }
}
