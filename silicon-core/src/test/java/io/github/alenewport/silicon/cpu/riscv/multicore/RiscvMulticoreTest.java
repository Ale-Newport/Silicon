package io.github.alenewport.silicon.cpu.riscv.multicore;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cpu.riscv.Prog;
import io.github.alenewport.silicon.mem.coherence.SnoopingSystem;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class RiscvMulticoreTest {
    static final int A0 = 10, S1 = 9, S2 = 18, S3 = 19, S4 = 20, S5 = 21, S6 = 22, S0 = 8;
    static final int T0 = 5, T1 = 6, T2 = 7, T3 = 28, T4 = 29, T5 = 30, T6 = 31;
    static final int MHARTID = 0xF14;
    static final long SHARED = 0x8002_0000L;
    static final int[] HARTS = {1, 2, 3, 4, 8}, QUANTA = {1, 2, 7, 64, 1000};

    private static int amoadd(int rd, int rs1, int rs2) { return amo(0, 2, rd, rs1, rs2); }

    /** Powers off through syscon, then parks; used by the hart that finishes a program. */
    private static Prog powerOff(Prog p) { return p.li(T0, 0x10_0000).li(T1, 0x5555).emit(sw(T1, T0, 0)); }

    private static Prog park(Prog p) { return p.label("park").emit(WFI).to("park", o -> jal(0, o)); }

    private record Run(int harts, int quantum, long result, long cycles, SnoopingSystem.Stats stats) { }

    private static Run run(Prog p, int harts, int quantum, Consumer<RiscvMulticore> setup, long resultAddr) {
        RiscvMulticore m = new RiscvMulticore(32, 1 << 20, harts, quantum);
        m.loadBinary(p.bytes());
        m.bus().store(SHARED + 0x800, 4, harts); // every program reads the hart count here
        setup.accept(m);
        assertEquals(RiscvMulticore.StopReason.HALTED, m.run(50_000_000), harts + " harts, quantum " + quantum);
        m.coherence().checkInvariants();
        long cycles = 0;
        for (int h = 0; h < harts; h++) cycles = Math.max(cycles, m.hart(h).cycles());
        return new Run(harts, quantum, m.bus().load(resultAddr, 4), cycles, m.coherence().stats());
    }

    /** Runs every hart count and quantum twice; checks the result and that both runs are identical. */
    private static void forAll(Prog p, Consumer<RiscvMulticore> setup, long resultAddr, java.util.function.IntToLongFunction expected,
                               Consumer<Run> check) {
        for (int n : HARTS)
            for (int q : QUANTA) {
                Run a = run(p, n, q, setup, resultAddr), b = run(p, n, q, setup, resultAddr);
                assertEquals(expected.applyAsLong(n), a.result, n + " harts, quantum " + q);
                assertEquals(a, b, "deterministic");
                check.accept(a);
            }
    }

    @Test
    void parallelArraySumWithAmoadd() {
        // Hart h sums elements h, h+n, h+2n, ... and adds its partial sum to TOTAL with amoadd.w; hart 0
        // waits until every hart has incremented DONE, then powers off.
        Prog p = new Prog().emit(csrrs(A0, MHARTID, 0)).li(S0, 0x8001_0000).li(S1, (int) SHARED).li(T0, (int) SHARED + 0x800).emit(lw(S2, T0, 0))
                .emit(addi(S3, 0, 256), addi(T0, A0, 0), addi(T2, 0, 0), slli(S4, S2, 2), slli(T1, A0, 2), add(T1, T1, S0))
                .label("loop").to("done", o -> bge(T0, S3, o))
                .emit(lw(T3, T1, 0), add(T2, T2, T3), add(T1, T1, S4), add(T0, T0, S2)).to("loop", o -> jal(0, o))
                .label("done").emit(amoadd(0, S1, T2), addi(T4, 0, 1), addi(T5, S1, 0x40), amoadd(0, T5, T4))
                .to("park", o -> bne(A0, 0, o))
                .label("wait").emit(lw(T6, S1, 0x40)).to("wait", o -> bne(T6, S2, o));
        park(powerOff(p));
        Consumer<RiscvMulticore> fill = m -> { for (int i = 0; i < 256; i++) m.bus().store(0x8001_0000L + 4L * i, 4, i + 1); };
        forAll(p, fill, SHARED, n -> 256 * 257 / 2, r -> {
            if (r.harts > 1) assertTrue(r.stats.invalidations() > 0, "the shared total and counter move between caches");
        });
        Run one = run(p, 1, 1, fill, SHARED), four = run(p, 4, 1, fill, SHARED);
        assertTrue(four.cycles < one.cycles, "four harts finish sooner: " + four.cycles + " vs " + one.cycles);
    }

    private static Prog spinlockProgram(boolean locked) {
        // LOCK at SHARED, COUNTER at +0x100, DONE at +0x200; each hart increments COUNTER 50 times with a
        // plain load/add/store, inside an LR/SC spinlock when locked.
        Prog p = new Prog().emit(csrrs(A0, MHARTID, 0)).li(S1, (int) SHARED).li(T0, (int) SHARED + 0x800).emit(lw(S2, T0, 0))
                .emit(addi(S5, S1, 0x100), addi(S6, S1, 0x200), addi(S3, 0, 50))
                .label("again");
        if (locked)
            p.label("acquire").emit(lrW(T0, S1)).to("acquire", o -> bne(T0, 0, o))
                    .emit(addi(T1, 0, 1), scW(T2, S1, T1)).to("acquire", o -> bne(T2, 0, o)).emit(FENCE);
        p.emit(lw(T3, S5, 0), addi(T3, T3, 1), addi(0, 0, 0), addi(0, 0, 0), sw(T3, S5, 0));
        if (locked) p.emit(FENCE, sw(0, S1, 0));
        p.emit(addi(S3, S3, -1)).to("again", o -> bne(S3, 0, o))
                .emit(addi(T4, 0, 1), amoadd(0, S6, T4)).to("park", o -> bne(A0, 0, o))
                .label("wait").emit(lw(T6, S6, 0)).to("wait", o -> bne(T6, S2, o));
        return park(powerOff(p));
    }

    @Test
    void spinlockWithLrScProtectsASharedCounter() {
        forAll(spinlockProgram(true), m -> { }, SHARED + 0x100, n -> 50L * n, r -> {
            if (r.harts > 1) {
                assertTrue(r.stats.invalidations() > 0);
                assertTrue(r.stats.cacheToCache() > 0, "the lock line is passed between harts");
            } else assertEquals(0, r.stats.invalidations());
        });
    }

    @Test
    void withoutTheLockFineGrainedInterleavingLosesUpdates() {
        Run racy = run(spinlockProgram(false), 4, 1, m -> { }, SHARED + 0x100);
        assertTrue(racy.result < 200, "lost updates: " + racy.result);
        assertEquals(racy, run(spinlockProgram(false), 4, 1, m -> { }, SHARED + 0x100), "the race is deterministic");
        assertEquals(200, run(spinlockProgram(false), 4, 1000, m -> { }, SHARED + 0x100).result, "a long quantum hides it");
    }

    @Test
    void producerConsumerChainPassesAValueThroughEveryHart() {
        // Hart 0 produces 7; hart h waits for its flag, computes v * 3 + h and hands it on; the last hart
        // stores the result and powers off. Flags and values each live on their own cache line.
        Prog p = new Prog().emit(csrrs(A0, MHARTID, 0)).li(S1, (int) SHARED).li(S2, (int) SHARED + 0x1000)
                .li(T0, (int) SHARED + 0x800).emit(lw(S3, T0, 0), addi(S6, S3, -1))
                .emit(slli(T0, A0, 6), add(S4, S1, T0), add(S5, S2, T0))
                .to("consumer", o -> bne(A0, 0, o)).emit(addi(T1, 0, 7)).to("produce", o -> jal(0, o))
                .label("consumer").label("wait").emit(lw(T2, S4, 0)).to("wait", o -> beq(T2, 0, o))
                .emit(FENCE, lw(T1, S5, 0), addi(T3, 0, 3), mul(T1, T1, T3), add(T1, T1, A0))
                .label("produce").to("last", o -> beq(A0, S6, o))
                .emit(sw(T1, S5, 64), FENCE, addi(T2, 0, 1), sw(T2, S4, 64)).to("park", o -> jal(0, o))
                .label("last").li(T0, (int) SHARED + 0x2000).emit(sw(T1, T0, 0));
        park(powerOff(p));
        forAll(p, m -> { }, SHARED + 0x2000, n -> {
            long v = 7;
            for (int h = 1; h < n; h++) v = v * 3 + h;
            return v;
        }, r -> { });
    }

    @Test
    void storesFromAnotherHartBreakReservations() {
        for (int off : new int[] {4, 8}) {
            // hart 0: lr.w; three nops; sc.w; stores the SC result. hart 1 stores to SHARED + off meanwhile.
            Prog p = new Prog().emit(csrrs(A0, MHARTID, 0)).li(S1, (int) SHARED).to("h1", o -> bne(A0, 0, o))
                    .emit(lrW(T0, S1), addi(0, 0, 0), addi(0, 0, 0), addi(0, 0, 0), scW(T1, S1, T2), sw(T1, S1, 0x10));
            powerOff(p).label("h1").emit(addi(T3, 0, 5), sw(T3, S1, off));
            park(p);
            RiscvMulticore m = new RiscvMulticore(32, 1 << 20, 2, 1);
            m.loadBinary(p.bytes());
            assertEquals(RiscvMulticore.StopReason.HALTED, m.run(1000));
            assertEquals(off == 4 ? 1 : 0, m.bus().load(SHARED + 0x10, 4), "SC fails only when the store hits the granule");
        }
    }

    @Test
    void softwareInterruptWakesASleepingHart() {
        // hart 1 sleeps with machine software interrupts enabled; hart 0 sets its msip; the handler powers off.
        Prog p = new Prog().emit(csrrs(A0, MHARTID, 0)).to("h1", o -> bne(A0, 0, o))
                .li(T0, 0x0200_0004).emit(addi(T1, 0, 1), sw(T1, T0, 0)).label("spin").to("spin", o -> jal(0, o))
                .label("h1").emit(auipc(T0, 0)).to("handler", o -> addi(T0, T0, o + 4)).emit(csrrw(0, 0x305, T0))
                .emit(addi(T0, 0, 8), csrrs(0, 0x304, T0), csrrsi(0, 0x300, 8));
        park(p).label("handler").li(T0, (int) SHARED).emit(sw(A0, T0, 0));
        powerOff(p);
        RiscvMulticore m = new RiscvMulticore(32, 1 << 20, 2, 4);
        m.loadBinary(p.bytes());
        assertEquals(RiscvMulticore.StopReason.HALTED, m.run(10_000));
        assertEquals(1, m.bus().load(SHARED, 4), "the handler ran on hart 1");
        assertEquals(0, m.hart(0).readCsr(0xF14));
        assertEquals(1, m.hart(1).readCsr(0xF14));
    }

    @Test
    void allHartsAsleepWithNothingToWakeThemIsIdle() {
        Prog p = park(new Prog());
        RiscvMulticore m = new RiscvMulticore(32, 1 << 16, 3, 5);
        m.loadBinary(p.bytes());
        assertEquals(RiscvMulticore.StopReason.WFI_IDLE, m.run(1000));
        assertThrows(IllegalArgumentException.class, () -> new RiscvMulticore(32, 1 << 16, 9, 1));
    }
}
