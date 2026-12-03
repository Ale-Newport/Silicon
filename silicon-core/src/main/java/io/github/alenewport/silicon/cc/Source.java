package io.github.alenewport.silicon.cc;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** A named SiliconC source text. */
public record Source(String name, String text) {
    public Source {
        if (name == null || text == null) throw new IllegalArgumentException("name and text are required");
    }

    /**
     * Loads a bundled source from the classpath under {@code silicon/cc/}, for example
     * {@code lib/string.sc} or {@code examples/fib.sc}.
     */
    public static Source resource(String path) {
        try (InputStream in = Source.class.getResourceAsStream("/silicon/cc/" + path)) {
            if (in == null) throw new IllegalArgumentException("no bundled SiliconC source " + path);
            return new Source(path, new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
