package io.github.alenewport.silicon.machine;

import java.util.List;

/** Common view of every simulated processor, used by the debugger, UI and CLI. */
public interface Cpu {
    /** Architectural register as shown in inspectors. */
    record Register(String name, long value, int width) { }

    /** Short ISA identifier, such as {@code rv32im} or {@code nibble4}. */
    String isa();

    int xlen();

    long pc();

    void setPc(long pc);

    /** Executes exactly one instruction (or takes one trap). */
    void step();

    /** Guest clock cycles consumed so far according to this CPU's timing model. */
    long cycles();

    /** Instructions retired so far. */
    long instret();

    boolean isHalted();

    List<Register> registers();

    void reset(long pc);

    void addListener(ExecutionListener l);

    void removeListener(ExecutionListener l);
}
