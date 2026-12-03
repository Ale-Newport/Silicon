package io.github.alenewport.silicon.dev;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.MemoryAccessException;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class PlicTest {
    static final long BASE = 0x0C00_0000L;
    final Plic plic = new Plic("plic");
    final Bus bus = new Bus().map(BASE, plic);

    void w(long off, long v) { bus.store(BASE + off, 4, v); }
    long r(long off) { return bus.load(BASE + off, 4); }
    long claimReg(int ctx) { return Plic.CONTEXT_BASE + ctx * Plic.CONTEXT_STRIDE + 4; }

    @Test
    void claimCompleteCycleThroughMmio() {
        w(4 * 5, 3);
        w(Plic.ENABLE_BASE, 1 << 5);
        assertFalse(plic.interruptPending(0));
        IrqLine line = plic.line(5);
        line.set(true);
        assertEquals(1 << 5, r(Plic.PENDING));
        assertTrue(plic.interruptPending(0));
        assertFalse(plic.interruptPending(1), "not enabled for S-mode");
        assertEquals(5, r(claimReg(0)));
        assertFalse(plic.interruptPending(0), "claimed source is not pending");
        assertEquals(0, r(claimReg(0)), "nothing left to claim");
        w(claimReg(0), 5); // complete while line still high: pending again
        assertTrue(plic.interruptPending(0));
        assertEquals(5, r(claimReg(0)));
        line.set(false);
        w(claimReg(0), 5);
        assertFalse(plic.interruptPending(0));
        assertEquals(0, r(Plic.PENDING));
    }

    @Test
    void priorityThresholdAndTieBreak() {
        for (int s : new int[] {3, 7, 9}) {
            plic.setLevel(s, true);
            w(Plic.ENABLE_BASE + Plic.ENABLE_STRIDE, r(Plic.ENABLE_BASE + Plic.ENABLE_STRIDE) | 1L << s);
        }
        w(4 * 3, 2);
        w(4 * 7, 6);
        w(4 * 9, 6);
        w(Plic.CONTEXT_BASE + Plic.CONTEXT_STRIDE, 6); // threshold 6 masks everything
        assertFalse(plic.interruptPending(1));
        w(Plic.CONTEXT_BASE + Plic.CONTEXT_STRIDE, 1);
        assertEquals(7, r(claimReg(1)), "equal priority: lowest id wins");
        assertEquals(9, r(claimReg(1)));
        assertEquals(3, r(claimReg(1)));
        assertEquals(0, r(claimReg(1)));
    }

    @Test
    void priorityZeroNeverInterruptsAndRegistersMask() {
        plic.setLevel(1, true);
        w(Plic.ENABLE_BASE, 0xFFFF_FFFFL);
        assertEquals(0xFFFF_FFFEL, r(Plic.ENABLE_BASE), "source 0 does not exist");
        assertFalse(plic.interruptPending(0));
        w(4, 0xFF);
        assertEquals(7, r(4));
        w(0, 5);
        assertEquals(0, r(0), "source 0 priority is hardwired to zero");
        w(Plic.PENDING, 0); // read-only
        assertEquals(2, r(Plic.PENDING));
        w(claimReg(0), 1234); // bogus completion ignored
        assertEquals(1, r(claimReg(0)));
    }

    @Test
    void refusesNonWordAccessAndBadArguments() {
        assertThrows(MemoryAccessException.class, () -> bus.load(BASE + 2, 4));
        assertThrows(MemoryAccessException.class, () -> bus.load(BASE, 1));
        assertThrows(IllegalArgumentException.class, () -> plic.line(0));
        assertThrows(IllegalArgumentException.class, () -> plic.line(32));
        assertThrows(IllegalArgumentException.class, () -> new Plic("x", 0));
        assertEquals(0x202000, plic.size());
        assertEquals(0x200000 + 4 * 0x1000, new Plic("p4", 4).size());
    }

    @Test
    void versionChangesOnlyWithState() {
        int v = plic.version();
        plic.setLevel(3, false);
        assertEquals(v, plic.version(), "an unchanged level is not a change");
        plic.setLevel(3, true);
        assertNotEquals(v, v = plic.version());
        w(4 * 3, 1);
        assertNotEquals(v, v = plic.version());
        plic.claim(0);
        assertEquals(v, plic.version(), "nothing enabled, nothing claimed");
        w(Plic.ENABLE_BASE, 1 << 3);
        v = plic.version();
        assertEquals(3, plic.claim(0));
        assertNotEquals(v, v = plic.version());
        plic.complete(3);
        assertNotEquals(v, plic.version());
    }

    @Test
    void resetClearsConfigurationButKeepsLevels() {
        w(4 * 2, 1);
        w(Plic.ENABLE_BASE, 1 << 2);
        plic.setLevel(2, true);
        assertEquals(2, plic.claim(0));
        bus.reset();
        assertEquals(0, r(8));
        assertEquals(1 << 2, plic.pending());
        assertFalse(plic.interruptPending(0));
    }

    @Property
    void claimAlwaysReturnsHighestEligible(@ForAll int levels, @ForAll int enables, @ForAll long prioSeed,
                                           @ForAll @IntRange(max = 7) int threshold) {
        Plic p = new Plic("p");
        int[] prio = new int[32];
        for (int s = 1; s < 32; s++) {
            prio[s] = (int) (prioSeed >>> (2 * s) & 7);
            p.write(4L * s, 4, prio[s]);
            p.setLevel(s, (levels >>> s & 1) != 0);
        }
        p.write(Plic.ENABLE_BASE, 4, enables);
        p.write(Plic.CONTEXT_BASE, 4, threshold);
        int expect = 0;
        for (int s = 1; s < 32; s++)
            if ((enables >>> s & 1) != 0 && (levels >>> s & 1) != 0 && prio[s] > threshold && (expect == 0 || prio[s] > prio[expect]))
                expect = s;
        assertEquals(expect != 0, p.interruptPending(0));
        assertEquals(expect, p.claim(0));
    }
}
