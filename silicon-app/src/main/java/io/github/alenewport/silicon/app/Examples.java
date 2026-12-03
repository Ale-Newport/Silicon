package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The gallery: example projects bundled as resources and listed in {@code examples/index.txt},
 * and example programs listed in {@code examples/code.txt}.
 */
final class Examples {
    record Example(String file, String title, String description) {
        Project load() throws IOException { return ProjectIO.fromJson(read(file)); }
    }

    /** A bundled source file for the code workspace, listed in {@code examples/code.txt}. */
    record CodeExample(String file, String title, String description) {
        String text() throws IOException { return read(file); }
    }

    private Examples() { }

    static List<CodeExample> code() {
        List<CodeExample> out = new ArrayList<>();
        try {
            for (String line : read("code.txt").split("\n")) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] f = line.split("\\|", 3);
                if (f.length != 3) throw new IOException("bad line in code.txt: " + line);
                out.add(new CodeExample(f[0].strip(), f[1].strip(), f[2].strip()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("bundled code examples are missing", e);
        }
        return out;
    }

    static List<Example> all() {
        List<Example> out = new ArrayList<>();
        try {
            for (String line : read("index.txt").split("\n")) {
                String file = line.strip();
                if (file.isEmpty() || file.startsWith("#")) continue;
                Project p = ProjectIO.fromJson(read(file));
                out.add(new Example(file, p.name(), p.circuit(p.mainCircuit()).description()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("bundled examples are missing", e);
        }
        return out;
    }

    private static String read(String name) throws IOException {
        try (InputStream in = Examples.class.getResourceAsStream("examples/" + name)) {
            if (in == null) throw new IOException("no bundled example " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
