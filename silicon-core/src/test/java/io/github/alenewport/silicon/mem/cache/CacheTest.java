package io.github.alenewport.silicon.mem.cache;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;
import org.junit.jupiter.api.Test;

class CacheTest {
    /** One set of {@code ways} 4-byte lines: block number b lives at address 4b. */
    private static Cache fullyAssociative(int ways, ReplacementPolicy p) {
        return new Cache(CacheConfig.of("fa", 4L * ways, 4, ways).withPolicy(p));
    }

    private static int misses(Cache c, int... blocks) {
        int m = 0;
        for (int b : blocks) if (!c.access(4L * b, false).hit()) m++;
        return m;
    }

    private static final int[] BELADY = {1, 2, 3, 4, 1, 2, 5, 1, 2, 3, 4, 5};

    @Test
    void classicReferenceStringFaultCounts() {
        // Textbook page-replacement string with four frames: FIFO 10 faults, LRU 8.
        assertEquals(10, misses(fullyAssociative(4, ReplacementPolicy.FIFO), BELADY));
        assertEquals(8, misses(fullyAssociative(4, ReplacementPolicy.LRU), BELADY));
        Cache plru = fullyAssociative(4, ReplacementPolicy.PLRU);
        assertEquals(7, misses(plru, BELADY), "tree PLRU, hand-traced");
        for (int b : new int[] {4, 2, 5, 3}) assertTrue(plru.contains(4L * b));
        // Two frames thrash under every recency/age policy (random may keep a useful line by luck).
        for (ReplacementPolicy p : List.of(ReplacementPolicy.LRU, ReplacementPolicy.FIFO, ReplacementPolicy.PLRU))
            assertEquals(12, misses(fullyAssociative(2, p), BELADY), p.name());
    }

    @Test
    void victimChoiceDiffersByPolicy() {
        // A B C D A E: LRU evicts B, FIFO evicts A, tree PLRU evicts C.
        int[] seq = {0, 1, 2, 3, 0, 4};
        Cache lru = fullyAssociative(4, ReplacementPolicy.LRU), fifo = fullyAssociative(4, ReplacementPolicy.FIFO), plru = fullyAssociative(4, ReplacementPolicy.PLRU);
        misses(lru, seq);
        misses(fifo, seq);
        misses(plru, seq);
        assertFalse(lru.contains(4)); assertTrue(lru.contains(0));
        assertFalse(fifo.contains(0)); assertTrue(fifo.contains(4));
        assertFalse(plru.contains(8)); assertTrue(plru.contains(4));
    }

    @Test
    void directMappedConflictsAndSpatialLocality() {
        Cache c = new Cache(CacheConfig.of("dm", 16, 4, 1)); // 4 sets x 1 way x 4 B
        assertEquals(4, misses(c, 0, 4, 0, 4), "blocks 0 and 4 map to set 0");
        c.reset();
        assertEquals(4, misses(c, 0, 1, 2, 3, 0, 1, 2, 3), "compulsory misses only");
        assertTrue(c.access(3, false).hit(), "same line as address 0");
        assertEquals(new Cache.Stats(9, 0, 5, 0, 4, 0, 0), c.stats());
    }

    @Test
    void writeBackEvictsDirtyLines() {
        Cache c = new Cache(CacheConfig.of("wb", 8, 4, 1)); // 2 sets
        c.access(0, true);
        Cache.Result r = c.access(8, false); // same set, evicts dirty line 0
        assertFalse(r.hit());
        assertEquals(0, r.victimAddress());
        assertTrue(r.victimDirty());
        assertEquals(1, c.stats().writebacks());
        r = c.access(0, false); // evicts clean line 8
        assertEquals(8, r.victimAddress());
        assertFalse(r.victimDirty());
        assertEquals(2, c.stats().evictions());
    }

    @Test
    void writeThroughNeverDirtiesAndNoWriteAllocateSkipsFill() {
        Cache wt = new Cache(CacheConfig.of("wt", 64, 4, 2).withWritePolicy(false, true));
        wt.access(0, true);
        wt.access(0, true);
        assertEquals(0, wt.dirtyLines());
        assertEquals(1, wt.stats().writeHits());
        Cache nwa = new Cache(CacheConfig.of("nwa", 64, 4, 2).withWritePolicy(true, false));
        assertFalse(nwa.access(0, true).hit());
        assertFalse(nwa.contains(0));
        assertEquals(0, nwa.stats().fills());
        nwa.access(0, false);
        assertTrue(nwa.access(0, true).hit());
        assertEquals(1, nwa.dirtyLines());
    }

    @Test
    void lineStatesExposeTagDirtyAndAge() {
        Cache c = new Cache(CacheConfig.of("v", 32, 4, 2)); // 4 sets x 2 ways
        c.access(0x00, false);
        c.access(0x10, true); // set 0, tag 1
        List<Cache.LineState> s0 = c.set(0);
        assertEquals(new Cache.LineState(0, 0, true, false, 0, 1), s0.get(0));
        assertEquals(new Cache.LineState(0, 1, true, true, 1, 0), s0.get(1));
        assertFalse(c.set(1).get(0).valid());
        assertEquals(8, c.lines().size());
        assertThrows(IndexOutOfBoundsException.class, () -> c.set(4));
    }

    @Test
    void randomPolicyIsReproducibleFromSeed() {
        CacheConfig cfg = CacheConfig.of("r", 64, 4, 4).withPolicy(ReplacementPolicy.RANDOM).withSeed(42);
        Cache a = new Cache(cfg), b = new Cache(cfg);
        java.util.SplittableRandom addrs = new java.util.SplittableRandom(7);
        for (int i = 0; i < 2000; i++) {
            long addr = addrs.nextInt(512);
            assertEquals(a.access(addr, false), b.access(addr, false));
        }
        a.reset();
        assertEquals(0, a.validLines());
        assertEquals(0, a.stats().accesses());
    }

    @Test
    void impossibleGeometriesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> CacheConfig.of("x", 1000, 4, 1));
        assertThrows(IllegalArgumentException.class, () -> CacheConfig.of("x", 1024, 24, 1));
        assertThrows(IllegalArgumentException.class, () -> CacheConfig.of("x", 1024, 64, 3));
        assertThrows(IllegalArgumentException.class, () -> CacheConfig.of("x", 64, 64, 2), "smaller than one set");
        assertThrows(IllegalArgumentException.class, () -> CacheConfig.of("x", 0, 4, 1));
        assertThrows(IllegalArgumentException.class, () -> CacheConfig.of("x", 64, 4, 1).withLatency(-1));
        assertThrows(NullPointerException.class, () -> CacheConfig.of("x", 64, 4, 1).withPolicy(null));
        assertEquals(16, CacheConfig.of("ok", 1024, 16, 4).sets());
    }

    @Property
    void statisticsAreConserved(@ForAll @Size(max = 300) List<@IntRange(max = 1023) Integer> addrs,
                                @ForAll @Size(max = 300) List<Boolean> writes,
                                @ForAll ReplacementPolicy policy, @ForAll boolean writeBack, @ForAll boolean writeAllocate) {
        Cache c = new Cache(CacheConfig.of("p", 128, 8, 4).withPolicy(policy).withWritePolicy(writeBack, writeAllocate).withSeed(1));
        for (int i = 0; i < addrs.size(); i++) c.access(addrs.get(i), i < writes.size() && writes.get(i));
        Cache.Stats s = c.stats();
        assertEquals(addrs.size(), s.accesses());
        assertEquals(s.accesses(), s.hits() + s.misses());
        assertEquals(c.validLines(), s.fills() - s.evictions());
        assertTrue(s.writebacks() <= s.evictions());
        if (!writeBack) assertEquals(0, s.writebacks() + c.dirtyLines());
        for (Cache.LineState l : c.lines()) if (l.valid()) assertTrue(l.age() >= 0 && l.age() < 4);
    }

    @Property
    void readsNeverDirtyAnything(@ForAll @Size(max = 300) List<@IntRange(max = 4095) Integer> addrs, @ForAll ReplacementPolicy policy) {
        Cache c = new Cache(CacheConfig.of("ro", 256, 16, 2).withPolicy(policy));
        for (int a : addrs) assertFalse(c.access(a, false).victimDirty());
        assertEquals(0, c.dirtyLines());
        assertEquals(0, c.stats().writebacks());
    }
}
