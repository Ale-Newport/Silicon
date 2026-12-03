package io.github.alenewport.silicon.dev.riscv;

import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;
import io.github.alenewport.silicon.mem.MemoryAccessException;

/**
 * Core-local interruptor for one hart at the standard offsets: msip at 0x0, mtimecmp at 0x4000,
 * mtime at 0xBFF8. mtime advances by one per guest cycle. Registers accept aligned 4- or 8-byte
 * accesses (msip only 4); other offsets fault.
 */
public final class Clint implements Device, Stateful {
    public static final long SIZE = 0x1_0000, MSIP = 0x0, MTIMECMP = 0x4000, MTIME = 0xBFF8;

    /** An interrupt wire into the hart. */
    @FunctionalInterface
    public interface Line {
        void set(boolean level);
    }

    private final Line softwareLine, timerLine;
    private boolean msip, timerPending;
    private long mtime, mtimecmp;

    public Clint(Line softwareLine, Line timerLine) {
        this.softwareLine = softwareLine;
        this.timerLine = timerLine;
        reset();
    }

    @Override public String name() { return "clint"; }
    @Override public long size() { return SIZE; }

    public long mtime() { return mtime; }
    public long mtimecmp() { return mtimecmp; }

    /** Cycles until the timer interrupt fires (0 if pending), or -1 if mtimecmp is all ones (never). */
    public long cyclesUntilTimer() {
        if (timerPending) return 0;
        return mtimecmp == -1 ? -1 : mtimecmp - mtime;
    }

    @Override
    public long read(long offset, int size) {
        long reg = register(offset, size, false);
        long v = reg == MSIP ? (msip ? 1 : 0) : reg == MTIMECMP ? mtimecmp : mtime;
        return size == 8 ? v : (v >>> ((offset - reg) * 8)) & 0xFFFF_FFFFL;
    }

    @Override
    public void write(long offset, int size, long value) {
        long reg = register(offset, size, true);
        if (reg == MSIP) {
            msip = (value & 1) != 0;
            softwareLine.set(msip);
            return;
        }
        long old = reg == MTIMECMP ? mtimecmp : mtime;
        long v = size == 8 ? value : offset == reg ? (old & ~0xFFFF_FFFFL) | (value & 0xFFFF_FFFFL) : (value << 32) | (old & 0xFFFF_FFFFL);
        if (reg == MTIMECMP) mtimecmp = v;
        else mtime = v;
        updateTimer();
    }

    private long register(long offset, int size, boolean write) {
        if ((offset & (size - 1)) != 0 || size < 4) throw new MemoryAccessException(offset, write, "CLINT needs aligned 4/8-byte access");
        if (offset == MSIP && size == 4) return MSIP;
        if (offset >= MTIMECMP && offset < MTIMECMP + 8) return MTIMECMP;
        if (offset >= MTIME && offset < MTIME + 8) return MTIME;
        throw new MemoryAccessException(offset, write, "no CLINT register");
    }

    @Override
    public void tick(long cycles) {
        mtime += cycles;
        if (!timerPending) updateTimer();
    }

    private void updateTimer() {
        boolean pending = Long.compareUnsigned(mtime, mtimecmp) >= 0;
        if (pending != timerPending) {
            timerPending = pending;
            timerLine.set(pending);
        }
    }

    private record ClintState(boolean msip, boolean timerPending, long mtime, long mtimecmp) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 40; }
    }

    @Override public State saveState(State previous) { return new ClintState(msip, timerPending, mtime, mtimecmp); }

    /** Restores the registers and drives both interrupt lines to the restored levels. */
    @Override
    public void restoreState(State state) {
        ClintState s = Stateful.cast(state, ClintState.class);
        msip = s.msip;
        timerPending = s.timerPending;
        mtime = s.mtime;
        mtimecmp = s.mtimecmp;
        softwareLine.set(msip);
        timerLine.set(timerPending);
    }

    @Override
    public void reset() {
        mtime = 0;
        mtimecmp = -1; // no timer interrupt until software programs one
        msip = false;
        timerPending = false;
        softwareLine.set(false);
        timerLine.set(false);
    }
}
