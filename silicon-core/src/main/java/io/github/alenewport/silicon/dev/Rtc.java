package io.github.alenewport.silicon.dev;

import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;

/**
 * Cycle-driven real-time clock and periodic timer, independent of the RISC-V CLINT and usable by
 * any machine. The 64-bit cycle counter advances only through {@link #tick}; seconds are derived
 * from it and a host-provided epoch, so runs are reproducible. A non-zero PERIOD raises the
 * interrupt every PERIOD cycles (missed periods coalesce). See {@code docs/devices.md}.
 */
public final class Rtc implements Device, Stateful {
    public static final int COUNT_LO = 0x00, COUNT_HI = 0x04, PERIOD = 0x08, STATUS = 0x0C, CTRL = 0x10, SECONDS = 0x14, FREQ = 0x18;

    private final String name;
    private final int frequency;
    private final IrqLine irq;
    private long count, epoch, untilTick;
    private int latchedHi, period, status, ctrl;

    /** @param frequency guest cycles per second, used only to derive SECONDS */
    public Rtc(String name, int frequency, IrqLine irq) {
        if (frequency < 1) throw new IllegalArgumentException("frequency must be positive");
        this.name = name;
        this.frequency = frequency;
        this.irq = irq;
    }

    @Override public String name() { return name; }
    @Override public long size() { return 0x20; }
    public long cycles() { return count; }

    /** Sets the wall-clock seconds (for example Unix time) that cycle 0 corresponds to. */
    public void setEpochSeconds(long seconds) { epoch = seconds; }

    @Override
    public long read(long offset, int size) {
        return switch (Mmio.reg(this, offset, size, false)) {
            case COUNT_LO -> {
                latchedHi = (int) (count >>> 32);
                yield count & 0xFFFFFFFFL;
            }
            case COUNT_HI -> latchedHi & 0xFFFFFFFFL;
            case PERIOD -> period & 0xFFFFFFFFL;
            case STATUS -> status;
            case CTRL -> ctrl;
            case SECONDS -> (epoch + count / frequency) & 0xFFFFFFFFL;
            case FREQ -> frequency;
            default -> 0;
        };
    }

    @Override
    public void write(long offset, int size, long value) {
        switch (Mmio.reg(this, offset, size, true)) {
            case PERIOD -> {
                period = (int) value;
                untilTick = period & 0xFFFFFFFFL;
            }
            case STATUS -> status &= ~(int) value;
            case CTRL -> ctrl = (int) value & 1;
            default -> { }
        }
        updateIrq();
    }

    @Override
    public void tick(long cycles) {
        count += cycles;
        if (period == 0) return;
        untilTick -= cycles;
        if (untilTick > 0) return;
        long p = period & 0xFFFFFFFFL;
        untilTick = p - Math.floorMod(-untilTick, p);
        status |= 1;
        updateIrq();
    }

    @Override
    public void reset() {
        count = untilTick = 0;
        latchedHi = period = status = ctrl = 0;
        updateIrq();
    }

    private record RtcState(long count, long epoch, long untilTick, int latchedHi, int period, int status, int ctrl) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 56; }
    }

    /** Counter, timer and registers; the epoch is included because the guest reads SECONDS from it. */
    @Override public State saveState(State previous) { return new RtcState(count, epoch, untilTick, latchedHi, period, status, ctrl); }

    @Override
    public void restoreState(State state) {
        RtcState s = Stateful.cast(state, RtcState.class);
        count = s.count;
        epoch = s.epoch;
        untilTick = s.untilTick;
        latchedHi = s.latchedHi;
        period = s.period;
        status = s.status;
        ctrl = s.ctrl;
        updateIrq();
    }

    private void updateIrq() { irq.set((ctrl & status & 1) != 0); }
}
