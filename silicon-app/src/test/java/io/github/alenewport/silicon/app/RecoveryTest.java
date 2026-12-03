package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecoveryTest {
    /** A pid that cannot belong to a running process. */
    private static final long DEAD_PID = Long.MAX_VALUE - 7;

    @Test
    void autosaveOfADeadProcessIsOfferedAndCanBeDiscarded(@TempDir Path dir) throws Exception {
        Document doc = Document.blank();
        new Recovery(dir, DEAD_PID).write(doc.json(), dir.resolve("work.silicon"), List.of());

        Recovery mine = new Recovery(dir);
        List<Recovery.Candidate> found = mine.orphans();
        assertEquals(1, found.size());
        assertEquals(dir.resolve("work.silicon").toAbsolutePath(), found.getFirst().original());
        assertEquals(doc.json(), ProjectIO.toJson(found.getFirst().load()));
        found.getFirst().discard();
        assertTrue(mine.orphans().isEmpty());
    }

    @Test
    void ownAndLiveAutosavesAreNotOrphans(@TempDir Path dir) throws Exception {
        Recovery mine = new Recovery(dir);
        mine.write(Document.blank().json(), null, List.of());
        assertTrue(Files.exists(mine.file()));
        assertTrue(mine.orphans().isEmpty(), "this process is alive");
        mine.clear();
        assertFalse(Files.exists(mine.file()));
    }

    @Test
    void autosaveOlderThanTheProcessWithItsPidIsAnOrphan(@TempDir Path dir) throws Exception {
        Recovery mine = new Recovery(dir);
        mine.write(Document.blank().json(), null, List.of());
        java.time.Instant started = ProcessHandle.current().info().startInstant().orElseThrow();
        Files.setLastModifiedTime(mine.file(), FileTime.from(started.minusSeconds(3600)));
        assertTrue(Recovery.isOrphan(ProcessHandle.current().pid(), Files.getLastModifiedTime(mine.file())));
        Recovery.Candidate old = mine.orphans().getFirst();   // a reused pid (here our own) does not hide older work
        assertNotEquals(mine.file(), old.file(), "set aside so this process's autosaves cannot overwrite it");
        mine.write(Document.blank().json(), null, List.of());
        assertTrue(Files.exists(old.file()));
        assertEquals(List.of(old.file()), mine.orphans().stream().map(Recovery.Candidate::file).toList(), "still offered after a new autosave");
    }

    @Test
    void originalSavedAfterTheAutosaveIsDetected(@TempDir Path dir) throws Exception {
        Path work = dir.resolve("work.silicon");
        Files.writeString(work, Document.blank().json());
        new Recovery(dir, DEAD_PID).write(Document.blank().json(), work, List.of());
        Recovery.Candidate c = new Recovery(dir).orphans().getFirst();
        Files.setLastModifiedTime(work, FileTime.fromMillis(c.saved().toMillis() - 60_000));
        assertFalse(c.originalIsNewer());
        Files.setLastModifiedTime(work, FileTime.fromMillis(c.saved().toMillis() + 60_000));
        assertTrue(c.originalIsNewer());
    }

    @Test
    void unsavedCodeTabsAreKeptBesideTheAutosave(@TempDir Path dir) throws Exception {
        var code = List.of(new Project.Source("sum.sc", "siliconc", "int main() { return 1; }\n"));
        new Recovery(dir, DEAD_PID).write(Document.blank().json(), null, code);
        Recovery.Candidate c = new Recovery(dir).orphans().getFirst();
        assertEquals(code, c.code());
        c.discard();
        try (var left = Files.list(dir)) {
            assertEquals(List.of(), left.toList(), "discarding removes the code too");
        }
        Recovery mine = new Recovery(dir);
        mine.write(Document.blank().json(), null, code);
        mine.write(Document.blank().json(), null, List.of());
        assertEquals(List.of(), new Recovery.Candidate(mine.file(), null, null).code(), "a later autosave without code drops it");
        mine.write(Document.blank().json(), null, code);
        Files.setLastModifiedTime(mine.file(), FileTime.fromMillis(0));
        assertEquals(code, mine.orphans().getFirst().code(), "set aside together with its project");
    }

    @Test
    void untitledAutosaveHasNoOriginalPath(@TempDir Path dir) throws Exception {
        new Recovery(dir, DEAD_PID).write(Document.blank().json(), null, List.of());
        assertNull(new Recovery(dir).orphans().getFirst().original());
    }

    @Test
    void recentFilesAreMostRecentFirstAndBounded(@TempDir Path dir) {
        Settings s = Settings.isolated(dir);
        try {
            for (int i = 0; i < Settings.MAX_RECENT + 3; i++) s.addRecent(dir.resolve("f" + i + ".silicon"));
            s.addRecent(dir.resolve("f5.silicon"));
            List<Path> r = s.recentFiles();
            assertEquals(Settings.MAX_RECENT, r.size());
            assertEquals(dir.resolve("f5.silicon").toAbsolutePath(), r.getFirst());
            assertEquals(1, r.stream().filter(p -> p.getFileName().toString().equals("f5.silicon")).count());
            assertTrue(s.existingRecentFiles().isEmpty(), "none of them exist on disk");
        } finally {
            s.discard();
        }
    }
}
