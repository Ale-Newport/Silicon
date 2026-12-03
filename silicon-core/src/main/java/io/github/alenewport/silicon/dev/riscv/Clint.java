package io.github.alenewport.silicon.dev.riscv;

import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;
import io.github.alenewport.silicon.mem.MemoryAccessException;

/**
 * Core-local interruptor for one or more harts at the standard offsets: msip for hart h at
 * {@code 0x0 + 4h}, mtimecmp for hart h at {@code 0x4000 + 8h}, the shared mtime at 0xBFF8. mtime
 * advances by one per guest cycle. Registers accept aligned 4- or 8-byte accesses (msip only 4);
 * other offsets fault.
 */
public final class Clint implements Device, Stateful {
    public static final long SIZE = 0x1_0000, MSIP = 0x0, MTIMECMP = 0x4000, MTIME = 0xBFF8;
    public static final int MAX_HARTS = 4095;

    /** An interrupt wire into the hart. */
    @FunctionalInterface
    public interface Line {
        void set(boolean level);
    }

    private final Line[] softwareLines, timerLines;
    private final boolean[] msip, timerPending;
    private final long[] mtimecmp;
    private long mtime;

    /** A CLINT for one hart. */
    public Clint(Line softwareLine, Line timerLine) { this(new Line[] {softwareLine}, new Line[] {timerLine}); }

    /** A CLINT for {@code softwareLines.length} harts; element h of each array is hart h's wire. */
    public Clint(Line[] softwareLines, Line[] timerLines) {
        int n = softwareLines.length;
        if (n < 1 || n > MAX_HARTS || timerLines.length != n) throw new IllegalArgumentException("need 1.." + MAX_HARTS + " pairs of lines");
        this.softwareLines = softwareLines.clone();
        this.timerLines = timerLines.clone();
        msip = new boolean[n];
        timerPending = new boolean[n];
        mtimecmp = new long[n];
        reset();
    }

    @Override public String name() { return "clint"; }
    @Override public long size() { return SIZE; }
    public int harts() { return msip.length; }

    public long mtime() { return mtime; }
    public long mtimecmp() { return mtimecmp(0); }
    public long mtimecmp(int hart) { return mtimecmp[hart]; }

    /** Cycles until hart 0's timer interrupt fires (0 if pending), or -1 if mtimecmp is all ones (never). */
    public long cyclesUntilTimer() { return cyclesUntilTimer(0); }

    public long cyclesUntilTimer(int hart) {
        if (timerPending[hart]) return 0;
        return mtimecmp[hart] == -1 ? -1 : mtimecmp[hart] - mtime;
    }

    @Override
    public long read(long offset, int size) {
        long reg = register(offset, size, false);
        long v = reg < MTIMECMP ? (msip[(int) (reg >>> 2)] ? 1 : 0) : reg < MTIME ? mtimecmp[(int) ((reg - MTIMECMP) >>> 3)] : mtime;
        return size == 8 ? v : (v >>> ((offset - reg) * 8)) & 0xFFFF_FFFFL;
    }

    @Override
    public void write(long offset, int size, long value) {
        long reg = register(offset, size, true);
        if (reg < MTIMECMP) {
            int h = (int) (reg >>> 2);
            msip[h] = (value & 1) != 0;
            softwareLines[h].set(msip[h]);
            return;
        }
        int h = reg < MTIME ? (int) ((reg - MTIMECMP) >>> 3) : -1;
        long old = h >= 0 ? mtimecmp[h] : mtime;
        long v = size == 8 ? value : offset == reg ? (old & ~0xFFFF_FFFFL) | (value & 0xFFFF_FFFFL) : (value << 32) | (old & 0xFFFF_FFFFL);
        if (h >= 0) mtimecmp[h] = v;
        else mtime = v;
        for (int i = 0; i < msip.length; i++) updateTimer(i);
    }

    /** Validates an access and returns the offset of the register it touches. */
    private long register(long offset, int size, boolean write) {
        if ((offset & (size - 1)) != 0 || size < 4) throw new MemoryAccessException(offset, write, "CLINT needs aligned 4/8-byte access");
        if (offset < 4L * msip.length && size == 4) return offset;
        if (offset >= MTIMECMP && offset < MTIMECMP + 8L * msip.length) return offset & ~7L;
        if (offset >= MTIME && offset < MTIME + 8) return MTIME;
        throw new MemoryAccessException(offset, write, "no CLINT register");
    }

    @Override
    public void tick(long cycles) {
        mtime += cycles;
        for (int i = 0; i < msip.length; i++) if (!timerPending[i]) updateTimer(i);
    }

    private void updateTimer(int h) {
        boolean pending = Long.compareUnsigned(mtime, mtimecmp[h]) >= 0;
        if (pending != timerPending[h]) {
            timerPending[h] = pending;
            timerLines[h].set(pending);
        }
    }

    private record ClintState(boolean[] msip, boolean[] timerPending, long mtime, long[] mtimecmp) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 64 + 10L * mtimecmp.length; }
    }

    @Override public State saveState(State previous) { return new ClintState(msip.clone(), timerPending.clone(), mtime, mtimecmp.clone()); }

    /** Restores the registers and drives every interrupt line to the restored level. */
    @Override
    public void restoreState(State state) {
        ClintState s = Stateful.cast(state, ClintState.class);
        if (s.msip.length != msip.length) throw new IllegalArgumentException("state is for a CLINT with " + s.msip.length + " harts");
        mtime = s.mtime;
        for (int h = 0; h < msip.length; h++) {
            msip[h] = s.msip[h];
            timerPending[h] = s.timerPending[h];
            mtimecmp[h] = s.mtimecmp[h];
            softwareLines[h].set(msip[h]);
            timerLines[h].set(timerPending[h]);
        }
    }

    @Override
    public void reset() {
        mtime = 0;
        for (int h = 0; h < msip.length; h++) {
            mtimecmp[h] = -1; // no timer interrupt until software programs one
            msip[h] = false;
            timerPending[h] = false;
            softwareLines[h].set(false);
            timerLines[h].set(false);
        }
    }
}
