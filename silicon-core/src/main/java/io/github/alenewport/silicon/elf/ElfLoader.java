package io.github.alenewport.silicon.elf;

import io.github.alenewport.silicon.elf.ElfFile.ElfSymbol;
import io.github.alenewport.silicon.elf.ElfFile.ProgramHeader;
import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.Ram;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Loads an executable ELF into RAM on a {@link Bus}. */
public final class ElfLoader {
    private ElfLoader() { }

    /** Entry point and the defined function/object/untyped symbols (name to address). */
    public record Program(long entry, Map<String, Long> symbols) { }

    /**
     * Copies every PT_LOAD segment to its physical address and zero-fills the part of its memory
     * size beyond the file size. Each segment must lie entirely within one {@link Ram} mapping.
     */
    public static Program load(ElfFile elf, Bus bus) {
        if (elf.type() != ElfFile.ET_EXEC) throw new ElfException("not an executable (e_type " + elf.type() + ")");
        for (ProgramHeader p : elf.segments()) {
            if (p.type() != ElfFile.PT_LOAD || p.memsz() == 0) continue;
            Bus.Mapping m = bus.find(p.paddr());
            if (m == null || !(m.device() instanceof Ram ram))
                throw new ElfException("segment at 0x" + Long.toHexString(p.paddr()) + " is not in RAM");
            long offset = p.paddr() - m.base();
            if (Long.compareUnsigned(p.memsz(), ram.size() - offset) > 0)
                throw new ElfException("segment at 0x" + Long.toHexString(p.paddr()) + " (" + p.memsz() + " bytes) does not fit in " + ram.name());
            ram.load(offset, elf.contents(p));
            Arrays.fill(ram.data(), (int) (offset + p.filesz()), (int) (offset + p.memsz()), (byte) 0);
        }
        Map<String, Long> symbols = new LinkedHashMap<>();
        for (ElfSymbol s : elf.symbols()) {
            if (s.name().isEmpty() || s.shndx() == ElfFile.SHN_UNDEF || s.type() > ElfFile.STT_FUNC) continue;
            if (s.bind() != ElfFile.STB_LOCAL || !symbols.containsKey(s.name())) symbols.put(s.name(), s.value());
        }
        return new Program(elf.entry(), symbols);
    }
}
