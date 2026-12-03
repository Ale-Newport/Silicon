package io.github.alenewport.silicon.perf.branch;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class BranchPredictorTest {
    private static final long PC = 0x100, BACK = 0xF0, FWD = 0x200;

    /** Runs {@code loops} executions of a backward loop branch taken {@code n - 1} times then not taken; returns mispredictions. */
    private static long loop(BranchPredictor p, int loops, int n) {
        for (int l = 0; l < loops; l++) for (int i = 0; i < n; i++) p.update(PC, BACK, i < n - 1);
        return p.mispredictions();
    }

    @Test
    void loopBranchMispredictionsPerPredictor() {
        assertEquals(45, loop(BranchPredictor.staticNotTaken(), 5, 10));
        assertEquals(5, loop(BranchPredictor.btfn(), 5, 10), "exit only");
        assertEquals(10, loop(BranchPredictor.oneBit(64), 5, 10), "exit and re-entry");
        assertEquals(6, loop(BranchPredictor.twoBit(64), 5, 10), "warm-up then exit only");
        BranchPredictor two = BranchPredictor.twoBit(64);
        loop(two, 5, 10);
        assertEquals(50, two.predictions());
        assertEquals(0.88, two.accuracy(), 1e-12);
    }

    @Test
    void gshareLearnsLoopExitWithEnoughHistory() {
        BranchPredictor g = BranchPredictor.gshare(12);
        long warm = loop(g, 10, 10);
        assertEquals(warm, loop(g, 10, 10), "no mispredictions once trained");
        BranchPredictor shortHistory = BranchPredictor.gshare(8);
        long w8 = loop(shortHistory, 10, 10);
        // 8 bits of all-taken history precede both the 9th taken and the exit: one counter sees T,N each loop
        // and oscillates between weakly not-taken and weakly taken, missing both.
        assertEquals(w8 + 20, loop(shortHistory, 10, 10));
    }

    @Test
    void alternatingPatternDefeatsCountersButNotGshare() {
        BranchPredictor one = BranchPredictor.oneBit(16), two = BranchPredictor.twoBit(16), g = BranchPredictor.gshare(4);
        for (int i = 0; i < 100; i++) for (BranchPredictor p : new BranchPredictor[] {one, two, g}) p.update(PC, FWD, i % 2 == 0);
        assertEquals(100, one.mispredictions());
        assertEquals(100, two.mispredictions());
        assertTrue(g.mispredictions() <= 4, "warm-up only: " + g.mispredictions());
        assertEquals(0, BranchPredictor.btfn().mispredictions());
    }

    @Test
    void predictIsPureAndResetRestoresInitialState() {
        BranchPredictor p = BranchPredictor.twoBit(4);
        assertFalse(p.predict(PC, FWD));
        assertEquals(0, p.predictions());
        assertEquals(1.0, p.accuracy());
        p.update(PC, FWD, true);
        assertTrue(p.predict(PC, FWD));
        assertTrue(p.predict(PC + 16, FWD), "4 entries: pc 0x110 aliases 0x100");
        p.reset();
        assertFalse(p.predict(PC, FWD));
        assertTrue(BranchPredictor.btfn().predict(PC, BACK));
        assertFalse(BranchPredictor.btfn().predict(PC, FWD));
        assertEquals("gshare (6 history bits)", BranchPredictor.gshare(6).name());
        assertEquals(BranchPredictor.Kind.ONE_BIT, BranchPredictor.oneBit(1).kind());
    }

    @Test
    void invalidSizesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> BranchPredictor.twoBit(100));
        assertThrows(IllegalArgumentException.class, () -> BranchPredictor.oneBit(0));
        assertThrows(IllegalArgumentException.class, () -> BranchPredictor.gshare(0));
        assertThrows(IllegalArgumentException.class, () -> BranchPredictor.gshare(25));
        assertThrows(IllegalArgumentException.class, () -> new Btb(12));
    }

    @Test
    void btbStoresTargetsByFullPc() {
        Btb b = new Btb(4);
        assertEquals(-1, b.lookup(0x100));
        b.update(0x100, 0x80);
        assertEquals(0x80, b.lookup(0x100));
        b.update(0x110, 0x40); // same index, replaces
        assertEquals(-1, b.lookup(0x100));
        assertEquals(0x40, b.lookup(0x110));
        assertEquals(4, b.lookups());
        assertEquals(2, b.hits());
        b.reset();
        assertEquals(-1, b.lookup(0x110));
        assertEquals(4, b.entries());
    }
}
