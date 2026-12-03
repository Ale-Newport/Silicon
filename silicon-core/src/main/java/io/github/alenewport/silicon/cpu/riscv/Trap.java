package io.github.alenewport.silicon.cpu.riscv;

/** A synchronous exception raised while executing one instruction; caught by {@link RiscvCpu#step()}. */
final class Trap extends RuntimeException {
    final int cause;
    final long tval;

    Trap(int cause, long tval) {
        super(null, null, false, false); // control flow, not an error: skip the stack trace
        this.cause = cause;
        this.tval = tval;
    }
}
