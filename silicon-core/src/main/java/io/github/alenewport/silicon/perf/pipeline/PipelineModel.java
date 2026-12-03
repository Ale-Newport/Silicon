package io.github.alenewport.silicon.perf.pipeline;

import io.github.alenewport.silicon.machine.ExecutionListener;
import io.github.alenewport.silicon.mem.cache.Cache;
import io.github.alenewport.silicon.mem.cache.CacheHierarchy;
import io.github.alenewport.silicon.perf.PerfReport;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import io.github.alenewport.silicon.perf.branch.Btb;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Trace-driven timing model fed by retired instructions (attach it to a CPU as an
 * {@link ExecutionListener}). The trace holds only the correct path, so wrong-path fetch after a
 * misprediction is modelled as bubbles. Shared parts: decoding, the instruction mix, branch
 * prediction with an optional BTB, and optional cache-hierarchy latencies, where any latency beyond
 * one cycle becomes a stall.
 *
 * <p>Give each model its own predictor, BTB and hierarchy: they are trained and counted as the
 * model consumes the trace.
 */
public abstract sealed class PipelineModel implements ExecutionListener permits InOrderPipeline, SuperscalarPipeline, OutOfOrderPipeline {
    /** How the front end learned the next PC after an instruction. */
    public enum Redirect {
        /** Sequential, as predicted. */
        NONE,
        /** Taken, and the BTB supplied the right target at fetch. */
        TAKEN,
        /** Taken jump or correctly predicted taken branch whose target was only known at decode. */
        DECODE,
        /** Direction or indirect target mispredicted (or a trap): known only when the instruction resolves. */
        RESOLVE
    }

    protected final BranchPredictor predictor;
    protected final Btb btb;
    protected final CacheHierarchy memory;
    protected final EnumMap<StallCause, Long> stalls = new EnumMap<>(StallCause.class);
    private final EnumMap<Insn.Kind, Long> mix = new EnumMap<>(Insn.Kind.class);
    private long instructions, memoryOps, redirects;

    /** @param btb and {@code memory} may be null (no BTB; no cache timing, every access takes one cycle) */
    protected PipelineModel(BranchPredictor predictor, Btb btb, CacheHierarchy memory) {
        this.predictor = Objects.requireNonNull(predictor, "predictor");
        this.btb = btb;
        this.memory = memory;
        for (StallCause c : StallCause.values()) stalls.put(c, 0L);
    }

    @Override
    public final void retired(Retired r) {
        Insn in = Insn.decode(r.pc(), r.raw());
        instructions++;
        mix.merge(in.kind(), 1L, Long::sum);
        int fetchStall = memory == null ? 0 : Math.max(0, memory.access(CacheHierarchy.Kind.FETCH, r.pc()) - 1);
        int dataStall = 0;
        if (r.memSize() > 0) {
            memoryOps++;
            if (memory != null)
                dataStall = Math.max(0, memory.access(r.memWrite() ? CacheHierarchy.Kind.WRITE : CacheHierarchy.Kind.READ, r.memAddr()) - 1);
        }
        Redirect red = control(in, r);
        if (red == Redirect.DECODE || red == Redirect.RESOLVE) redirects++;
        step(in, r, red, fetchStall, dataStall);
    }

    private Redirect control(Insn in, Retired r) {
        boolean taken = r.nextPc() != r.pc() + in.length();
        Insn.Kind k = in.kind();
        if (k != Insn.Kind.BRANCH && k != Insn.Kind.JAL && k != Insn.Kind.JALR) return taken ? Redirect.RESOLVE : Redirect.NONE;
        long btbTarget = btb == null ? -1 : btb.lookup(r.pc());
        Redirect red;
        if (k == Insn.Kind.BRANCH) {
            boolean predicted = predictor.predict(r.pc(), in.target());
            predictor.update(r.pc(), in.target(), taken);
            red = predicted != taken ? Redirect.RESOLVE : !taken ? Redirect.NONE : btbTarget == r.nextPc() ? Redirect.TAKEN : Redirect.DECODE;
        } else if (!taken) red = Redirect.NONE;
        else if (btbTarget == r.nextPc()) red = Redirect.TAKEN;
        else red = k == Insn.Kind.JAL ? Redirect.DECODE : Redirect.RESOLVE;
        if (taken && btb != null) btb.update(r.pc(), r.nextPc());
        return red;
    }

    /** Advances the model by one instruction. Stalls are cycles beyond one for the fetch and the data access. */
    protected abstract void step(Insn in, Retired r, Redirect redirect, int fetchStall, int dataStall);

    /** Cycles elapsed until the last instruction so far completed. */
    public abstract long cycles();

    public abstract String name();

    public long instructions() { return instructions; }

    public Map<StallCause, Long> stallCycles() { return new EnumMap<>(stalls); }

    /** Busy fraction per functional-unit type; empty for models without unit limits. */
    protected Map<String, Double> fuUtilization() { return Map.of(); }

    public PerfReport report() { return report(EnergyModel.HOROWITZ_45NM); }

    public PerfReport report(EnergyModel energy) {
        Map<String, Long> mixOut = new LinkedHashMap<>(), stallOut = new LinkedHashMap<>();
        mix.forEach((k, v) -> mixOut.put(k.name(), v));
        stalls.forEach((k, v) -> stallOut.put(k.name(), v));
        List<PerfReport.CacheLevel> levels = new ArrayList<>();
        PerfReport.Memory mem = null;
        long l1 = instructions + memoryOps, l2 = 0, l3 = 0, dram = 0;
        if (memory != null) {
            for (Cache c : memory.levels()) levels.add(PerfReport.CacheLevel.of(c.config().name(), c.stats()));
            l1 = memory.l1i().stats().accesses() + (memory.l1d() == memory.l1i() ? 0 : memory.l1d().stats().accesses());
            List<Cache> lower = memory.lower();
            for (int i = 0; i < lower.size(); i++) {
                if (i == 0) l2 += lower.get(i).stats().accesses();
                else l3 += lower.get(i).stats().accesses();
            }
            dram = memory.memoryReads() + memory.memoryWrites();
            mem = new PerfReport.Memory(memory.accesses(), memory.totalLatency(), memory.averageLatency(), memory.memoryReads(), memory.memoryWrites());
        }
        PerfReport.Branch branch = new PerfReport.Branch(predictor.name(), predictor.predictions(), predictor.mispredictions(), predictor.accuracy(), redirects);
        return PerfReport.of(name(), cycles(), instructions, mixOut, stallOut, branch, levels, mem, fuUtilization(),
                energy.estimate(mix, cycles(), l1, l2, l3, dram));
    }
}
