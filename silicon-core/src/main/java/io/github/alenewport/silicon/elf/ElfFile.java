package io.github.alenewport.silicon.elf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reader for little-endian ELF32/ELF64 RISC-V files (relocatable objects and executables). Every
 * offset, size, count and string index is validated against the file before use, so a malformed
 * file raises {@link ElfException} instead of reading out of bounds or allocating without limit.
 */
public final class ElfFile {
    public static final int ET_REL = 1, ET_EXEC = 2, EM_RISCV = 243;
    public static final int SHT_NULL = 0, SHT_PROGBITS = 1, SHT_SYMTAB = 2, SHT_STRTAB = 3, SHT_RELA = 4, SHT_NOBITS = 8,
            SHT_REL = 9, SHT_GROUP = 17, SHT_SYMTAB_SHNDX = 18;
    public static final int SHF_WRITE = 1, SHF_ALLOC = 2, SHF_EXECINSTR = 4, SHF_TLS = 0x400;
    public static final int PT_LOAD = 1, PF_X = 1, PF_W = 2, PF_R = 4;
    public static final int SHN_UNDEF = 0, SHN_LORESERVE = 0xFF00, SHN_ABS = 0xFFF1, SHN_COMMON = 0xFFF2, SHN_XINDEX = 0xFFFF;
    public static final int STB_LOCAL = 0, STB_GLOBAL = 1, STB_WEAK = 2;
    public static final int STT_NOTYPE = 0, STT_OBJECT = 1, STT_FUNC = 2, STT_SECTION = 3, STT_FILE = 4, STT_TLS = 6;
    /** Largest file {@link #read} accepts. */
    public static final long MAX_FILE_SIZE = 256L << 20;

    public record ProgramHeader(int type, int flags, long offset, long vaddr, long paddr, long filesz, long memsz, long align) { }

    public record SectionHeader(int index, String name, int type, long flags, long addr, long offset, long size,
                                int link, int info, long addralign, long entsize) { }

    public record ElfSymbol(String name, long value, long size, int bind, int type, int other, int shndx) { }

    public record Rela(long offset, int type, int symbol, long addend) { }

    private final byte[] data;
    private final boolean is64;
    private final int type, machine, flags;
    private final long entry;
    private final List<ProgramHeader> segments = new ArrayList<>();
    private final List<SectionHeader> sections = new ArrayList<>();

    private ElfFile(byte[] data) {
        this.data = data;
        if (data.length < 16 || data[0] != 0x7F || data[1] != 'E' || data[2] != 'L' || data[3] != 'F') throw new ElfException("not an ELF file");
        if (data[4] != 1 && data[4] != 2) throw new ElfException("bad ELF class " + data[4]);
        if (data[5] != 1) throw new ElfException("only little-endian ELF is supported");
        if (data[6] != 1) throw new ElfException("bad ELF version " + data[6]);
        is64 = data[4] == 2;
        int ehsize = is64 ? 64 : 52;
        if (data.length < ehsize) throw new ElfException("truncated ELF header");
        type = u16(16);
        machine = u16(18);
        if (machine != EM_RISCV) throw new ElfException("not a RISC-V file (e_machine " + machine + ")");
        if (u32(20) != 1) throw new ElfException("bad e_version");
        entry = word(24);
        long phoff = off(is64 ? 32 : 28), shoff = off(is64 ? 40 : 32);
        flags = (int) u32(is64 ? 48 : 36);
        int p = is64 ? 54 : 42;
        int phentsize = u16(p), phnum = u16(p + 2), shentsize = u16(p + 4), shnum = u16(p + 6), shstrndx = u16(p + 8);

        if (phnum > 0) {
            if (phentsize < (is64 ? 56 : 32)) throw new ElfException("bad e_phentsize " + phentsize);
            check(phoff, (long) phnum * phentsize, "program header table");
            for (int i = 0; i < phnum; i++) {
                int b = (int) (phoff + (long) i * phentsize);
                ProgramHeader h = is64
                        ? new ProgramHeader((int) u32(b), (int) u32(b + 4), off(b + 8), word(b + 16), word(b + 24), off(b + 32), off(b + 40), word(b + 48))
                        : new ProgramHeader((int) u32(b), (int) u32(b + 24), u32(b + 4), u32(b + 8), u32(b + 12), u32(b + 16), u32(b + 20), u32(b + 28));
                if (h.type == PT_LOAD) {
                    check(h.offset, h.filesz, "segment " + i);
                    if (Long.compareUnsigned(h.filesz, h.memsz) > 0) throw new ElfException("segment " + i + " has p_filesz > p_memsz");
                }
                segments.add(h);
            }
        }
        if (shoff != 0) {
            if (shnum == 0) throw new ElfException("extended section numbering is not supported");
            if (shentsize < (is64 ? 64 : 40)) throw new ElfException("bad e_shentsize " + shentsize);
            check(shoff, (long) shnum * shentsize, "section header table");
            if (shstrndx == SHN_XINDEX) throw new ElfException("extended section numbering is not supported");
            if (shstrndx >= shnum) throw new ElfException("e_shstrndx " + shstrndx + " out of range");
            long[][] raw = new long[shnum][];
            for (int i = 0; i < shnum; i++) {
                int b = (int) (shoff + (long) i * shentsize);
                raw[i] = is64
                        ? new long[] {u32(b), u32(b + 4), word(b + 8), word(b + 16), off(b + 24), off(b + 32), u32(b + 40), u32(b + 44), word(b + 48), word(b + 56)}
                        : new long[] {u32(b), u32(b + 4), u32(b + 8), u32(b + 12), u32(b + 16), u32(b + 20), u32(b + 24), u32(b + 28), u32(b + 32), u32(b + 36)};
                int t = (int) raw[i][1];
                if (t != SHT_NOBITS && t != SHT_NULL) check(raw[i][4], raw[i][5], "section " + i);
                if (raw[i][6] >= shnum) throw new ElfException("section " + i + " has sh_link out of range");
                long align = raw[i][8];
                if (align > 1 && Long.bitCount(align) != 1) throw new ElfException("section " + i + " alignment " + align + " is not a power of two");
            }
            long[] str = shstrndx == 0 ? null : raw[shstrndx];
            if (str != null && str[1] != SHT_STRTAB) throw new ElfException("e_shstrndx does not name a string table");
            for (int i = 0; i < shnum; i++) {
                long[] r = raw[i];
                String name = str == null ? "" : string(str, r[0], "section name");
                sections.add(new SectionHeader(i, name, (int) r[1], r[2], r[3], r[4], r[5], (int) r[6], (int) r[7], r[8], r[9]));
            }
        }
    }

    public static ElfFile parse(byte[] data) { return new ElfFile(data.clone()); }

    public static ElfFile read(Path path) throws IOException {
        long size = Files.size(path);
        if (size > MAX_FILE_SIZE) throw new ElfException(path + " is larger than " + MAX_FILE_SIZE + " bytes");
        return new ElfFile(Files.readAllBytes(path));
    }

    public boolean is64() { return is64; }
    public int xlen() { return is64 ? 64 : 32; }
    public int type() { return type; }
    public int flags() { return flags; }
    public long entry() { return entry; }
    public List<ProgramHeader> segments() { return List.copyOf(segments); }
    public List<SectionHeader> sections() { return List.copyOf(sections); }

    public SectionHeader section(String name) {
        for (SectionHeader s : sections) if (s.name.equals(name)) return s;
        return null;
    }

    /** Contents of a section (empty for NOBITS). */
    public byte[] contents(SectionHeader s) {
        if (s.type == SHT_NOBITS || s.type == SHT_NULL) return new byte[0];
        return Arrays.copyOfRange(data, (int) s.offset, (int) (s.offset + s.size));
    }

    /** File bytes of a segment ({@code p_filesz} bytes). */
    public byte[] contents(ProgramHeader p) {
        check(p.offset, p.filesz, "segment");
        return Arrays.copyOfRange(data, (int) p.offset, (int) (p.offset + p.filesz));
    }

    /** The symbol table (index 0 is the null symbol), or an empty list if there is none. */
    public List<ElfSymbol> symbols() {
        SectionHeader tab = symtab();
        if (tab == null) return List.of();
        int es = is64 ? 24 : 16;
        if (tab.entsize != es || tab.size % es != 0) throw new ElfException("bad symbol table entry size");
        long[] str = strtab(tab.link);
        List<ElfSymbol> out = new ArrayList<>();
        for (long i = 0; i < tab.size / es; i++) {
            int b = (int) (tab.offset + i * es);
            long name = u32(b);
            ElfSymbol s = is64
                    ? new ElfSymbol(string(str, name, "symbol name"), word(b + 8), word(b + 16), data[b + 4] >> 4 & 15, data[b + 4] & 15, data[b + 5] & 0xFF, u16(b + 6))
                    : new ElfSymbol(string(str, name, "symbol name"), u32(b + 4), u32(b + 8), data[b + 12] >> 4 & 15, data[b + 12] & 15, data[b + 13] & 0xFF, u16(b + 14));
            if (s.shndx >= sections.size() && s.shndx < SHN_LORESERVE)
                throw new ElfException("symbol " + i + " refers to section " + s.shndx + " out of range");
            out.add(s);
        }
        return out;
    }

    private SectionHeader symtab() {
        SectionHeader found = null;
        for (SectionHeader s : sections) {
            if (s.type != SHT_SYMTAB) continue;
            if (found != null) throw new ElfException("more than one symbol table");
            found = s;
        }
        return found;
    }

    /** Relocations of a SHT_RELA section; symbol indices are checked against its symbol table. */
    public List<Rela> relocations(SectionHeader rela) {
        if (rela.type == SHT_REL) throw new ElfException("SHT_REL relocations are not used by RISC-V (section " + rela.name + ")");
        if (rela.type != SHT_RELA) throw new ElfException(rela.name + " is not a relocation section");
        int es = is64 ? 24 : 12;
        if (rela.entsize != es || rela.size % es != 0) throw new ElfException("bad relocation entry size in " + rela.name);
        SectionHeader link = sections.get(rela.link);
        if (link.type != SHT_SYMTAB) throw new ElfException(rela.name + " does not link to the symbol table");
        long nsyms = link.entsize == 0 ? 0 : link.size / link.entsize;
        List<Rela> out = new ArrayList<>();
        for (long i = 0; i < rela.size / es; i++) {
            int b = (int) (rela.offset + i * es);
            long info = is64 ? word(b + 8) : u32(b + 4);
            long sym = is64 ? info >>> 32 : info >>> 8;
            int t = (int) (is64 ? info & 0xFFFFFFFFL : info & 0xFF);
            if (sym >= nsyms) throw new ElfException("relocation " + i + " in " + rela.name + " has symbol index " + sym + " out of range");
            out.add(new Rela(is64 ? word(b) : u32(b), t, (int) sym, is64 ? word(b + 16) : (int) u32(b + 8)));
        }
        return out;
    }

    // ---- bounds-checked primitives ----

    private void check(long offset, long size, String what) {
        if (offset < 0 || size < 0 || offset > data.length || size > data.length - offset)
            throw new ElfException(what + " lies outside the file (offset " + offset + ", size " + size + ")");
    }

    private int u16(long o) {
        check(o, 2, "field");
        return data[(int) o] & 0xFF | (data[(int) o + 1] & 0xFF) << 8;
    }

    private long u32(long o) {
        check(o, 4, "field");
        int i = (int) o;
        return (data[i] & 0xFFL) | (data[i + 1] & 0xFFL) << 8 | (data[i + 2] & 0xFFL) << 16 | (data[i + 3] & 0xFFL) << 24;
    }

    private long u64(long o) { return u32(o) | u32(o + 4) << 32; }

    /** An address-sized field (u32 or u64). */
    private long word(long o) { return is64 ? u64(o) : u32(o); }

    /** A file offset or size field, which must fit in a signed long. */
    private long off(long o) {
        long v = word(o);
        if (v < 0) throw new ElfException("offset field at " + o + " is too large");
        return v;
    }

    private long[] strtab(int index) {
        SectionHeader s = sections.get(index);
        if (s.type != SHT_STRTAB) throw new ElfException("section " + index + " is not a string table");
        return new long[] {0, s.type, 0, 0, s.offset, s.size};
    }

    private String string(long[] table, long index, String what) {
        long start = table[4], size = table[5];
        if (index >= size) {
            if (index == 0 && size == 0) return "";
            throw new ElfException(what + " index " + index + " out of range");
        }
        int end = (int) (start + index);
        while (end < start + size && data[end] != 0) end++;
        if (end == start + size) throw new ElfException(what + " is not NUL-terminated");
        return new String(data, (int) (start + index), (int) (end - start - index), StandardCharsets.UTF_8);
    }
}
