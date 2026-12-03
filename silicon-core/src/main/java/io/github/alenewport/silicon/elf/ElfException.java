package io.github.alenewport.silicon.elf;

/** A malformed, unsupported or out-of-bounds ELF file. */
public final class ElfException extends RuntimeException {
    public ElfException(String message) { super(message); }
}
