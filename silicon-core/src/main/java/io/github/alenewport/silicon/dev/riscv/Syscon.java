package io.github.alenewport.silicon.dev.riscv;

import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;
import io.github.alenewport.silicon.mem.MemoryAccessException;

/**
 * Power-off device using the SiFive "test finisher" encoding at offset 0 (32-bit writes):
 * {@code 0x5555} powers off with exit code 0, {@code 0x3333 | code << 16} powers off with
 * {@code code}. Other values are ignored. Reads return 0.
 */
public final class Syscon implements Device, Stateful {
    public static final long SIZE = 0x1000;
    public static final int PASS = 0x5555, FAIL = 0x3333;

    private final Runnable onPowerOff;
    private boolean poweredOff;
    private int exitCode;

    public Syscon(Runnable onPowerOff) { this.onPowerOff = onPowerOff; }

    @Override public String name() { return "syscon"; }
    @Override public long size() { return SIZE; }

    public boolean isPoweredOff() { return poweredOff; }
    public int exitCode() { return exitCode; }

    @Override
    public long read(long offset, int size) {
        check(offset, size, false);
        return 0;
    }

    @Override
    public void write(long offset, int size, long value) {
        check(offset, size, true);
        int v = (int) value;
        int kind = v & 0xFFFF;
        if (kind != PASS && kind != FAIL) return;
        exitCode = kind == PASS ? 0 : v >>> 16;
        poweredOff = true;
        onPowerOff.run();
    }

    private record SysconState(boolean poweredOff, int exitCode) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 24; }
    }

    /** Power state and exit code; the CPU's halted flag is saved by the CPU. */
    @Override public State saveState(State previous) { return new SysconState(poweredOff, exitCode); }

    @Override
    public void restoreState(State state) {
        SysconState s = Stateful.cast(state, SysconState.class);
        poweredOff = s.poweredOff;
        exitCode = s.exitCode;
    }

    private static void check(long offset, int size, boolean write) {
        if (offset != 0 || size != 4) throw new MemoryAccessException(offset, write, "syscon has one 32-bit register at offset 0");
    }

    @Override
    public void reset() {
        poweredOff = false;
        exitCode = 0;
    }
}
