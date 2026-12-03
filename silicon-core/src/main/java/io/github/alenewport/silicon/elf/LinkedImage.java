package io.github.alenewport.silicon.elf;

import io.github.alenewport.silicon.asm.LineEntry;
import io.github.alenewport.silicon.asm.Symbol;
import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.Ram;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongFunction;

/**
 * An executable produced by {@link Linker}: a flat image of {@code image.length} bytes to place at
 * {@code base}, followed by zero-filled memory up to {@code base + memSize} (the .bss), plus the
 * entry point, symbols and source map. {@link ElfWriter#executable} turns it into an ELF file.
 *
 * @param segments output groups in address order (text, rodata, data with bss), for ELF program headers
 * @param lines    source map with absolute addresses, sorted by address (only for assembled sources)
 */
public record LinkedImage(int xlen, int flags, long base, byte[] image, long memSize, long entry,
                          List<Segment> segments, List<SymbolInfo> symbols, List<LineEntry> lines) {

    /** An output group; {@code flags} uses ELF PF_R/PF_W/PF_X. */
    public record Segment(String name, long address, long fileSize, long memSize, int flags) { }

    public record SymbolInfo(String name, long address, long size, boolean global, Symbol.Type type) { }

    public LinkedImage {
        segments = List.copyOf(segments);
        symbols = List.copyOf(symbols);
        lines = List.copyOf(lines);
    }

    /** Address of a global symbol, or null. */
    public Long symbol(String name) {
        for (SymbolInfo s : symbols) if (s.global && s.name.equals(name)) return s.address;
        return null;
    }

    /** Symbol name lookup by exact address (globals first), for the disassembler. */
    public LongFunction<String> labels() {
        return addr -> {
            String local = null;
            for (SymbolInfo s : symbols) {
                if (s.address != addr) continue;
                if (s.global) return s.name;
                if (local == null) local = s.name;
            }
            return local;
        };
    }

    /** The source line that produced the byte at {@code address}, or null. */
    public LineEntry lineAt(long address) {
        int lo = 0, hi = lines.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            LineEntry e = lines.get(mid);
            if (Long.compareUnsigned(address, e.offset()) < 0) hi = mid - 1;
            else if (Long.compareUnsigned(address, e.offset() + e.size()) >= 0) lo = mid + 1;
            else return e;
        }
        return null;
    }

    /** Copies the image into the RAM mapped at {@code base} and zeroes the .bss; returns the entry point. */
    public long loadInto(Bus bus) {
        Bus.Mapping m = bus.find(base);
        if (m == null || !(m.device() instanceof Ram ram))
            throw new IllegalArgumentException("no RAM mapped at 0x" + Long.toHexString(base));
        long offset = base - m.base();
        if (memSize > ram.size() - offset)
            throw new IllegalArgumentException("image of " + memSize + " bytes does not fit in " + ram.name());
        ram.load(offset, image);
        Arrays.fill(ram.data(), (int) (offset + image.length), (int) (offset + memSize), (byte) 0);
        return entry;
    }
}
