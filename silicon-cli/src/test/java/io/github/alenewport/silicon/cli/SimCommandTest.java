package io.github.alenewport.silicon.cli;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import io.github.alenewport.silicon.schematic.Schematic;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SimCommandTest {
    record Result(int code, String out, String err) { }

    static Result run(String... args) {
        PrintStream oldOut = System.out, oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int code = SiliconCli.commandLine().execute(args);
            return new Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
    }

    @Test
    void simulatesAndGateFromProjectFileAndWritesVcd(@TempDir Path dir) throws Exception {
        Project p = new Project("and");
        Schematic s = p.addCircuit(new Schematic("main"));
        s.add(new Part("a", "SWITCH", new Point(0, 0)).set("label", "a"));   // out (3,1)
        s.add(new Part("b", "SWITCH", new Point(0, 2)).set("label", "b"));   // out (3,3)
        s.add(new Part("g", "AND", new Point(5, 1)));                         // in (5,1),(5,3) out (9,2)
        s.add(new Part("y", "LED", new Point(9, 1)).set("label", "y"));      // in (9,2)
        s.wire(3, 1, 5, 1).wire(3, 3, 5, 3);
        Path file = dir.resolve("and.silicon");
        ProjectIO.save(p, file);

        Result r = run("sim", file.toString(), "--set", "a=1", "--set", "b=0x1", "--time", "10", "--vcd", dir.resolve("w.vcd").toString());
        assertEquals(0, r.code, r.err);
        assertTrue(r.out.matches("(?s).*y \\(y\\)\\s+1\\b.*"), r.out);
        assertTrue(Files.readString(dir.resolve("w.vcd")).contains("$enddefinitions"));

        Result r2 = run("sim", file.toString(), "--set", "a=1", "--time", "10");
        assertTrue(r2.out.matches("(?s).*y \\(y\\)\\s+0\\b.*"), r2.out);

        assertEquals(2, run("sim", file.toString(), "--set", "nope=1").code);
        assertEquals(2, run("sim", file.toString(), "--set", "a=xyz").code, "malformed number");
    }

    @Test
    void reportsMalformedProjectsWithoutStackTraces(@TempDir Path dir) throws Exception {
        Path bad = dir.resolve("bad.silicon");
        Files.writeString(bad, "{ not json");
        Result r = run("sim", bad.toString());
        assertNotEquals(0, r.code);
        assertTrue(r.err.contains("malformed JSON"), r.err);
        assertFalse(r.err.contains("\tat "), "no stack trace: " + r.err);
    }
}
