package io.github.alenewport.silicon.mem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The system bus: routes physical addresses to devices. Mappings may not overlap. Lookups use a
 * one-entry cache because consecutive accesses usually hit the same region (RAM).
 */
public final class Bus {
    public record Mapping(long base, Device device) {
        public long end() { return base + device.size(); }
        public boolean contains(long addr) { return Long.compareUnsigned(addr, base) >= 0 && Long.compareUnsigned(addr, end()) < 0; }
    }

    private final List<Mapping> mappings = new ArrayList<>();
    private Mapping last;
    private long reads, writes;

    public Bus map(long base, Device d) {
        Mapping m = new Mapping(base, d);
        for (Mapping o : mappings)
            if (Long.compareUnsigned(base, o.end()) < 0 && Long.compareUnsigned(o.base, m.end()) < 0)
                throw new IllegalArgumentException(d.name() + " overlaps " + o.device.name());
        mappings.add(m);
        mappings.sort((a, b) -> Long.compareUnsigned(a.base, b.base));
        return this;
    }

    public List<Mapping> mappings() { return Collections.unmodifiableList(mappings); }
    public long reads() { return reads; }
    public long writes() { return writes; }

    public Mapping find(long addr) {
        Mapping m = last;
        if (m != null && m.contains(addr)) return m;
        for (Mapping x : mappings) if (x.contains(addr)) return last = x;
        return null;
    }

    private Mapping route(long addr, int size, boolean write) {
        if (size != 1 && size != 2 && size != 4 && size != 8) throw new IllegalArgumentException("bad access size " + size);
        Mapping m = find(addr);
        if (m == null || !m.contains(addr + size - 1)) throw new MemoryAccessException(addr, write, "no device mapped");
        return m;
    }

    public long load(long addr, int size) {
        Mapping m = route(addr, size, false);
        reads++;
        return m.device.read(addr - m.base, size);
    }

    public void store(long addr, int size, long value) {
        Mapping m = route(addr, size, true);
        writes++;
        m.device.write(addr - m.base, size, value);
    }

    public void tick(long cycles) {
        for (Mapping m : mappings) m.device.tick(cycles);
    }

    public void reset() {
        for (Mapping m : mappings) m.device.reset();
        reads = writes = 0;
    }
}
