package io.github.alenewport.silicon.perf.lab;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import io.github.alenewport.silicon.cpu.riscv.Prog;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;
import io.github.alenewport.silicon.mem.cache.CacheConfig;
import io.github.alenewport.silicon.perf.PerfReport;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.lab.LabConfig.Model;
import io.github.alenewport.silicon.perf.lab.PerfLab.Axis;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class PerfLabTest {
    private static final int A0 = 10, A1 = 11, S0 = 8, T0 = 5, T1 = 6;

    /** {@code passes} times: load {@code words} words starting at 0x8001_0000, {@code stride} bytes apart; then power off. */
    private static Supplier<RiscvMachine> walk(int words, int stride, int passes) {
        if (stride >= 2048) throw new IllegalArgumentException("stride must fit an addi immediate");
        Prog p = new Prog().emit(addi(S0, 0, passes))
                .label("outer").li(A0, 0x8001_0000).li(A1, words)
                .label("inner").emit(lw(T0, A0, 0), addi(A0, A0, stride), addi(A1, A1, -1)).to("inner", o -> bne(A1, 0, o))
                .emit(addi(S0, S0, -1)).to("outer", o -> bne(S0, 0, o))
                .li(T0, 0x10_0000).li(T1, 0x5555).emit(sw(T1, T0, 0));
        byte[] image = p.bytes();
        return () -> {
            RiscvMachine m = new RiscvMachine(32, 1 << 20);
            m.loadBinary(image);
            return m;
        };
    }

    private static PerfReport.CacheLevel l1d(PerfLab.Result r) { return r.report().caches().get(1); }

    @Test
    void stridedWalkMissRatesFollowLineSize() {
        LabConfig cfg = LabConfig.DEFAULT.withMemory(LabConfig.DEFAULT.memory().withL1d(CacheConfig.of("L1D", 1024, 16, 2)));
        for (int stride : new int[] {4, 8, 16, 64}) {
            PerfLab.Result r = PerfLab.run(walk(512, stride, 1), cfg);
            assertEquals(RiscvMachine.StopReason.HALTED, r.stop());
            long expectedMisses = 512L * Math.min(stride, 16) / 16 + 1; // one miss per 16-byte line, plus the syscon store
            assertEquals(513, l1d(r).accesses());
            assertEquals(expectedMisses, l1d(r).misses(), "stride " + stride);
        }
    }

    @Test
    void loopBranchAccuracyPerPredictor() {
        int n = 200;
        PerfLab.SweepResult s = PerfLab.sweep(walk(n, 4, 1), LabConfig.DEFAULT, List.of(new Axis<>("predictor",
                List.of(BranchPredictor.Kind.STATIC_NOT_TAKEN, BranchPredictor.Kind.STATIC_BTFN, BranchPredictor.Kind.ONE_BIT,
                        BranchPredictor.Kind.TWO_BIT), (c, k) -> c.withBranch(new LabConfig.Branch(k, 256, 64)))));
        long[] mispredicted = {n - 1, 2, 2, 2}; // inner loop taken n-1 times; the outer branch falls through once
        for (int i = 0; i < 4; i++) {
            assertEquals(mispredicted[i], s.guest().get(i, "mispredictions"), s.guest().get(i, "predictor").toString());
            assertEquals(1 - mispredicted[i] / (double) (n + 1), (double) s.guest().get(i, "branchAccuracy"), 1e-12);
        }
        assertEquals("STATIC_NOT_TAKEN", s.guest().get(0, "predictor"));
    }

    @Test
    void cacheGeometrySweepIsDeterministicAndExportable() {
        // 4 KiB walked twice with 64-byte lines: an 8 KiB L1D keeps it, a 1 KiB one thrashes.
        List<Axis<?>> axes = List.of(
                new Axis<Integer>("l1dBytes", List.of(1024, 8192),
                        (c, v) -> c.withMemory(c.memory().withL1d(CacheConfig.of("L1D", v, 64, c.memory().l1d().ways())))),
                new Axis<Integer>("l1dWays", List.of(1, 4),
                        (c, v) -> c.withMemory(c.memory().withL1d(CacheConfig.of("L1D", c.memory().l1d().sizeBytes(), 64, v)))));
        PerfLab.SweepResult a = PerfLab.sweep(walk(1024, 4, 2), LabConfig.DEFAULT, axes);
        PerfLab.SweepResult b = PerfLab.sweep(walk(1024, 4, 2), LabConfig.DEFAULT, axes);
        assertEquals(a.guest(), b.guest(), "guest results are deterministic");
        assertEquals(a.guest().toCsv(), b.guest().toCsv());
        Table t = a.guest();
        assertEquals(4, t.rows().size());
        for (int i = 0; i < 4; i++) {
            long misses = (int) t.get(i, "l1dBytes") == 8192 ? 64 + 1 : 2 * 64 + 1;
            assertEquals(misses, l1d(a.runs().get(i)).misses(), "row " + t.rows().get(i));
            assertEquals(1 - misses / 2049.0, (double) t.get(i, "l1dHitRate"), 1e-12);
        }
        assertTrue((long) t.get(0, "cycles") > (long) t.get(3, "cycles"), "the small cache is slower");
        assertTrue(t.toCsv().startsWith("l1dBytes,l1dWays,model,stop,instructions,cycles,ipc,"));
        assertEquals(4, JsonParser.parseString(t.toJson()).getAsJsonArray().size());
        assertEquals(List.of("l1dBytes", "l1dWays", "wallMillis", "hostMips", "heapMiB"), a.host().columns(), "host numbers are separate");
        assertTrue(a.runs().get(0).host().wallNanos() > 0 && a.runs().get(0).host().heapUsedBytes() > 0);
    }

    @Test
    void forwardingAndModelSweep() {
        PerfLab.SweepResult s = PerfLab.sweep(walk(300, 4, 1), LabConfig.DEFAULT, List.of(
                new Axis<>("model", List.of(Model.IN_ORDER, Model.SUPERSCALAR, Model.OUT_OF_ORDER), (c, m) -> c.withCore(c.core().withModel(m))),
                new Axis<>("forwarding", List.of(true, false), (c, f) -> c.withCore(c.core().withForwarding(f)))));
        Table t = s.guest();
        assertTrue((long) t.get(1, "cycles") > (long) t.get(0, "cycles"), "in-order without forwarding is slower");
        assertEquals(t.get(2, "cycles"), t.get(3, "cycles"), "only the in-order model forwards or not");
        for (int i = 0; i < 6; i++) assertEquals(s.runs().get(0).instructions(), t.get(i, "instructions"));
        assertFalse(s.runs().get(2).report().fuUtilization().isEmpty());
        assertFalse(s.runs().get(4).report().fuUtilization().isEmpty());
        assertTrue((double) t.get(0, "energyPicojoules") > 0);
    }

    @Test
    void tlbMissesAddWalkPenaltiesAndClockGivesSeconds() {
        LabConfig cfg = LabConfig.DEFAULT.withMemory(LabConfig.DEFAULT.memory().withTlb(16, 4, 30)).withClockHz(2e9);
        PerfLab.Result r = PerfLab.run(walk(256, 1024, 1), cfg); // four loads per page
        assertEquals(66, r.tlb().misses(), "64 data pages, the code page and the syscon page");
        assertEquals(66 * 30, r.tlbStallCycles());
        assertEquals(r.report().cycles() + 66 * 30, r.totalCycles());
        assertEquals(r.totalCycles() / 2e9, r.guestSeconds(), 1e-18);
        PerfLab.Result none = PerfLab.run(walk(256, 1024, 1), LabConfig.DEFAULT.withMemory(LabConfig.DEFAULT.memory().withTlb(0, 1, 0)));
        assertNull(none.tlb());
        assertEquals(none.report().cycles(), none.totalCycles());
    }

    @Test
    void runsWithoutCaches() {
        LabConfig cfg = LabConfig.DEFAULT.withMemory(new LabConfig.Memory(null, null, null, 0, 0, 1, 0));
        PerfLab.SweepResult s = PerfLab.sweep(walk(10, 4, 1), cfg, List.of(new Axis<>("clock", List.of(1e8), (c, hz) -> c.withClockHz(hz))));
        assertNull(s.guest().get(0, "l1dHitRate"));
        assertTrue(s.guest().toCsv().contains(",,"), "missing values are empty CSV cells");
        assertThrows(IllegalArgumentException.class, () -> new LabConfig.Memory(null, CacheConfig.of("x", 1024, 64, 1), null, 0, 0, 1, 0));
    }
}
