package io.github.alenewport.silicon.elf;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Relocation;
import io.github.alenewport.silicon.asm.Section;
import io.github.alenewport.silicon.asm.Symbol;
import io.github.alenewport.silicon.elf.ElfFile.ElfSymbol;
import io.github.alenewport.silicon.elf.ElfFile.Rela;
import io.github.alenewport.silicon.elf.ElfFile.SectionHeader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Converts ELF relocatable files (from this project's assembler or from clang) to {@link ObjectFile}s. */
public final class ElfObjects {
    private ElfObjects() { }

    private static final int SHT_NOTE = 7, SHT_INIT_ARRAY = 14, SHT_FINI_ARRAY = 15, SHT_PREINIT_ARRAY = 16;

    public static ObjectFile read(Path path) throws IOException {
        return toObject(ElfFile.read(path), path.getFileName().toString());
    }

    /**
     * Keeps the allocated sections (code and data) with their relocations and the symbol table;
     * non-allocated sections such as {@code .comment}, {@code .riscv.attributes} or debug info are
     * dropped along with relocations against them.
     */
    public static ObjectFile toObject(ElfFile elf, String name) {
        if (elf.type() != ElfFile.ET_REL) throw new ElfException(name + ": not a relocatable object (e_type " + elf.type() + ")");
        List<SectionHeader> shs = elf.sections();
        int[] secMap = new int[shs.size()];
        Arrays.fill(secMap, -1);
        List<SectionHeader> kept = new ArrayList<>();
        for (SectionHeader sh : shs) {
            if ((sh.flags() & ElfFile.SHF_ALLOC) == 0) continue;
            if ((sh.flags() & ElfFile.SHF_TLS) != 0) throw new ElfException(name + ": thread-local section " + sh.name() + " is not supported");
            switch (sh.type()) {
                case ElfFile.SHT_PROGBITS, ElfFile.SHT_NOBITS, SHT_NOTE, SHT_INIT_ARRAY, SHT_FINI_ARRAY, SHT_PREINIT_ARRAY -> { }
                default -> throw new ElfException(name + ": allocated section " + sh.name() + " has unsupported type " + sh.type());
            }
            if (sh.type() == ElfFile.SHT_NOBITS && sh.size() > Integer.MAX_VALUE) throw new ElfException(name + ": section " + sh.name() + " is too large");
            secMap[sh.index()] = kept.size();
            kept.add(sh);
        }

        List<ElfSymbol> elfSyms = elf.symbols();
        int[] symMap = new int[elfSyms.size()];
        Arrays.fill(symMap, -1);
        List<Symbol> symbols = new ArrayList<>();
        for (int i = 1; i < elfSyms.size(); i++) {
            ElfSymbol es = elfSyms.get(i);
            if (es.type() == ElfFile.STT_FILE) continue;
            if (es.type() == ElfFile.STT_TLS) throw new ElfException(name + ": thread-local symbol " + es.name() + " is not supported");
            Symbol.Type type = switch (es.type()) {
                case ElfFile.STT_NOTYPE -> Symbol.Type.NOTYPE;
                case ElfFile.STT_OBJECT, 5 -> Symbol.Type.OBJECT;
                case ElfFile.STT_FUNC -> Symbol.Type.FUNC;
                case ElfFile.STT_SECTION -> Symbol.Type.SECTION;
                default -> throw new ElfException(name + ": symbol " + es.name() + " has unsupported type " + es.type());
            };
            Symbol.Binding binding = switch (es.bind()) {
                case ElfFile.STB_LOCAL -> Symbol.Binding.LOCAL;
                case ElfFile.STB_GLOBAL -> Symbol.Binding.GLOBAL;
                case ElfFile.STB_WEAK -> Symbol.Binding.WEAK;
                default -> throw new ElfException(name + ": symbol " + es.name() + " has unsupported binding " + es.bind());
            };
            int section;
            String symName = es.name();
            switch (es.shndx()) {
                case ElfFile.SHN_UNDEF -> section = Symbol.UNDEFINED;
                case ElfFile.SHN_ABS -> section = Symbol.ABSOLUTE;
                case ElfFile.SHN_COMMON -> {
                    section = Symbol.COMMON;
                    if (es.value() < 1 || Long.bitCount(es.value()) != 1) throw new ElfException(name + ": common symbol " + es.name() + " has bad alignment");
                }
                default -> {
                    if (es.shndx() >= ElfFile.SHN_LORESERVE) throw new ElfException(name + ": symbol " + es.name() + " uses unsupported section index " + es.shndx());
                    section = secMap[es.shndx()];
                    if (section < 0) continue; // symbol in a dropped (non-allocated) section
                    if (type == Symbol.Type.SECTION && symName.isEmpty()) symName = shs.get(es.shndx()).name();
                }
            }
            if (binding == Symbol.Binding.LOCAL && section == Symbol.UNDEFINED) throw new ElfException(name + ": undefined local symbol " + es.name());
            symMap[i] = symbols.size();
            symbols.add(new Symbol(symName, section, es.value(), es.size(), binding, type));
        }

        List<List<Relocation>> relocs = new ArrayList<>();
        for (int i = 0; i < kept.size(); i++) relocs.add(new ArrayList<>());
        for (SectionHeader sh : shs) {
            if (sh.type() == ElfFile.SHT_REL) throw new ElfException(name + ": SHT_REL section " + sh.name() + " is not supported (RISC-V uses SHT_RELA)");
            if (sh.type() != ElfFile.SHT_RELA || Integer.compareUnsigned(sh.info(), shs.size()) >= 0 || secMap[sh.info()] < 0) continue;
            SectionHeader target = shs.get(sh.info());
            for (Rela r : elf.relocations(sh)) {
                int sym = r.symbol() == 0 ? -1 : symMap[r.symbol()];
                if (r.symbol() != 0 && sym < 0) throw new ElfException(name + ": relocation in " + target.name() + " refers to a symbol of a dropped section");
                if (Long.compareUnsigned(r.offset(), Math.max(target.size(), 1)) >= 0)
                    throw new ElfException(name + ": relocation offset 0x" + Long.toHexString(r.offset()) + " outside section " + target.name());
                relocs.get(secMap[sh.info()]).add(new Relocation(r.offset(), r.type(), sym, r.addend()));
            }
        }

        List<Section> sections = new ArrayList<>();
        for (int i = 0; i < kept.size(); i++) {
            SectionHeader sh = kept.get(i);
            int flags = (int) (sh.flags() & (ElfFile.SHF_ALLOC | ElfFile.SHF_WRITE | ElfFile.SHF_EXECINSTR));
            boolean nobits = sh.type() == ElfFile.SHT_NOBITS;
            sections.add(new Section(sh.name(), flags, nobits, Math.max(1, sh.addralign()), elf.contents(sh), sh.size(), relocs.get(i), List.of()));
        }
        return new ObjectFile(name, elf.xlen(), elf.flags(), sections, symbols);
    }
}
