package io.github.alenewport.silicon.schematic;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectIOTest {
    @Test
    void roundTripsAndSavesAtomicallyWithBackup(@TempDir Path dir) throws Exception {
        Project p = new Project("demo");
        p.addCircuit(ElaboratorTest.halfAdder("ha", false));
        p.circuit("ha").part("x").rotate(Rotation.R90).mirror(true);
        p.circuit("ha").notes().add(new Schematic.Note(new Point(1, 2), "hello \"world\""));
        p.sources().add(new Project.Source("main.s", "riscv-asm", "li a0, 1\n"));
        String json = ProjectIO.toJson(p);
        Project q = ProjectIO.fromJson(json);
        assertEquals(json, ProjectIO.toJson(q));
        Path f = dir.resolve("demo.silicon");
        ProjectIO.save(p, f);
        ProjectIO.save(q, f);
        assertTrue(Files.exists(dir.resolve("demo.silicon.bak")));
        assertEquals(json, ProjectIO.toJson(ProjectIO.load(f)));
        try (var s = Files.list(dir)) {
            assertEquals(2, s.count(), "no temp files left behind");
        }
    }

    @Test
    void rejectsMalformedFilesWithClearMessages() {
        assertMessage("{", "malformed JSON");
        assertMessage("[]", "must be a JSON object");
        assertMessage("{\"format\":\"x\",\"version\":1}", "not a Silicon project");
        assertMessage("{\"format\":\"silicon-project\",\"version\":99,\"name\":\"a\",\"circuits\":[]}", "unsupported project version 99");
        assertMessage("{\"format\":\"silicon-project\",\"version\":1,\"name\":\"a\",\"circuits\":[{\"name\":\"m\",\"parts\":[],\"wires\":[[0,0,1,1]]}]}", "horizontal or vertical");
        assertMessage("{\"format\":\"silicon-project\",\"version\":1,\"name\":\"a\",\"circuits\":[{\"name\":\"m\",\"parts\":[{\"id\":\"a\",\"type\":\"AND\",\"x\":1.5,\"y\":0}],\"wires\":[]}]}", "integer");
    }

    @Test
    void loadsManyPartsQuicklyAndStillRejectsDuplicateIds() {
        StringBuilder json = new StringBuilder("{\"format\":\"silicon-project\",\"version\":1,\"name\":\"x\",\"circuits\":[{\"name\":\"m\",\"parts\":[");
        for (int i = 0; i < 100_000; i++) json.append(i == 0 ? "" : ",").append("{\"id\":\"g").append(i).append("\",\"type\":\"AND\",\"x\":0,\"y\":0}");
        json.append("],\"wires\":[]}]}");
        Project p = assertTimeoutPreemptively(java.time.Duration.ofSeconds(20), () -> ProjectIO.fromJson(json.toString()));
        assertEquals(100_000, p.circuit("m").parts().size());
        assertMessage(json.toString().replace("\"g1\"", "\"g2\""), "duplicate part id g2");
    }

    private static void assertMessage(String json, String fragment) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ProjectIO.fromJson(json));
        assertTrue(e.getMessage().contains(fragment), e.getMessage());
    }

    @Property(tries = 300)
    void arbitraryInputNeverCrashesWithUnexpectedExceptions(@ForAll String junk) {
        try {
            ProjectIO.fromJson(junk);
        } catch (IllegalArgumentException expected) {
            // fine: rejected with a message
        }
    }
}
