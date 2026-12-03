package io.github.alenewport.silicon.asm;

import java.util.List;

/**
 * A section of an {@link ObjectFile}. {@code data} holds the contents ({@code size} bytes) unless the
 * section is NOBITS (such as {@code .bss}), in which case it is empty. Callers must not modify it.
 *
 * @param flags     combination of {@link #ALLOC}, {@link #WRITE} and {@link #EXEC} (ELF SHF_* values)
 * @param alignment power of two, at least 1
 * @param lines     source map (offset to source line), empty when unknown
 */
public record Section(String name, int flags, boolean nobits, long alignment, byte[] data, long size,
                      List<Relocation> relocations, List<LineEntry> lines) {
    public static final int WRITE = 1, ALLOC = 2, EXEC = 4;

    public Section {
        if (alignment < 1 || Long.bitCount(alignment) != 1) throw new IllegalArgumentException("bad alignment " + alignment);
        if (!nobits && data.length != size) throw new IllegalArgumentException("data length differs from size");
        relocations = List.copyOf(relocations);
        lines = List.copyOf(lines);
    }

    public boolean isAlloc() { return (flags & ALLOC) != 0; }
    public boolean isWrite() { return (flags & WRITE) != 0; }
    public boolean isExec() { return (flags & EXEC) != 0; }
}
