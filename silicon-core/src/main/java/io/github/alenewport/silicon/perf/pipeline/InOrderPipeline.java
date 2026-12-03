package io.github.alenewport.silicon.perf.pipeline;

import io.github.alenewport.silicon.mem.cache.CacheHierarchy;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.branch.Btb;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Classic five-stage in-order pipeline (IF ID EX MEM WB), one instruction per stage, computed per
 * instruction from the previous one's stage times. The first instruction is fetched in cycle 0.
 *
 * <ul>
 *   <li>Registers are written in the first half of WB and read in the second half of ID. Every
 *       source is needed at the start of EX, except branches and JALR resolved in ID, which need
 *       them in ID. With forwarding, ALU, multiply, divide and jump results are available after EX
 *       and load results after MEM (so a load followed by a dependent instruction stalls 1 cycle).
 *   <li>Without a BTB-supplied target, a taken JAL redirects fetch at the end of ID; a mispredicted
 *       branch, a JALR with no correct BTB target, or a trap redirects at the end of the
 *       configured resolution stage.
 *   <li>Multiply and divide occupy EX for their latency and are not pipelined.
 *   <li>With a unified memory port, a fetch cannot overlap the MEM cycles of an older load or store.
 *   <li>Cache latency beyond one cycle extends IF (instruction) or MEM (data); misses are blocking.
 * </ul>
 */
public final class InOrderPipeline extends PipelineModel {
    public enum Stage { IF, ID, EX, MEM, WB }

    private static final String LETTERS = "FDXMW";

    /**
     * @param branchResolve stage at whose end branches (and JALR) are resolved: ID, EX or MEM
     * @param diagramLimit  how many instruction timings to keep for {@link #timings()}
     */
    public record Config(boolean forwarding, Stage branchResolve, boolean unifiedMemoryPort, int mulLatency, int divLatency, int diagramLimit) {
        /** Forwarding, branches resolved in EX, separate instruction and data ports, single-cycle multiply and divide. */
        public static final Config CLASSIC = new Config(true, Stage.EX, false, 1, 1, 10_000);

        public Config {
            Objects.requireNonNull(branchResolve, "branchResolve");
            if (branchResolve == Stage.IF || branchResolve == Stage.WB) throw new IllegalArgumentException("branches resolve in ID, EX or MEM");
            if (mulLatency < 1 || divLatency < 1) throw new IllegalArgumentException("multiply/divide latency must be >= 1");
            if (diagramLimit < 0) throw new IllegalArgumentException("diagramLimit must be >= 0");
        }

        public Config withForwarding(boolean f) { return new Config(f, branchResolve, unifiedMemoryPort, mulLatency, divLatency, diagramLimit); }
        public Config withBranchResolve(Stage s) { return new Config(forwarding, s, unifiedMemoryPort, mulLatency, divLatency, diagramLimit); }
        public Config withUnifiedMemoryPort(boolean u) { return new Config(forwarding, branchResolve, u, mulLatency, divLatency, diagramLimit); }
        public Config withMulDivLatency(int mul, int div) { return new Config(forwarding, branchResolve, unifiedMemoryPort, mul, div, diagramLimit); }
    }

    /**
     * One instruction's path through the pipeline. {@code stages} has one character per cycle
     * starting at {@code fetchCycle}: the stage letter (F D X M W) while working in that stage, '-'
     * while stalled in it. {@code squashedBefore} is the number of wrong-path fetch cycles that were
     * flushed just before this instruction was fetched.
     */
    public record Timing(long pc, long raw, Insn.Kind kind, long fetchCycle, String stages, int squashedBefore) {
        public long start(Stage s) { return fetchCycle + stages.indexOf(LETTERS.charAt(s.ordinal())); }
    }

    private final Config cfg;
    private final List<Timing> timings = new ArrayList<>();
    private final long[] regMem = new long[32], regWb = new long[32];
    private final boolean[] regLoad = new boolean[32];
    private final long[][] memBusy = new long[3][]; // MEM intervals of the last three instructions (null if none)
    private long[] prev;
    private long controlFloor, cycles;

    public InOrderPipeline(Config cfg, BranchPredictor predictor, Btb btb, CacheHierarchy memory) {
        super(predictor, btb, memory);
        this.cfg = Objects.requireNonNull(cfg, "cfg");
        java.util.Arrays.fill(regMem, Long.MIN_VALUE / 4);
        java.util.Arrays.fill(regWb, Long.MIN_VALUE / 4);
    }

    @Override public String name() { return "in-order 5-stage"; }
    @Override public long cycles() { return cycles; }
    public Config config() { return cfg; }

    /** Timings of the first {@code diagramLimit} instructions. */
    public List<Timing> timings() { return Collections.unmodifiableList(timings); }

    @Override
    protected void step(Insn in, Retired r, Redirect redirect, int fetchStall, int dataStall) {
        final int IF = 0, ID = 1, EX = 2, MEM = 3, WB = 4;
        long[] t = new long[5];
        int[] dur = {1 + fetchStall, 1, switch (in.kind()) {
            case MUL -> cfg.mulLatency();
            case DIV -> cfg.divLatency();
            default -> 1;
        }, 1 + dataStall, 1};
        boolean[] own = new boolean[5];
        StallCause[] why = new StallCause[5]; // binding hazard when !own; null = occupancy by the previous instruction

        long natural = prev == null ? 0 : prev[ID], f = natural;
        if (controlFloor > f) {
            f = controlFloor;
            why[IF] = StallCause.CONTROL;
        }
        int squashed = (int) (f - natural);
        for (boolean moved = cfg.unifiedMemoryPort(); moved; ) {
            moved = false;
            for (long[] iv : memBusy)
                if (iv != null && f < iv[1] && f + dur[IF] > iv[0]) {
                    f = iv[1];
                    why[IF] = StallCause.STRUCTURAL;
                    moved = true;
                }
        }
        t[IF] = f;
        for (int s = ID; s <= WB; s++) {
            t[s] = t[s - 1] + dur[s - 1];
            own[s] = true;
            long occupied = prev == null ? 0 : s == WB ? prev[WB] + 1 : prev[s + 1];
            if (occupied > t[s]) {
                t[s] = occupied;
                own[s] = false;
            }
            if (s == EX) {
                boolean readsInId = cfg.forwarding() && cfg.branchResolve() == Stage.ID
                        && (in.kind() == Insn.Kind.BRANCH || in.kind() == Insn.Kind.JALR);
                for (int src : new int[] {in.rs1(), in.rs2()}) {
                    if (src == 0) continue;
                    long need = cfg.forwarding() ? (regLoad[src] ? regWb[src] : regMem[src]) + (readsInId ? 1 : 0) : regWb[src] + 1;
                    if (need > t[EX]) {
                        t[EX] = need;
                        own[EX] = false;
                        why[EX] = cfg.forwarding() && regLoad[src] ? StallCause.LOAD_USE : StallCause.RAW;
                    }
                }
            }
        }

        attribute(t, dur, own, why);
        if (in.rd() != 0) {
            regMem[in.rd()] = t[MEM];
            regWb[in.rd()] = t[WB];
            regLoad[in.rd()] = in.kind() == Insn.Kind.LOAD;
        }
        memBusy[0] = memBusy[1];
        memBusy[1] = memBusy[2];
        memBusy[2] = in.isMemory() ? new long[] {t[MEM], t[MEM] + dur[MEM]} : null;
        controlFloor = switch (redirect) {
            case NONE, TAKEN -> 0;
            case DECODE -> t[EX];
            case RESOLVE -> t[cfg.branchResolve().ordinal() + 1];
        };
        cycles = t[WB] + 1;
        prev = t;
        if (timings.size() < cfg.diagramLimit()) timings.add(new Timing(r.pc(), r.raw(), in.kind(), t[IF], row(t, dur), squashed));
    }

    /**
     * Charges this instruction's writeback delay beyond the previous one's (its new stall cycles) to
     * causes: walking back from WB through stages bound by the instruction's own progress, extra
     * cycles spent in IF, EX and MEM count as ICACHE, MUL_DIV and DCACHE; the rest goes to the
     * hazard that bound the first stage not reached by its own progress.
     */
    private void attribute(long[] t, int[] dur, boolean[] own, StallCause[] why) {
        long rem = prev == null ? t[4] - 4 : t[4] - prev[4] - 1;
        int s = 4;
        while (rem > 0 && own[s]) {
            int p = s - 1;
            StallCause c = p == 0 ? StallCause.ICACHE : p == 2 ? StallCause.MUL_DIV : p == 3 ? StallCause.DCACHE : null;
            long take = c == null ? 0 : Math.min(rem, dur[p] - 1);
            if (take > 0) {
                stalls.merge(c, take, Long::sum);
                rem -= take;
            }
            s = p;
        }
        if (rem > 0 && why[s] != null) stalls.merge(why[s], rem, Long::sum);
    }

    private static String row(long[] t, int[] dur) {
        StringBuilder sb = new StringBuilder();
        for (int s = 0; s < 5; s++) {
            long end = s == 4 ? t[4] + 1 : t[s + 1];
            for (long c = t[s]; c < end; c++) sb.append(c < t[s] + dur[s] ? LETTERS.charAt(s) : '-');
        }
        return sb.toString();
    }

    /** Text pipeline diagram of the recorded timings; squashed wrong-path fetch cycles are drawn as '*'. */
    public String diagram() {
        StringBuilder sb = new StringBuilder();
        for (Timing x : timings) {
            String label = String.format("%08x %-6s ", x.pc(), x.kind());
            if (x.squashedBefore() > 0)
                sb.append(" ".repeat(label.length() - 11)).append("(squashed) ").append(" ".repeat((int) (x.fetchCycle() - x.squashedBefore())))
                        .append("*".repeat(x.squashedBefore())).append('\n');
            sb.append(label).append(" ".repeat((int) x.fetchCycle())).append(x.stages()).append('\n');
        }
        return sb.toString();
    }
}
