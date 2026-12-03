package io.github.alenewport.silicon.gpu;

import java.util.function.IntConsumer;
import java.util.stream.IntStream;

/**
 * Runs shader invocations the way the modelled hardware would: invocations are grouped into waves
 * of {@code lanes}, wave w runs on compute unit {@code w % units}, a wave costs as many cycles as
 * its longest lane (lanes run in lockstep), and units run concurrently, so a job costs the busiest
 * unit's total.
 *
 * <p>Waves are processed in batches of {@link #BATCH_WAVES}. Within a batch every invocation sees
 * VRAM as it was before the batch; its stores are logged and applied after the batch in
 * invocation order, so the last writer wins. Because batching does not depend on the execution
 * mode, sequential and parallel runs produce identical memory, counters and cycle counts.
 */
final class ComputeUnits {
    static final int BATCH_WAVES = 64;

    @FunctionalInterface
    interface Kernel {
        /** Sets up and runs invocation {@code index} on {@code lane} (already reset). */
        void run(int index, Shader.Lane lane);
    }

    final int units, lanes;
    boolean parallel;
    long instructions, faults;

    ComputeUnits(int units, int lanes) {
        this.units = units;
        this.lanes = lanes;
    }

    /** Runs invocations 0..n-1 and returns the modelled cycle count. */
    long run(int n, Kernel kernel, int[] vram) {
        long[] busy = new long[units], instr = new long[units], fault = new long[units];
        Shader.Lane[] lane = new Shader.Lane[units];
        for (int c = 0; c < units; c++) lane[c] = new Shader.Lane();
        Shader.StoreLog[] logs = new Shader.StoreLog[BATCH_WAVES];
        for (int i = 0; i < BATCH_WAVES; i++) logs[i] = new Shader.StoreLog();
        int waves = Math.ceilDiv(n, lanes);
        for (int first = 0; first < waves; first += BATCH_WAVES) {
            int from = first, to = Math.min(waves, first + BATCH_WAVES);
            IntConsumer unit = c -> {
                Shader.Lane l = lane[c];
                for (int w = from + Math.floorMod(c - from, units); w < to; w += units) {
                    l.log = logs[w - from];
                    int longest = 0;
                    for (int i = w * lanes, end = Math.min(n, i + lanes); i < end; i++) {
                        l.reset();
                        kernel.run(i, l);
                        longest = Math.max(longest, l.steps);
                        instr[c] += l.steps;
                        fault[c] += l.faults;
                    }
                    busy[c] += longest;
                }
            };
            if (parallel) IntStream.range(0, units).parallel().forEach(unit);
            else for (int c = 0; c < units; c++) unit.accept(c);
            for (int w = 0; w < to - from; w++) logs[w].applyTo(vram);
        }
        long cycles = 0;
        for (int c = 0; c < units; c++) {
            cycles = Math.max(cycles, busy[c]);
            instructions += instr[c];
            faults += fault[c];
        }
        return cycles;
    }
}
