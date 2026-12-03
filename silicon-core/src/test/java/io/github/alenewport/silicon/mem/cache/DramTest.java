package io.github.alenewport.silicon.mem.cache;

import static io.github.alenewport.silicon.mem.cache.Dram.RowOutcome.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.mem.cache.MemoryController.Completion;
import io.github.alenewport.silicon.mem.cache.MemoryController.Request;
import java.util.List;
import org.junit.jupiter.api.Test;

class DramTest {
    // 2 banks x 1 KiB rows: bank = bit 10, row = bits 11 and up. Empty 22, hit 12, conflict 32 cycles.
    private static final Dram.Config CFG = new Dram.Config(2, 1024, 10, 10, 10, 2);

    @Test
    void rowBufferHitEmptyAndConflictLatencies() {
        Dram d = new Dram(CFG);
        assertEquals(22, d.access(0, false), "bank 0 closed");
        assertEquals(12, d.access(64, false), "same row");
        assertEquals(22, d.access(1024, true), "bank 1 closed");
        assertEquals(32, d.access(2048, false), "bank 0, row 1: conflict");
        assertEquals(1, d.openRow(0));
        assertEquals(0, d.openRow(1));
        assertEquals(2, d.count(EMPTY));
        assertEquals(1, d.count(HIT));
        assertEquals(1, d.count(CONFLICT));
        assertEquals(3, d.reads());
        assertEquals(1, d.writes());
        d.reset();
        assertEquals(-1, d.openRow(0));
        assertEquals(EMPTY, d.classify(0));
    }

    @Test
    void dramPlugsIntoHierarchy() {
        Dram d = new Dram(CFG);
        Cache c = new Cache(CacheConfig.of("L1D", 64, 16, 1));
        CacheHierarchy h = new CacheHierarchy(c, c, List.of(), d);
        assertEquals(23, h.access(CacheHierarchy.Kind.READ, 0));
        assertEquals(13, h.access(CacheHierarchy.Kind.READ, 16), "row hit");
    }

    @Test
    void frFcfsServesRowHitsFirst() {
        List<Request> reqs = List.of(new Request(0, false, 0), new Request(2048, false, 0), new Request(64, false, 0));
        List<Completion> fcfs = new MemoryController(new Dram(CFG), MemoryController.Policy.FCFS).run(reqs);
        assertEquals(List.of(0L, 2048L, 64L), fcfs.stream().map(c -> c.request().address()).toList());
        assertEquals(List.of(EMPTY, CONFLICT, CONFLICT), fcfs.stream().map(Completion::outcome).toList());
        assertEquals(86, fcfs.getLast().finish());

        List<Completion> fr = new MemoryController(new Dram(CFG), MemoryController.Policy.FR_FCFS).run(reqs);
        assertEquals(List.of(0L, 64L, 2048L), fr.stream().map(c -> c.request().address()).toList());
        assertEquals(List.of(EMPTY, HIT, CONFLICT), fr.stream().map(Completion::outcome).toList());
        assertEquals(66, fr.getLast().finish());
        assertEquals((22 + 34 + 66) / 3.0, MemoryController.averageLatency(fr));
    }

    @Test
    void idleChannelWaitsForArrivals() {
        List<Completion> done = new MemoryController(new Dram(CFG), MemoryController.Policy.FR_FCFS)
                .run(List.of(new Request(0, false, 100), new Request(64, true, 5)));
        assertEquals(5, done.get(0).start());
        assertEquals(27, done.get(0).finish());
        assertEquals(100, done.get(1).start());
        assertEquals(12, done.get(1).latency());
        assertEquals(0, MemoryController.averageLatency(List.of()));
    }

    @Test
    void invalidConfigurationsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Dram.Config(3, 1024, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Dram.Config(4, 1000, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Dram.Config(4, 1024, -1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Request(0, false, -1));
        assertThrows(NullPointerException.class, () -> new MemoryController(new Dram(CFG), null));
        assertEquals(42 + 10, Dram.Config.DDR4_LIKE.latency(HIT));
    }
}
