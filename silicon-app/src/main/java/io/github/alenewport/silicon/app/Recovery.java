package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Crash recovery. While a document has unsaved changes it is autosaved to
 * {@code recovery-<pid>.silicon} in the data directory; a clean exit or a save deletes the file.
 * Unsaved code tabs outside the project go beside it, as the sources of {@code recovery-<pid>.code}.
 * A recovery file whose process is no longer running (or whose pid now belongs to a process started
 * after the file was written) is therefore left over from an unclean exit.
 * Per-process files keep several running instances from overwriting each other; a leftover file that
 * carries this process's pid is renamed aside before it is offered, so this process's autosaves never
 * overwrite it.
 */
final class Recovery {
    /** Recoverable work left by a process that is gone. */
    record Candidate(Path file, Path original, FileTime saved) {
        Project load() throws IOException { return ProjectIO.load(file); }

        /** The unsaved code tabs that were open outside the project (name, language and text). */
        List<Project.Source> code() throws IOException {
            Path f = codeFile(file);
            return Files.exists(f) ? ProjectIO.fromJson(Files.readString(f, StandardCharsets.UTF_8)).sources() : List.of();
        }

        /** True when the original file was saved after this autosave, so restoring over it would lose work. */
        boolean originalIsNewer() throws IOException {
            return original != null && Files.exists(original) && Files.getLastModifiedTime(original).compareTo(saved) > 0;
        }

        void discard() throws IOException {
            Files.deleteIfExists(file);
            Files.deleteIfExists(originFile(file));
            Files.deleteIfExists(codeFile(file));
        }
    }

    private final Path dir;
    private final long pid;

    Recovery(Path dir, long pid) {
        this.dir = dir;
        this.pid = pid;
    }

    Recovery(Path dir) { this(dir, ProcessHandle.current().pid()); }

    Path file() { return dir.resolve("recovery-" + pid + ".silicon"); }

    private static Path originFile(Path recoveryFile) { return sibling(recoveryFile, ".origin"); }

    private static Path codeFile(Path recoveryFile) { return sibling(recoveryFile, ".code"); }

    private static Path sibling(Path recoveryFile, String ext) {
        String n = recoveryFile.getFileName().toString();
        return recoveryFile.resolveSibling(n.substring(0, n.length() - ".silicon".length()) + ext);
    }

    /**
     * Atomically writes the autosave copy, remembers where the document lives (if saved before)
     * and keeps the unsaved code tabs outside the project.
     */
    void write(String json, Path original, List<Project.Source> code) throws IOException {
        Files.createDirectories(dir);
        writeAtomic(file(), json);
        Path origin = originFile(file());
        if (original == null) Files.deleteIfExists(origin);
        else writeAtomic(origin, original.toAbsolutePath().toString());
        if (code.isEmpty()) Files.deleteIfExists(codeFile(file()));
        else {
            Project p = new Project("unsaved code");
            p.sources().addAll(code);
            writeAtomic(codeFile(file()), ProjectIO.toJson(p));
        }
    }

    private void writeAtomic(Path target, String text) throws IOException {
        Path tmp = Files.createTempFile(dir, ".recovery-", ".tmp");
        try {
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Removes this process's autosave (after a save, or on a clean exit). */
    void clear() throws IOException {
        Files.deleteIfExists(file());
        Files.deleteIfExists(originFile(file()));
        Files.deleteIfExists(codeFile(file()));
    }

    /**
     * True when no running process wrote a file last modified at {@code saved}: either no process has
     * that pid, or the one that has it (possibly this one, after a reboot) started later.
     */
    static boolean isOrphan(long owner, FileTime saved) {
        Optional<ProcessHandle> h = ProcessHandle.of(owner).filter(ProcessHandle::isAlive);
        return h.isEmpty() || h.get().info().startInstant().map(start -> start.isAfter(saved.toInstant())).orElse(false);
    }

    private static Path setAside(Path f, FileTime saved) throws IOException {
        String base = f.getFileName().toString().replace(".silicon", "-" + saved.toMillis());
        Path moved = f.resolveSibling(base + ".silicon");
        if (Files.exists(originFile(f))) Files.move(originFile(f), f.resolveSibling(base + ".origin"), StandardCopyOption.REPLACE_EXISTING);
        if (Files.exists(codeFile(f))) Files.move(codeFile(f), f.resolveSibling(base + ".code"), StandardCopyOption.REPLACE_EXISTING);
        return Files.move(f, moved, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Autosaves left behind by processes that are no longer running, newest first. */
    List<Candidate> orphans() throws IOException {
        List<Candidate> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "recovery-*.silicon")) {
            for (Path f : ds) {
                String n = f.getFileName().toString();
                String id = n.substring("recovery-".length(), n.length() - ".silicon".length());
                long owner;
                try {
                    owner = Long.parseLong(id.contains("-") ? id.substring(0, id.indexOf('-')) : id);
                } catch (NumberFormatException e) {
                    continue;
                }
                FileTime saved = Files.getLastModifiedTime(f);
                if (!isOrphan(owner, saved)) continue;
                if (f.equals(file())) f = setAside(f, saved);   // left by an earlier process with our pid: our autosaves must not overwrite it
                Path origin = originFile(f);
                Path original = Files.exists(origin) ? Path.of(Files.readString(origin, StandardCharsets.UTF_8).trim()) : null;
                out.add(new Candidate(f, original, saved));
            }
        }
        out.sort(Comparator.comparing(Candidate::saved).reversed());
        return out;
    }
}
