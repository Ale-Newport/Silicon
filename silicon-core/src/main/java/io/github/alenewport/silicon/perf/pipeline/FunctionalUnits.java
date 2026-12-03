package io.github.alenewport.silicon.perf.pipeline;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Execution resources of the superscalar and out-of-order models: unit counts and latencies (cycles
 * from issue until a dependent instruction may issue). ALU, memory and multiply units are fully
 * pipelined; dividers are not. Branches, jumps and other instructions use ALUs.
 */
public record FunctionalUnits(int alu, int mem, int mul, int div,
                              int aluLatency, int loadLatency, int storeLatency, int mulLatency, int divLatency) {
    public enum Type { ALU, MEM, MUL, DIV }

    /** Two ALUs, one memory port, one multiplier (3 cycles), one divider (20 cycles), 2-cycle loads. */
    public static final FunctionalUnits DEFAULT = new FunctionalUnits(2, 1, 1, 1, 1, 2, 1, 3, 20);

    public FunctionalUnits {
        if (alu < 1 || mem < 1 || mul < 1 || div < 1) throw new IllegalArgumentException("every unit type needs at least one unit");
        if (aluLatency < 1 || loadLatency < 1 || storeLatency < 1 || mulLatency < 1 || divLatency < 1)
            throw new IllegalArgumentException("latencies must be >= 1");
    }

    public static Type typeOf(Insn.Kind k) {
        return switch (k) {
            case LOAD, STORE -> Type.MEM;
            case MUL -> Type.MUL;
            case DIV -> Type.DIV;
            default -> Type.ALU;
        };
    }

    public int count(Type t) {
        return switch (t) {
            case ALU -> alu;
            case MEM -> mem;
            case MUL -> mul;
            case DIV -> div;
        };
    }

    public int latency(Insn.Kind k) {
        return switch (k) {
            case LOAD -> loadLatency;
            case STORE -> storeLatency;
            case MUL -> mulLatency;
            case DIV -> divLatency;
            default -> aluLatency;
        };
    }

    /** Busy unit-cycles over available unit-cycles, per type. */
    Map<String, Double> utilization(long[] busy, long cycles) {
        Map<String, Double> out = new LinkedHashMap<>();
        for (Type t : Type.values()) out.put(t.name(), cycles == 0 ? 0 : (double) busy[t.ordinal()] / ((double) count(t) * cycles));
        return out;
    }
}
