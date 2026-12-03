package io.github.alenewport.silicon.perf.pipeline;

/** Why an instruction was delayed. Not every model uses every cause. */
public enum StallCause {
    /** Waiting for a register produced by an earlier non-load (or any producer without forwarding). */
    RAW,
    /** Waiting for a register produced by an immediately preceding load, with forwarding. */
    LOAD_USE,
    /** Wrong-path fetch squashed after a mispredicted or late-resolved control transfer. */
    CONTROL,
    /** A shared resource (memory port, functional unit) was busy. */
    STRUCTURAL,
    /** Extra execute cycles of a multi-cycle multiply or divide. */
    MUL_DIV,
    /** Instruction fetch latency beyond one cycle. */
    ICACHE,
    /** Data access latency beyond one cycle. */
    DCACHE,
    /** Dispatch blocked because the reorder buffer was full. */
    ROB_FULL,
    /** Dispatch blocked because the issue window was full. */
    WINDOW_FULL
}
