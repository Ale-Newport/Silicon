package io.github.alenewport.silicon.cpu.riscv;

/** Exception and interrupt cause codes (mcause/scause without the interrupt bit). */
public final class Cause {
    private Cause() { }

    public static final int INSTRUCTION_MISALIGNED = 0, INSTRUCTION_ACCESS_FAULT = 1, ILLEGAL_INSTRUCTION = 2, BREAKPOINT = 3;
    public static final int LOAD_MISALIGNED = 4, LOAD_ACCESS_FAULT = 5, STORE_MISALIGNED = 6, STORE_ACCESS_FAULT = 7;
    public static final int ECALL_FROM_U = 8, ECALL_FROM_S = 9, ECALL_FROM_M = 11;
    public static final int INSTRUCTION_PAGE_FAULT = 12, LOAD_PAGE_FAULT = 13, STORE_PAGE_FAULT = 15;

    public static final int SUPERVISOR_SOFTWARE = 1, MACHINE_SOFTWARE = 3, SUPERVISOR_TIMER = 5, MACHINE_TIMER = 7;
    public static final int SUPERVISOR_EXTERNAL = 9, MACHINE_EXTERNAL = 11;
}
