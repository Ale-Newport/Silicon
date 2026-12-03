package io.github.alenewport.silicon.elf;

import java.util.List;

/** Linking failed; the message lists every problem found (up to a limit), one per line. */
public final class LinkException extends RuntimeException {
    private final List<String> problems;

    public LinkException(List<String> problems) {
        super(String.join("\n", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() { return problems; }
}
