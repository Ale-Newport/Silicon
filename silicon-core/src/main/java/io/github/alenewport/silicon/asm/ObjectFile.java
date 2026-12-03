package io.github.alenewport.silicon.asm;

import java.util.List;

/**
 * A relocatable object: the output of the assembler and the input of the linker. It mirrors an ELF
 * relocatable file without its encoding: sections reference symbols by index and symbols reference
 * sections by index, so the model is acyclic and immutable once built.
 *
 * @param name  where the object came from (source or file name), used in diagnostics
 * @param xlen  32 or 64
 * @param flags ELF {@code e_flags} (float ABI and RVC bits for RISC-V)
 */
public record ObjectFile(String name, int xlen, int flags, List<Section> sections, List<Symbol> symbols) {
    public ObjectFile {
        if (xlen != 32 && xlen != 64) throw new IllegalArgumentException("xlen must be 32 or 64");
        sections = List.copyOf(sections);
        symbols = List.copyOf(symbols);
    }

    /** Returns the symbol with this name, preferring a global definition, or null. */
    public Symbol symbol(String name) {
        Symbol found = null;
        for (Symbol s : symbols)
            if (s.name().equals(name) && (found == null || s.binding() != Symbol.Binding.LOCAL)) found = s;
        return found;
    }

    public Section section(String name) {
        for (Section s : sections) if (s.name().equals(name)) return s;
        return null;
    }
}
