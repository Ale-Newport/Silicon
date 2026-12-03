package io.github.alenewport.silicon.elf;

import io.github.alenewport.silicon.asm.LineEntry;
import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Relocation;
import io.github.alenewport.silicon.asm.Section;
import io.github.alenewport.silicon.asm.Symbol;
import io.github.alenewport.silicon.asm.riscv.Isa;
import io.github.alenewport.silicon.asm.riscv.Relocs;
import io.github.alenewport.silicon.elf.LinkedImage.Segment;
import io.github.alenewport.silicon.elf.LinkedImage.SymbolInfo;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Static linker for RISC-V relocatable objects (from {@code asm.riscv.Assembler} or from clang via
 * {@link ElfObjects}). Allocated sections are laid out from a base address in four groups: code
 * ({@code .text.init} first), read-only data, data, and zero-initialised data (with common symbols
 * last). Global, weak, local and common symbols are resolved, then relocations applied.
 *
 * <p>No linker relaxation is performed: {@code R_RISCV_RELAX} is ignored, and the NOP padding
 * marked by {@code R_RISCV_ALIGN} is trimmed to exactly what the alignment requires, as the psABI
 * demands of a linker that keeps every instruction (symbols, relocations and the source map inside
 * the section move with the deleted bytes).
 */
public final class Linker {
    public static final long DEFAULT_BASE = 0x8000_0000L;
    /** Largest image (including .bss) the linker produces. */
    public static final long MAX_IMAGE_SIZE = 256L << 20;
    private static final int MAX_PROBLEMS = 50, EF_FLOAT_ABI = 0x6, EF_RVE = 0x8;
    private static final String[] GROUPS = {"text", "rodata", "data", "bss"};

    private record Ref(int obj, int sym) { }

    private final class Input {
        final int obj;
        final Section sec;
        byte[] data;
        List<Relocation> relocs;
        long size, addr;
        long[] delStart = new long[0], delCount = new long[0];
        final Map<Long, Relocation> hiAt = new HashMap<>();

        Input(int obj, Section sec) {
            this.obj = obj;
            this.sec = sec;
            data = sec.data();
            relocs = sec.relocations();
            size = sec.size();
            trimAlignPadding();
            for (Relocation r : relocs) if (r.type() == Relocs.PCREL_HI20 || r.type() == Relocs.GOT_HI20) hiAt.put(r.offset(), r);
        }

        String where(long off) { return objects.get(obj).name() + "(" + sec.name() + "+0x" + Long.toHexString(off) + ")"; }

        /** Section offset after the ALIGN deletions. */
        long map(long off) {
            long d = 0;
            for (int k = 0; k < delStart.length; k++) {
                if (off >= delStart[k] + delCount[k]) d += delCount[k];
                else if (off > delStart[k]) d += off - delStart[k];
            }
            return off - d;
        }

        private void trimAlignPadding() {
            List<Relocation> aligns = relocs.stream().filter(r -> r.type() == Relocs.ALIGN).sorted(Comparator.comparingLong(Relocation::offset)).toList();
            if (aligns.isEmpty()) return;
            if (sec.nobits()) throw problem("R_RISCV_ALIGN in NOBITS section " + where(0));
            delStart = new long[aligns.size()];
            delCount = new long[aligns.size()];
            long removed = 0;
            for (int k = 0; k < aligns.size(); k++) {
                Relocation r = aligns.get(k);
                long n = r.addend(), align = Long.highestOneBit(Math.max(n, 1)) << 1;
                if (n < 0 || r.offset() + n > size || k > 0 && r.offset() < delStart[k - 1] + delCount[k - 1])
                    throw problem("malformed R_RISCV_ALIGN at " + where(r.offset()));
                if (align > sec.alignment())
                    throw problem("R_RISCV_ALIGN to " + align + " bytes at " + where(r.offset()) + " exceeds the section alignment " + sec.alignment());
                long pad = -(r.offset() - removed) & align - 1;
                if (pad > n || (pad & 1) != 0) throw problem("cannot satisfy R_RISCV_ALIGN at " + where(r.offset()));
                delStart[k] = r.offset() + pad;
                delCount[k] = n - pad;
                removed += n - pad;
            }
            byte[] out = new byte[(int) (size - removed)];
            long from = 0;
            int to = 0;
            for (int k = 0; k < delStart.length; k++) {
                int len = (int) (delStart[k] - from);
                System.arraycopy(data, (int) from, out, to, len);
                to += len;
                from = delStart[k] + delCount[k];
                long pad = aligns.get(k).addend() - delCount[k];
                int p = (int) (to - pad);
                if (pad % 4 == 2) { // compressed padding: c.nop first so the 4-byte nops are aligned
                    out[p] = 1;
                    out[p + 1] = 0;
                    p += 2;
                }
                for (; p < to; p += 4) write(out, p, 4, 0x13);
            }
            System.arraycopy(data, (int) from, out, to, (int) (size - from));
            data = out;
            size = out.length;
            List<Relocation> mapped = new ArrayList<>();
            for (Relocation r : relocs) {
                if (r.type() == Relocs.ALIGN) continue;
                long m = map(r.offset());
                for (int k = 0; k < delStart.length; k++)
                    if (r.offset() >= delStart[k] && r.offset() < delStart[k] + delCount[k])
                        throw problem(Relocs.name(r.type()) + " at " + where(r.offset()) + " lies in alignment padding");
                mapped.add(new Relocation(m, r.type(), r.symbol(), r.addend()));
            }
            relocs = mapped;
        }
    }

    private final List<ObjectFile> objects;
    private final long base;
    private final int xlen;
    private final List<String> problems = new ArrayList<>();
    private final Input[][] inputs;
    private final Map<String, Ref> globals = new LinkedHashMap<>();
    private final Map<String, long[]> commons = new LinkedHashMap<>();
    private final Map<String, Long> commonAddr = new HashMap<>(), defined = new HashMap<>();
    /** GOT slots (for R_RISCV_GOT_HI20): symbol key to slot index, and one referencing (obj, sym) per slot. */
    private final Map<String, Integer> gotSlots = new LinkedHashMap<>();
    private final List<Ref> gotRefs = new ArrayList<>();
    private long gotAddr;
    private byte[] image;

    private Linker(List<ObjectFile> objects, long base) {
        if (objects.isEmpty()) throw new IllegalArgumentException("nothing to link");
        this.objects = List.copyOf(objects);
        this.base = base;
        this.xlen = objects.getFirst().xlen();
        this.inputs = new Input[objects.size()][];
    }

    /** Links at {@link #DEFAULT_BASE} with entry {@code _start} (or the start of the code). */
    public static LinkedImage link(List<ObjectFile> objects) { return link(objects, DEFAULT_BASE, null); }

    /**
     * @param entry entry symbol; null means {@code _start} if defined, else the first code address
     * @throws LinkException listing every problem (undefined or duplicate symbols, out-of-range or
     *                       unsupported relocations, ...)
     */
    public static LinkedImage link(List<ObjectFile> objects, long base, String entry) {
        return new Linker(objects, base).run(entry);
    }

    private LinkException problem(String message) {
        if (problems.size() < MAX_PROBLEMS) problems.add(message);
        return new LinkException(problems);
    }

    private void check() {
        if (!problems.isEmpty()) throw new LinkException(problems);
    }

    private LinkedImage run(String entryName) {
        int flags = 0;
        for (ObjectFile o : objects) {
            if (o.xlen() != xlen) problem(o.name() + " is RV" + o.xlen() + " but " + objects.getFirst().name() + " is RV" + xlen);
            if ((o.flags() & (EF_FLOAT_ABI | EF_RVE)) != (objects.getFirst().flags() & (EF_FLOAT_ABI | EF_RVE)))
                problem(o.name() + " uses a different float ABI or RVE setting than " + objects.getFirst().name());
            flags |= o.flags();
        }
        check();

        // Inputs, grouped.
        List<List<Input>> groups = new ArrayList<>();
        for (int g = 0; g < 4; g++) groups.add(new ArrayList<>());
        for (int i = 0; i < objects.size(); i++) {
            List<Section> secs = objects.get(i).sections();
            inputs[i] = new Input[secs.size()];
            for (int k = 0; k < secs.size(); k++) {
                Section s = secs.get(k);
                if (!s.isAlloc()) continue;
                if (s.alignment() > MAX_IMAGE_SIZE) {
                    problem(objects.get(i).name() + ": section " + s.name() + " alignment " + s.alignment() + " is too large");
                    continue;
                }
                try {
                    Input in = new Input(i, s);
                    inputs[i][k] = in;
                    groups.get(s.nobits() ? 3 : s.isExec() ? 0 : s.isWrite() ? 2 : 1).add(in);
                } catch (LinkException e) {
                    // recorded in problems
                }
            }
        }
        check();
        groups.getFirst().sort(Comparator.comparingInt(in -> in.sec.name().equals(".text.init") ? 0 : 1));

        resolveGlobals();
        check();
        for (Input[] obj : inputs)
            for (Input in : obj)
                if (in != null)
                    for (Relocation r : in.relocs)
                        if (r.type() == Relocs.GOT_HI20 && r.symbol() >= 0 && gotSlots.putIfAbsent(gotKey(in.obj, r.symbol()), gotRefs.size()) == null)
                            gotRefs.add(new Ref(in.obj, r.symbol()));

        // Layout.
        long addr = base, dataEnd = base;
        long[] start = new long[4], end = new long[4];
        for (int g = 0; g < 4; g++) {
            start[g] = addr;
            boolean first = true;
            for (Input in : groups.get(g)) {
                addr = alignUp(addr, in.sec.alignment());
                if (first) start[g] = addr;
                first = false;
                in.addr = addr;
                addr += in.size;
                if (addr - base > MAX_IMAGE_SIZE) throw problem("image exceeds " + MAX_IMAGE_SIZE + " bytes");
            }
            if (g == 3) {
                for (Map.Entry<String, long[]> c : commons.entrySet()) {
                    addr = alignUp(addr, c.getValue()[1]);
                    if (first) start[g] = addr;
                    first = false;
                    commonAddr.put(c.getKey(), addr);
                    addr += c.getValue()[0];
                    if (addr - base > MAX_IMAGE_SIZE || c.getValue()[0] > MAX_IMAGE_SIZE) throw problem("image exceeds " + MAX_IMAGE_SIZE + " bytes");
                }
            }
            if (g == 2 && !gotRefs.isEmpty()) { // the GOT goes at the end of the data
                addr = alignUp(addr, xlen / 8);
                if (groups.get(2).isEmpty()) start[g] = addr;
                gotAddr = addr;
                addr += (long) gotRefs.size() * (xlen / 8);
            }
            end[g] = addr;
            if (g == 2) dataEnd = addr;
        }
        if (xlen == 32 && Long.compareUnsigned(addr, 1L << 32) > 0) throw problem("image does not fit in the 32-bit address space");
        defineLinkerSymbols(start, end);

        // Contents and relocations.
        image = new byte[(int) (dataEnd - base)];
        for (int g = 0; g < 3; g++) for (Input in : groups.get(g)) System.arraycopy(in.data, 0, image, (int) (in.addr - base), (int) in.size);
        for (int k = 0; k < gotRefs.size(); k++) {
            Ref r = gotRefs.get(k);
            try {
                write(gotAddr + (long) k * (xlen / 8), xlen / 8, address(r.obj, r.sym, "GOT entry"));
            } catch (LinkException e) {
                // recorded in problems
            }
        }
        for (Input[] obj : inputs) for (Input in : obj) if (in != null) for (Relocation r : in.relocs) apply(in, r);
        check();

        long entry;
        String want = entryName != null ? entryName : "_start";
        Ref e = globals.get(want);
        if (e != null && symbol(e).isDefined()) entry = address(e.obj, e.sym, "entry point");
        else if (entryName != null) throw problem("entry symbol " + entryName + " is not defined");
        else entry = start[0];
        check();

        List<Segment> segments = new ArrayList<>();
        int[] perms = {ElfFile.PF_R | ElfFile.PF_X, ElfFile.PF_R, ElfFile.PF_R | ElfFile.PF_W};
        for (int g = 0; g < 3; g++) {
            long memEnd = g == 2 ? end[3] : end[g];
            long s = start[g];
            if (g == 2 && end[2] == start[2] && end[3] > start[3]) s = start[3];
            if (memEnd > s) segments.add(new Segment(GROUPS[g], s, Math.max(0, end[g] - s), memEnd - s, perms[g]));
        }
        return new LinkedImage(xlen, flags, base, image, addr - base, entry, segments, symbols(), lines());
    }

    private static long alignUp(long v, long a) { return v + (-v & a - 1); }

    private Symbol symbol(Ref r) { return objects.get(r.obj).symbols().get(r.sym); }

    /** 3 = strong definition, 2 = common, 1 = weak definition, 0 = undefined. */
    private static int rank(Symbol s) {
        if (s.section() == Symbol.UNDEFINED) return 0;
        if (s.section() == Symbol.COMMON) return 2;
        return s.binding() == Symbol.Binding.WEAK ? 1 : 3;
    }

    private void resolveGlobals() {
        for (int i = 0; i < objects.size(); i++) {
            List<Symbol> syms = objects.get(i).symbols();
            for (int k = 0; k < syms.size(); k++) {
                Symbol s = syms.get(k);
                if (s.binding() == Symbol.Binding.LOCAL) continue;
                if (s.section() == Symbol.COMMON) {
                    long[] c = commons.computeIfAbsent(s.name(), n -> new long[] {0, 1});
                    c[0] = Math.max(c[0], s.size());
                    c[1] = Math.max(c[1], s.value());
                }
                Ref cur = globals.get(s.name());
                if (cur == null) {
                    globals.put(s.name(), new Ref(i, k));
                    continue;
                }
                Symbol c = symbol(cur);
                int rn = rank(s), rc = rank(c);
                if (rn == 3 && rc == 3) problem("duplicate symbol " + s.name() + " in " + objects.get(cur.obj).name() + " and " + objects.get(i).name());
                else if (rn > rc) globals.put(s.name(), new Ref(i, k));
                else if (rn == 0 && rc == 0 && c.binding() == Symbol.Binding.WEAK && s.binding() == Symbol.Binding.GLOBAL)
                    globals.put(s.name(), new Ref(i, k)); // a strong reference makes the symbol required
            }
        }
        commons.keySet().removeIf(n -> rank(symbol(globals.get(n))) != 2);
    }

    private void defineLinkerSymbols(long[] start, long[] end) {
        Map<String, Long> v = Map.of("_end", end[3], "__bss_start", start[3], "_edata", end[2],
                "__global_pointer$", start[2] + 0x800);
        for (Map.Entry<String, Long> e : v.entrySet()) {
            Ref r = globals.get(e.getKey());
            if (r != null && !symbol(r).isDefined()) defined.put(e.getKey(), e.getValue());
        }
    }

    private boolean undefinedWeak(int obj, int sym) {
        Symbol s = objects.get(obj).symbols().get(sym);
        if (s.binding() != Symbol.Binding.LOCAL) s = symbol(globals.get(s.name()));
        return !s.isDefined() && s.binding() == Symbol.Binding.WEAK && !defined.containsKey(s.name());
    }

    private long address(int obj, int sym, String user) {
        Symbol s = objects.get(obj).symbols().get(sym);
        if (s.binding() != Symbol.Binding.LOCAL) {
            Ref r = globals.get(s.name());
            obj = r.obj;
            s = symbol(r);
        }
        if (s.section() >= 0) {
            Input in = inputs[obj][s.section()];
            if (in == null) throw problem("symbol " + s.name() + " used by " + user + " is in non-allocated section " + objects.get(obj).sections().get(s.section()).name());
            return in.addr + in.map(s.value());
        }
        if (s.section() == Symbol.ABSOLUTE) return s.value();
        if (s.section() == Symbol.COMMON) return commonAddr.get(s.name());
        Long d = defined.get(s.name());
        if (d != null) return d;
        if (s.binding() == Symbol.Binding.WEAK) return 0;
        throw problem("undefined symbol " + s.name() + " (referenced by " + user + ")");
    }

    // ---- relocation application ----

    private long read(long p, int size) {
        long v = 0;
        for (int i = size - 1; i >= 0; i--) v = v << 8 | image[(int) (p - base) + i] & 0xFF;
        return v;
    }

    private static void write(byte[] b, int at, int size, long v) {
        for (int i = 0; i < size; i++) b[at + i] = (byte) (v >>> 8 * i);
    }

    private void write(long p, int size, long v) { write(image, (int) (p - base), size, v); }

    /** PC-relative value with RV32 address arithmetic wrapping modulo 2^32. */
    private long pcrel(long v) { return xlen == 32 ? (int) v : v; }

    private void apply(Input in, Relocation r) {
        String where = in.where(r.offset());
        int t = r.type();
        if (t == Relocs.NONE || t == Relocs.RELAX) return;
        int width = switch (t) {
            case Relocs.R64, Relocs.ADD64, Relocs.SUB64 -> 8;
            case Relocs.ADD8, Relocs.SUB8, Relocs.SUB6, Relocs.SET6, Relocs.SET8 -> 1;
            case Relocs.ADD16, Relocs.SUB16, Relocs.SET16 -> 2;
            case Relocs.CALL, Relocs.CALL_PLT -> 8;
            default -> 4;
        };
        if (r.offset() < 0 || r.offset() + width > in.size) {
            problem(Relocs.name(t) + " at " + where + " extends past the end of the section");
            return;
        }
        if (in.sec.nobits()) {
            problem(Relocs.name(t) + " at " + where + " applies to a NOBITS section");
            return;
        }
        long p = in.addr + r.offset();
        try {
            long s = r.symbol() < 0 ? 0 : address(in.obj, r.symbol(), where);
            long v = s + r.addend();
            switch (t) {
                case Relocs.R32 -> write(p, 4, fits(v, 32, true, t, where));
                case Relocs.R64 -> write(p, 8, v);
                case Relocs.BRANCH -> write(p, 4, Isa.withImmB((int) read(p, 4), (int) branch(pcrel(v - p), 13, t, where)));
                case Relocs.JAL -> write(p, 4, Isa.withImmJ((int) read(p, 4), (int) branch(pcrel(v - p), 21, t, where)));
                case Relocs.CALL, Relocs.CALL_PLT -> {
                    long d = pcrel(v - p);
                    if (xlen == 64) fits(d + 0x800, 32, false, t, where);
                    write(p, 4, Isa.withImmU((int) read(p, 4), Isa.hi20(d)));
                    write(p + 4, 4, Isa.withImmI((int) read(p + 4, 4), Isa.lo12(d)));
                }
                case Relocs.GOT_HI20 -> write(p, 4, Isa.withImmU((int) read(p, 4), Isa.hi20(pcrelHi(in, r))));
                case Relocs.PCREL_HI20 -> {
                    Long d = pcrelHi(in, r);
                    int w = (int) read(p, 4);
                    if (d == null) write(p, 4, w & 0xF80 | 0x37); // undefined weak: lui rd, 0 so the pair yields 0
                    else write(p, 4, Isa.withImmU(w, Isa.hi20(d)));
                }
                case Relocs.PCREL_LO12_I, Relocs.PCREL_LO12_S -> {
                    if (r.addend() != 0) throw problem(Relocs.name(t) + " at " + where + " has a non-zero addend");
                    Long d = pcrelLo(in, r, where);
                    int lo = d == null ? 0 : Isa.lo12(d), w = (int) read(p, 4);
                    write(p, 4, t == Relocs.PCREL_LO12_I ? Isa.withImmI(w, lo) : Isa.withImmS(w, lo));
                }
                case Relocs.HI20 -> {
                    if (xlen == 64) fits(v + 0x800, 32, false, t, where);
                    write(p, 4, Isa.withImmU((int) read(p, 4), Isa.hi20(v)));
                }
                case Relocs.LO12_I -> write(p, 4, Isa.withImmI((int) read(p, 4), Isa.lo12(v)));
                case Relocs.LO12_S -> write(p, 4, Isa.withImmS((int) read(p, 4), Isa.lo12(v)));
                case Relocs.ADD8, Relocs.ADD16, Relocs.ADD32, Relocs.ADD64 -> write(p, width, read(p, width) + v);
                case Relocs.SUB8, Relocs.SUB16, Relocs.SUB32, Relocs.SUB64 -> write(p, width, read(p, width) - v);
                case Relocs.SUB6 -> write(p, 1, read(p, 1) & 0xC0 | read(p, 1) - v & 0x3F);
                case Relocs.SET6 -> write(p, 1, read(p, 1) & 0xC0 | v & 0x3F);
                case Relocs.SET8, Relocs.SET16, Relocs.SET32 -> write(p, width, v);
                case Relocs.R32_PCREL, Relocs.PLT32 -> write(p, 4, fits(pcrel(v - p), 32, false, t, where));
                default -> throw problem("unsupported relocation " + Relocs.name(t) + " at " + where + reason(t));
            }
        } catch (LinkException e) {
            // recorded in problems
        }
    }

    private static String reason(int t) {
        if (t == Relocs.TLS_GOT_HI20 || t == Relocs.TLS_GD_HI20 || t >= 6 && t <= 12 || t >= 29 && t <= 32)
            return " (thread-local storage is not supported)";
        if (t >= Relocs.RELATIVE && t <= Relocs.JUMP_SLOT || t == Relocs.IRELATIVE) return " (dynamic relocation in a relocatable object)";
        if (t == Relocs.RVC_BRANCH || t == Relocs.RVC_JUMP) return " (compressed instructions are not supported; compile without the C extension)";
        if (t == Relocs.SET_ULEB128 || t == Relocs.SUB_ULEB128) return " (ULEB128 relocations appear in debug info and exception tables)";
        return "";
    }

    private long fits(long v, int bits, boolean unsignedToo, int t, String where) {
        boolean ok = v >= -(1L << bits - 1) && v < 1L << bits - 1 || unsignedToo && v >= 0 && v < 1L << bits;
        if (!ok) throw problem(Relocs.name(t) + " at " + where + ": value 0x" + Long.toHexString(v) + " out of range");
        return v;
    }

    private long branch(long off, int bits, int t, String where) {
        fits(off, bits, false, t, where);
        if ((off & 1) != 0) throw problem(Relocs.name(t) + " at " + where + ": odd branch offset " + off);
        return off;
    }

    private String gotKey(int obj, int sym) {
        Symbol s = objects.get(obj).symbols().get(sym);
        return s.binding() == Symbol.Binding.LOCAL ? obj + ":" + sym : s.name();
    }

    /**
     * S + A - P of a PCREL_HI20 relocation (S is the GOT slot for GOT_HI20), or null when a
     * PCREL_HI20 refers to an undefined weak symbol.
     */
    private Long pcrelHi(Input in, Relocation hi) {
        String where = in.where(hi.offset());
        long s;
        if (hi.type() == Relocs.GOT_HI20) {
            if (hi.symbol() < 0) throw problem("R_RISCV_GOT_HI20 without a symbol at " + where);
            s = gotAddr + (long) gotSlots.get(gotKey(in.obj, hi.symbol())) * (xlen / 8);
        } else {
            if (hi.symbol() >= 0 && undefinedWeak(in.obj, hi.symbol())) return null;
            s = hi.symbol() < 0 ? 0 : address(in.obj, hi.symbol(), where);
        }
        long d = pcrel(s + hi.addend() - (in.addr + hi.offset()));
        if (xlen == 64) fits(d + 0x800, 32, false, Relocs.PCREL_HI20, where);
        return d;
    }

    private Long pcrelLo(Input in, Relocation lo, String where) {
        if (lo.symbol() < 0) throw problem(Relocs.name(lo.type()) + " at " + where + " has no symbol");
        Symbol label = objects.get(in.obj).symbols().get(lo.symbol());
        if (label.section() < 0 || inputs[in.obj][label.section()] == null)
            throw problem(Relocs.name(lo.type()) + " at " + where + " must refer to the label of an auipc");
        Input hiIn = inputs[in.obj][label.section()];
        Relocation hi = hiIn.hiAt.get(hiIn.map(label.value()));
        if (hi == null) throw problem(Relocs.name(lo.type()) + " at " + where + ": no R_RISCV_PCREL_HI20 at " + label.name());
        return pcrelHi(hiIn, hi);
    }

    // ---- outputs ----

    private List<SymbolInfo> symbols() {
        List<SymbolInfo> out = new ArrayList<>();
        for (int i = 0; i < objects.size(); i++) {
            List<Symbol> syms = objects.get(i).symbols();
            for (int k = 0; k < syms.size(); k++) {
                Symbol s = syms.get(k);
                boolean global = s.binding() != Symbol.Binding.LOCAL;
                if (global ? !globals.get(s.name()).equals(new Ref(i, k)) || !s.isDefined()
                        : s.type() == Symbol.Type.SECTION || s.name().isEmpty() || s.name().startsWith(".L") || s.name().startsWith("$"))
                    continue;
                if (s.section() >= 0 && inputs[i][s.section()] == null) continue;
                long size = s.size();
                long a = address(i, k, "symbol table");
                if (s.section() >= 0 && size > 0) size = inputs[i][s.section()].map(s.value() + size) - inputs[i][s.section()].map(s.value());
                out.add(new SymbolInfo(s.name(), a, size, global, s.type()));
            }
        }
        for (Map.Entry<String, Long> e : defined.entrySet()) out.add(new SymbolInfo(e.getKey(), e.getValue(), 0, true, Symbol.Type.NOTYPE));
        return out;
    }

    private List<LineEntry> lines() {
        List<LineEntry> out = new ArrayList<>();
        for (Input[] obj : inputs)
            for (Input in : obj)
                if (in != null)
                    for (LineEntry e : in.sec.lines()) {
                        long a = in.map(e.offset());
                        out.add(new LineEntry(in.addr + a, (int) (in.map(e.offset() + e.size()) - a), e.file(), e.line()));
                    }
        out.sort(Comparator.comparingLong(LineEntry::offset));
        return out;
    }
}
