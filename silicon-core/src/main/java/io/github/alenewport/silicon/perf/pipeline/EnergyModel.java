package io.github.alenewport.silicon.perf.pipeline;

import io.github.alenewport.silicon.perf.PerfReport;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-event energy coefficients in picojoules. The estimate is a weighted event count, not a
 * circuit-level model: it is only as good as the coefficients, which are order-of-magnitude values.
 *
 * @param alu                 integer ALU operation (also used for branches, jumps and other instructions)
 * @param mul                 integer multiply
 * @param div                 integer divide
 * @param memOp               address generation for a load or store (the array access is charged per cache level)
 * @param instructionOverhead per instruction: register file, pipeline latches and control, excluding the I-cache array
 * @param l1                  one L1 (instruction or data) access
 * @param l2                  one L2 access
 * @param l3                  one access to L3 or any deeper cache level
 * @param dram                one main-memory line access
 * @param staticPerCycle      leakage per cycle (0 = not modelled)
 */
public record EnergyModel(double alu, double mul, double div, double memOp, double instructionOverhead,
                          double l1, double l2, double l3, double dram, double staticPerCycle) {
    /**
     * Coefficients after M. Horowitz, "Computing's energy problem (and what we can do about it)",
     * ISSCC 2014 (45 nm, 0.9 V): 32-bit add 0.1 pJ, 32-bit multiply 3.1 pJ, 32 KiB SRAM read 20 pJ,
     * 1 MiB SRAM read 100 pJ, DRAM 1.3-2.6 nJ per 64-bit access, about 70 pJ per instruction on a
     * simple core of which roughly 25 pJ is the I-cache. Not from that source, illustrative only:
     * divide (10x multiply), L3 (300 pJ) and charging one DRAM line access as 2 nJ.
     */
    public static final EnergyModel HOROWITZ_45NM = new EnergyModel(0.1, 3.1, 31, 0.1, 45, 20, 100, 300, 2000, 0);

    public EnergyModel {
        for (double d : new double[] {alu, mul, div, memOp, instructionOverhead, l1, l2, l3, dram, staticPerCycle})
            if (!(d >= 0) || Double.isInfinite(d)) throw new IllegalArgumentException("energy coefficients must be finite and >= 0");
    }

    /** Weighted sum of the given event counts, broken down into core, cache levels, DRAM and static. */
    public PerfReport.Energy estimate(Map<Insn.Kind, Long> mix, long cycles, long l1Accesses, long l2Accesses, long l3Accesses, long dramAccesses) {
        double core = 0;
        for (var e : mix.entrySet()) {
            double op = switch (e.getKey()) {
                case MUL -> mul;
                case DIV -> div;
                case LOAD, STORE -> memOp;
                default -> alu;
            };
            core += e.getValue() * (op + instructionOverhead);
        }
        Map<String, Double> parts = new LinkedHashMap<>();
        parts.put("core", core);
        parts.put("L1", l1Accesses * l1);
        parts.put("L2", l2Accesses * l2);
        parts.put("L3", l3Accesses * l3);
        parts.put("DRAM", dramAccesses * dram);
        parts.put("static", cycles * staticPerCycle);
        return new PerfReport.Energy(parts.values().stream().mapToDouble(Double::doubleValue).sum(), parts);
    }
}
