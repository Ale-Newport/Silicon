package io.github.alenewport.silicon.mem.cache;

import static io.github.alenewport.silicon.mem.cache.CacheHierarchy.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.mem.Ram;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;
import org.junit.jupiter.api.Test;

class CacheHierarchyTest {
    private static Cache l1(String name) { return new Cache(CacheConfig.of(name, 64, 16, 2).withLatency(1)); }

    private static Cache l2() { return new Cache(CacheConfig.of("L2", 256, 16, 4).withLatency(10)); }

    @Test
    void latencyIsSumOfVisitedLevels() {
        Cache i = l1("L1I"), d = l1("L1D"), l2 = l2(), l3 = new Cache(CacheConfig.of("L3", 1024, 32, 4).withLatency(30));
        CacheHierarchy h = new CacheHierarchy(i, d, List.of(l2, l3), CacheHierarchy.fixedLatency(100));
        assertEquals(141, h.access(READ, 0x40), "miss everywhere");
        assertEquals(1, h.access(READ, 0x44), "L1D hit");
        assertEquals(11, h.access(FETCH, 0x40), "L1I miss, L2 hit");
        assertEquals(41, h.access(READ, 0x50), "next 16 B line: L2 miss, L3 hit (32 B line)");
        assertEquals(4, h.accesses());
        assertEquals(194, h.totalLatency());
        assertEquals(48.5, h.averageLatency());
        assertEquals(1, h.memoryReads());
        assertEquals(List.of(i, d, l2, l3), h.levels());
    }

    @Test
    void dirtyVictimsAreWrittenBackWithoutLatency() {
        Cache d = new Cache(CacheConfig.of("L1D", 16, 16, 1)), l2 = l2();
        CacheHierarchy h = new CacheHierarchy(d, d, List.of(l2), CacheHierarchy.fixedLatency(50));
        assertEquals(61, h.access(WRITE, 0x00), "write-allocate fetches the line");
        assertEquals(61, h.access(READ, 0x10), "evicts dirty line; writeback is buffered");
        assertEquals(1, d.stats().writebacks());
        assertEquals(1, l2.stats().writeHits(), "writeback hit the L2 copy");
        assertEquals(1, l2.dirtyLines());
        assertEquals(List.of(d, l2), h.levels(), "unified L1 listed once");
    }

    @Test
    void writeThroughAndNoWriteAllocatePropagateWrites() {
        Cache d = new Cache(CacheConfig.of("L1D", 64, 16, 2).withWritePolicy(false, false)), l2 = l2();
        CacheHierarchy h = new CacheHierarchy(l1("L1I"), d, List.of(l2), CacheHierarchy.fixedLatency(50));
        assertEquals(1, h.access(WRITE, 0x20), "no-write-allocate miss is buffered");
        assertFalse(d.contains(0x20));
        assertTrue(l2.contains(0x20), "L2 is write-allocate");
        assertEquals(1, h.memoryReads(), "L2 fetched the partially written line");
        h.access(READ, 0x20);
        h.access(WRITE, 0x20);
        h.access(WRITE, 0x24);
        assertEquals(3, l2.stats().writes(), "every store reaches L2");
        assertEquals(0, d.dirtyLines());
    }

    @Test
    void writebackFromLastLevelReachesMemory() {
        Cache d = new Cache(CacheConfig.of("L1D", 16, 16, 1));
        CacheHierarchy h = new CacheHierarchy(d, d, List.of(), CacheHierarchy.fixedLatency(20));
        h.access(WRITE, 0);
        h.access(READ, 16);
        assertEquals(2, h.memoryReads());
        assertEquals(1, h.memoryWrites());
        h.reset();
        assertEquals(0, h.accesses());
        assertEquals(0, d.validLines());
    }

    @Test
    void invalidHierarchiesAreRejected() {
        Cache big = new Cache(CacheConfig.of("L1D", 128, 32, 2)), small = new Cache(CacheConfig.of("L2", 256, 16, 2));
        assertThrows(IllegalArgumentException.class, () -> new CacheHierarchy(big, big, List.of(small), CacheHierarchy.fixedLatency(1)));
        Cache l2 = l2();
        assertThrows(IllegalArgumentException.class, () -> new CacheHierarchy(l1("a"), l1("b"), List.of(l2, l2), CacheHierarchy.fixedLatency(1)));
        assertThrows(IllegalArgumentException.class, () -> CacheHierarchy.fixedLatency(-1));
        assertThrows(NullPointerException.class, () -> new CacheHierarchy(l1("a"), l1("b"), List.of(), null));
    }

    @Test
    void tlbCountsPageHitsAndMisses() {
        Tlb t = new Tlb(4, 2, 4096, ReplacementPolicy.LRU, 0, 30);
        assertEquals(30, t.access(0x1000));
        assertEquals(0, t.access(0x1FFC), "same page");
        assertEquals(30, t.access(0x3000)); // page 3, set 1
        assertEquals(30, t.access(0x5000)); // page 5, set 1: evicts page 1 (LRU)
        assertEquals(30, t.access(0x7000)); // page 7, set 1: evicts page 3
        assertEquals(0, t.access(0x5000));
        assertEquals(30, t.access(0x3000));
        assertEquals(new Cache.Stats(7, 0, 2, 0, 5, 3, 0), t.stats());
        assertEquals(4, t.entryCount());
        assertEquals(4, t.entries().size());
        assertThrows(IllegalArgumentException.class, () -> new Tlb(3, 1, 4096, ReplacementPolicy.LRU, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Tlb(4, 8, 4096, ReplacementPolicy.LRU, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Tlb(4, 1, 4096, ReplacementPolicy.LRU, 0, -1));
    }

    @Property
    void cachedDeviceNeverChangesDataSemantics(@ForAll @Size(max = 200) List<@IntRange(max = 1015) Integer> offsets,
                                               @ForAll @Size(max = 200) List<Long> values, @ForAll ReplacementPolicy policy,
                                               @ForAll boolean writeBack) {
        Ram plain = new Ram("plain", 1024), backing = new Ram("cached", 1024);
        Cache d = new Cache(CacheConfig.of("L1D", 64, 16, 2).withPolicy(policy).withWritePolicy(writeBack, true));
        CachedDevice dev = new CachedDevice(backing, new CacheHierarchy(d, d, List.of(l2()), CacheHierarchy.fixedLatency(40)), 0x8000);
        for (int i = 0; i < offsets.size(); i++) {
            int off = offsets.get(i);
            if (i < values.size() && (values.get(i) & 1) == 0) {
                plain.write(off, 8, values.get(i));
                dev.write(off, 8, values.get(i));
            } else assertEquals(plain.read(off, 8), dev.read(off, 8));
        }
        assertTrue(dev.memoryCycles() >= offsets.size());
        assertEquals(backing.name(), dev.name());
        assertEquals(1024, dev.size());
    }

    @Property
    void readOnlyTrafficCausesNoWrites(@ForAll @Size(max = 300) List<@IntRange(max = 8191) Integer> addrs) {
        Cache i = l1("L1I"), d = l1("L1D"), l2 = l2();
        CacheHierarchy h = new CacheHierarchy(i, d, List.of(l2), CacheHierarchy.fixedLatency(40));
        for (int k = 0; k < addrs.size(); k++) h.access(k % 2 == 0 ? FETCH : READ, addrs.get(k));
        assertEquals(0, h.memoryWrites());
        for (Cache c : h.levels()) assertEquals(0, c.stats().writebacks() + c.stats().writes());
        assertEquals(addrs.size(), i.stats().accesses() + d.stats().accesses());
        assertEquals(i.stats().misses() + d.stats().misses(), l2.stats().accesses(), "every L1 miss looks up L2 once");
        assertEquals(l2.stats().misses(), h.memoryReads());
    }
}
