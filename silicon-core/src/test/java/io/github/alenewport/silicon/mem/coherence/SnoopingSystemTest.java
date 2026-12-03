package io.github.alenewport.silicon.mem.coherence;

import static io.github.alenewport.silicon.mem.coherence.SnoopingSystem.BusTransaction.*;
import static io.github.alenewport.silicon.mem.coherence.SnoopingSystem.State.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.mem.coherence.SnoopingSystem.Protocol;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;
import org.junit.jupiter.api.Test;

class SnoopingSystemTest {
    private static final long X = 0x100;

    @Test
    void textbookMesiSequence() {
        SnoopingSystem s = new SnoopingSystem(Protocol.MESI, 3, 4, 2, 32);
        s.read(0, X);
        assertEquals(BUS_RD, s.lastTransaction());
        assertEquals(EXCLUSIVE, s.state(0, X));
        s.read(1, X);
        assertEquals(SHARED, s.state(0, X));
        assertEquals(SHARED, s.state(1, X));
        s.write(0, X, 1);
        assertEquals(BUS_UPGR, s.lastTransaction());
        assertEquals(MODIFIED, s.state(0, X));
        assertEquals(INVALID, s.state(1, X));
        assertEquals(0, s.memoryWord(X), "write-back: memory is stale");
        assertEquals(1, s.read(1, X), "owner flushes the dirty line");
        assertEquals(SHARED, s.state(0, X));
        assertEquals(1, s.memoryWord(X));
        s.write(2, X + 8, 2);
        assertEquals(BUS_RDX, s.lastTransaction());
        assertEquals(INVALID, s.state(0, X));
        assertEquals(INVALID, s.state(1, X));
        assertEquals(2, s.read(2, X + 8));
        assertEquals(1, s.read(2, X));
        assertEquals(NONE, s.lastTransaction());
        assertEquals(new SnoopingSystem.Stats(5, 2, 3, 3, 1, 1, 1, 3, 1, 3, 0), s.stats());
        s.checkInvariants();
    }

    @Test
    void exclusiveStateSavesTheUpgrade() {
        SnoopingSystem mesi = new SnoopingSystem(Protocol.MESI, 2, 4, 1, 16), msi = new SnoopingSystem(Protocol.MSI, 2, 4, 1, 16);
        for (SnoopingSystem s : List.of(mesi, msi)) {
            s.read(0, X);
            s.write(0, X, 7);
        }
        assertEquals(NONE, mesi.lastTransaction(), "E -> M silently");
        assertEquals(BUS_UPGR, msi.lastTransaction());
        assertEquals(1, mesi.stats().busTransactions());
        assertEquals(2, msi.stats().busTransactions());
        assertEquals(INVALID, msi.state(1, X), "other core never involved");
    }

    @Test
    void evictingModifiedLineWritesBack() {
        SnoopingSystem s = new SnoopingSystem(Protocol.MESI, 1, 2, 1, 16); // set = bit 4
        s.write(0, 0x00, 5);
        s.write(0, 0x20, 6); // same set, evicts 0x00
        assertEquals(1, s.stats().writebacks());
        assertEquals(5, s.memoryWord(0x00));
        assertEquals(INVALID, s.state(0, 0x00));
        s.read(0, 0x40); // evicts modified 0x20
        assertEquals(6, s.memoryWord(0x20));
        s.read(0, 0x00); // evicts clean 0x40 silently
        assertEquals(2, s.stats().writebacks());
        List<SnoopingSystem.LineView> lines = s.lines(0);
        assertEquals(2, lines.size());
        assertEquals(new SnoopingSystem.LineView(0, 0, 0, EXCLUSIVE, 0, List.of(5L, 0L)), lines.get(0));
        assertEquals(INVALID, lines.get(1).state());
        s.reset();
        assertEquals(0, s.memoryWord(0));
        assertEquals(0, s.stats().reads());
    }

    @Test
    void badArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new SnoopingSystem(Protocol.MESI, 0, 4, 1, 16));
        assertThrows(IllegalArgumentException.class, () -> new SnoopingSystem(Protocol.MESI, 2, 3, 1, 16));
        assertThrows(IllegalArgumentException.class, () -> new SnoopingSystem(Protocol.MESI, 2, 4, 0, 16));
        assertThrows(IllegalArgumentException.class, () -> new SnoopingSystem(Protocol.MESI, 2, 4, 1, 4));
        SnoopingSystem s = new SnoopingSystem(Protocol.MSI, 2, 4, 1, 16);
        assertThrows(IndexOutOfBoundsException.class, () -> s.read(2, 0));
        assertThrows(IllegalArgumentException.class, () -> s.read(0, 4));
        assertThrows(IllegalArgumentException.class, () -> s.write(0, -8, 1));
    }

    /** Op encoding: core = op % 4, word = (op / 4) % 12, write if bit 7 set. */
    @Property(tries = 300)
    void randomInterleavingsStayCoherentAndSequentiallyConsistent(
            @ForAll @Size(max = 400) List<@IntRange(max = 255) Integer> ops, @ForAll Protocol protocol,
            @ForAll @IntRange(min = 1, max = 2) int ways) {
        SnoopingSystem s = new SnoopingSystem(protocol, 4, 2, ways, 16);
        Map<Long, Long> reference = new HashMap<>();
        long value = 0;
        for (int op : ops) {
            int core = op % 4;
            long addr = (long) ((op / 4) % 12) * 8;
            if ((op & 128) != 0) {
                s.write(core, addr, ++value);
                reference.put(addr, value);
                assertEquals(MODIFIED, s.state(core, addr));
            } else assertEquals(reference.getOrDefault(addr, 0L), s.read(core, addr), "read must see the latest write");
            s.checkInvariants();
        }
        SnoopingSystem.Stats st = s.stats();
        assertEquals(ops.size(), st.reads() + st.writes());
        assertEquals(st.busRd() + st.busRdX(), st.reads() + st.writes() - st.hits(), "every miss uses the bus once");
        assertEquals(st.flushes(), st.cacheToCache());
    }
}
