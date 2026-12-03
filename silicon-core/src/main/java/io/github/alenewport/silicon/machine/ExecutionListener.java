package io.github.alenewport.silicon.machine;

/** Receives every retired instruction; used by tracing, pipeline timing and performance models. */
@FunctionalInterface
public interface ExecutionListener {
    /**
     * @param pc        address of the instruction
     * @param raw       instruction bits
     * @param nextPc    address of the next instruction actually executed
     * @param memAddr   effective data address, or -1 if none
     * @param memSize   bytes accessed (0 if none)
     * @param memWrite  true for stores
     */
    record Retired(long pc, long raw, long nextPc, long memAddr, int memSize, boolean memWrite) { }

    void retired(Retired r);
}
