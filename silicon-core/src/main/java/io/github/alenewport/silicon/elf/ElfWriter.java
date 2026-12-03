package io.github.alenewport.silicon.elf;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Relocation;
import io.github.alenewport.silicon.asm.Section;
import io.github.alenewport.silicon.asm.Symbol;
import io.github.alenewport.silicon.elf.LinkedImage.Segment;
import io.github.alenewport.silicon.elf.LinkedImage.SymbolInfo;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Writes little-endian RISC-V ELF files: executables from a {@link LinkedImage}, relocatables from an {@link ObjectFile}. */
public final class ElfWriter {
    private static final int SHF_INFO_LINK = 0x40, PAGE = 0x1000;

    private final boolean is64;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream shstr = new ByteArrayOutputStream();
    private final List<long[]> shdrs = new ArrayList<>();

    private ElfWriter(int xlen) {
        is64 = xlen == 64;
        shdrs.add(new long[10]);
        shstr.write(0);
    }

    /** An ELF executable: one PT_LOAD per segment, section headers for each group and a symbol table. */
    public static byte[] executable(LinkedImage img) {
        ElfWriter w = new ElfWriter(img.xlen());
        int phnum = img.segments().size();
        w.pad(w.ehsize() + phnum * w.phentsize());
        w.alignTo(PAGE);
        long imageOff = w.out.size();
        w.out.writeBytes(img.image());
        long pAlign = img.base() == 0 ? PAGE : Math.min(PAGE, img.base() & -img.base());
        long[][] phdrs = new long[phnum][];
        int[] secIndex = new int[phnum];
        for (int i = 0; i < phnum; i++) {
            Segment s = img.segments().get(i);
            long off = imageOff + s.address() - img.base();
            phdrs[i] = new long[] {ElfFile.PT_LOAD, s.flags(), off, s.address(), s.address(), s.fileSize(), s.memSize(), pAlign};
            int flags = ElfFile.SHF_ALLOC | ((s.flags() & ElfFile.PF_X) != 0 ? ElfFile.SHF_EXECINSTR : 0) | ((s.flags() & ElfFile.PF_W) != 0 ? ElfFile.SHF_WRITE : 0);
            if (s.fileSize() > 0) secIndex[i] = w.section("." + s.name(), ElfFile.SHT_PROGBITS, flags, s.address(), off, s.fileSize(), 0, 0, 4, 0);
            if (s.memSize() > s.fileSize()) {
                int b = w.section(".bss", ElfFile.SHT_NOBITS, flags, s.address() + s.fileSize(), off + s.fileSize(), s.memSize() - s.fileSize(), 0, 0, 1, 0);
                if (s.fileSize() == 0) secIndex[i] = b;
            }
        }
        List<SymbolInfo> syms = new ArrayList<>(img.symbols());
        syms.sort((a, b) -> Boolean.compare(a.global(), b.global()));
        ByteArrayOutputStream tab = new ByteArrayOutputStream(), str = new ByteArrayOutputStream();
        str.write(0);
        w.symbol(tab, 0, 0, 0, 0, 0, 0);
        int firstGlobal = 1;
        for (SymbolInfo s : syms) {
            int shndx = ElfFile.SHN_ABS;
            for (int i = 0; i < phnum; i++) {
                Segment g = img.segments().get(i);
                if (Long.compareUnsigned(s.address(), g.address()) >= 0 && Long.compareUnsigned(s.address(), g.address() + g.memSize()) <= 0) shndx = secIndex[i];
            }
            w.symbol(tab, name(str, s.name()), s.address(), s.size(), s.global() ? ElfFile.STB_GLOBAL : ElfFile.STB_LOCAL, type(s.type()), shndx);
            if (!s.global()) firstGlobal++;
        }
        w.symtab(tab, str, firstGlobal);
        return w.finish(ElfFile.ET_EXEC, img.flags(), img.entry(), phdrs);
    }

    /** An ELF relocatable object equivalent to {@code obj} (sections, RELA relocations, symbols). */
    public static byte[] relocatable(ObjectFile obj) {
        ElfWriter w = new ElfWriter(obj.xlen());
        w.pad(w.ehsize());
        List<Section> secs = obj.sections();
        for (Section s : secs) {
            w.alignTo((int) Math.min(s.alignment(), PAGE));
            long off = w.out.size();
            if (!s.nobits()) w.out.writeBytes(s.data());
            w.section(s.name(), s.nobits() ? ElfFile.SHT_NOBITS : ElfFile.SHT_PROGBITS, s.flags(), 0, off, s.size(), 0, 0, s.alignment(), 0);
        }
        // Symbols: null, locals, then globals; remember the new index of each.
        List<Symbol> syms = obj.symbols();
        int[] index = new int[syms.size()];
        ByteArrayOutputStream tab = new ByteArrayOutputStream(), str = new ByteArrayOutputStream();
        str.write(0);
        w.symbol(tab, 0, 0, 0, 0, 0, 0);
        int n = 1, firstGlobal = 0;
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) firstGlobal = n;
            for (int i = 0; i < syms.size(); i++) {
                Symbol s = syms.get(i);
                if ((s.binding() == Symbol.Binding.LOCAL) != (pass == 0)) continue;
                int shndx = switch (s.section()) {
                    case Symbol.UNDEFINED -> ElfFile.SHN_UNDEF;
                    case Symbol.ABSOLUTE -> ElfFile.SHN_ABS;
                    case Symbol.COMMON -> ElfFile.SHN_COMMON;
                    default -> s.section() + 1;
                };
                int bind = switch (s.binding()) { case LOCAL -> ElfFile.STB_LOCAL; case GLOBAL -> ElfFile.STB_GLOBAL; case WEAK -> ElfFile.STB_WEAK; };
                int nm = s.type() == Symbol.Type.SECTION ? 0 : name(str, s.name());
                w.symbol(tab, nm, s.value(), s.size(), bind, type(s.type()), shndx);
                index[i] = n++;
            }
        }
        int symtab = w.symtab(tab, str, firstGlobal);
        for (int i = 0; i < secs.size(); i++) {
            List<Relocation> rel = secs.get(i).relocations();
            if (rel.isEmpty()) continue;
            w.alignTo(8);
            long off = w.out.size();
            for (Relocation r : rel) {
                long sym = r.symbol() < 0 ? 0 : index[r.symbol()];
                if (w.is64) {
                    w.put(r.offset(), 8);
                    w.put(sym << 32 | r.type() & 0xFFFFFFFFL, 8);
                    w.put(r.addend(), 8);
                } else {
                    w.put(r.offset(), 4);
                    w.put(sym << 8 | r.type() & 0xFF, 4);
                    w.put(r.addend(), 4);
                }
            }
            int es = w.is64 ? 24 : 12;
            w.section(".rela" + secs.get(i).name(), ElfFile.SHT_RELA, SHF_INFO_LINK, 0, off, (long) rel.size() * es, symtab, i + 1, 8, es);
        }
        return w.finish(ElfFile.ET_REL, obj.flags(), 0, new long[0][]);
    }

    private static int type(Symbol.Type t) {
        return switch (t) {
            case NOTYPE -> ElfFile.STT_NOTYPE;
            case OBJECT -> ElfFile.STT_OBJECT;
            case FUNC -> ElfFile.STT_FUNC;
            case SECTION -> ElfFile.STT_SECTION;
        };
    }

    private static int name(ByteArrayOutputStream str, String s) {
        int at = str.size();
        str.writeBytes(s.getBytes(StandardCharsets.UTF_8));
        str.write(0);
        return at;
    }

    private int ehsize() { return is64 ? 64 : 52; }
    private int phentsize() { return is64 ? 56 : 32; }

    private void pad(long size) { while (out.size() < size) out.write(0); }

    private void alignTo(int a) { pad(out.size() + (-out.size() & a - 1)); }

    private static void put(ByteArrayOutputStream o, long v, int size) { for (int i = 0; i < size; i++) o.write((int) (v >>> 8 * i)); }

    private void put(long v, int size) { put(out, v, size); }

    private void putWord(long v) { put(v, is64 ? 8 : 4); }

    private int section(String name, int type, long flags, long addr, long offset, long size, int link, int info, long align, long entsize) {
        shdrs.add(new long[] {name(shstr, name), type, flags, addr, offset, size, link, info, align, entsize});
        return shdrs.size() - 1;
    }

    private void symbol(ByteArrayOutputStream tab, int name, long value, long size, int bind, int type, int shndx) {
        put(tab, name, 4);
        if (is64) {
            put(tab, bind << 4 | type, 1);
            put(tab, 0, 1);
            put(tab, shndx, 2);
            put(tab, value, 8);
            put(tab, size, 8);
        } else {
            put(tab, value, 4);
            put(tab, size, 4);
            put(tab, bind << 4 | type, 1);
            put(tab, 0, 1);
            put(tab, shndx, 2);
        }
    }

    private int symtab(ByteArrayOutputStream tab, ByteArrayOutputStream str, int firstGlobal) {
        alignTo(8);
        long off = out.size();
        out.writeBytes(tab.toByteArray());
        int es = is64 ? 24 : 16;
        int symtab = shdrs.size();
        section(".symtab", ElfFile.SHT_SYMTAB, 0, 0, off, tab.size(), symtab + 1, firstGlobal, 8, es);
        long stroff = out.size();
        out.writeBytes(str.toByteArray());
        section(".strtab", ElfFile.SHT_STRTAB, 0, 0, stroff, str.size(), 0, 0, 1, 0);
        return symtab;
    }

    private byte[] finish(int type, int flags, long entry, long[][] phdrs) {
        int shstrndx = section(".shstrtab", ElfFile.SHT_STRTAB, 0, 0, 0, 0, 0, 0, 1, 0);
        // Section indices are 16-bit and 0xFF00 up are reserved; extended numbering is not supported.
        if (shdrs.size() >= ElfFile.SHN_LORESERVE)
            throw new ElfException("too many sections for ELF: " + shdrs.size() + " (limit " + (ElfFile.SHN_LORESERVE - 1) + ")");
        long shstrOff = out.size();
        out.writeBytes(shstr.toByteArray());
        shdrs.get(shstrndx)[4] = shstrOff;
        shdrs.get(shstrndx)[5] = shstr.size();
        alignTo(8);
        long shoff = out.size();
        for (long[] h : shdrs) {
            put(h[0], 4);
            put(h[1], 4);
            putWord(h[2]);
            putWord(h[3]);
            putWord(h[4]);
            putWord(h[5]);
            put(h[6], 4);
            put(h[7], 4);
            putWord(h[8]);
            putWord(h[9]);
        }
        byte[] b = out.toByteArray();
        out.reset();
        put(0x464C457FL, 4);
        put(is64 ? 2 : 1, 1);
        put(1, 1);
        put(1, 1);
        put(0, 9);
        put(type, 2);
        put(ElfFile.EM_RISCV, 2);
        put(1, 4);
        putWord(entry);
        putWord(phdrs.length == 0 ? 0 : ehsize());
        putWord(shoff);
        put(flags, 4);
        put(ehsize(), 2);
        put(phentsize(), 2);
        put(phdrs.length, 2);
        put(is64 ? 64 : 40, 2);
        put(shdrs.size(), 2);
        put(shstrndx, 2);
        for (long[] p : phdrs) {
            put(p[0], 4);
            if (is64) {
                put(p[1], 4);
                put(p[2], 8);
                put(p[3], 8);
                put(p[4], 8);
                put(p[5], 8);
                put(p[6], 8);
                put(p[7], 8);
            } else {
                put(p[2], 4);
                put(p[3], 4);
                put(p[4], 4);
                put(p[5], 4);
                put(p[6], 4);
                put(p[1], 4);
                put(p[7], 4);
            }
        }
        byte[] head = out.toByteArray();
        System.arraycopy(head, 0, b, 0, head.length);
        return b;
    }
}
