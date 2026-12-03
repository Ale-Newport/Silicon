package io.github.alenewport.silicon.dev;

import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;

/**
 * Keyboard with a 64-entry event FIFO. Key codes are ASCII for printable keys and control
 * characters, plus the constants below for keys without an ASCII code. An event reads as
 * {@code VALID | (released ? RELEASED : 0) | code}. The interrupt line is high while interrupts are
 * enabled and the FIFO is not empty. See {@code docs/devices.md}.
 *
 * <p>Host methods are thread-safe so a UI thread may call them.
 */
public final class Keyboard implements Device, Stateful {
    public static final int STATUS = 0x0, DATA = 0x4, CTRL = 0x8, COUNT = 0xC;
    public static final int STATUS_READY = 1, STATUS_OVERFLOW = 2;
    public static final int VALID = 0x8000_0000, RELEASED = 0x100;

    public static final int BACKSPACE = 0x08, TAB = 0x09, ENTER = 0x0A, ESCAPE = 0x1B, DELETE = 0x7F;
    public static final int UP = 0x80, DOWN = 0x81, LEFT = 0x82, RIGHT = 0x83, HOME = 0x84, END = 0x85,
            PAGE_UP = 0x86, PAGE_DOWN = 0x87, INSERT = 0x88, SHIFT = 0x89, CTRL_KEY = 0x8A, ALT = 0x8B, META = 0x8C;
    /** F1..F12 are {@code F1 + n - 1}. */
    public static final int F1 = 0x90;

    private final String name;
    private final IrqLine irq;
    private final EventFifo fifo = new EventFifo();
    private int ctrl;

    public Keyboard(String name, IrqLine irq) {
        this.name = name;
        this.irq = irq;
    }

    @Override public String name() { return name; }
    @Override public long size() { return 0x10; }

    public synchronized void press(int code) { event(code, 0); }

    public synchronized void release(int code) { event(code, RELEASED); }

    private void event(int code, int flags) {
        if (code < 1 || code > 0xFF) throw new IllegalArgumentException("key code must be 1..255");
        fifo.push(VALID | flags | code);
        updateIrq();
    }

    @Override
    public synchronized long read(long offset, int size) {
        long v = switch (Mmio.reg(this, offset, size, false)) {
            case STATUS -> (fifo.count() > 0 ? STATUS_READY : 0) | (fifo.overflow ? STATUS_OVERFLOW : 0);
            case DATA -> fifo.pop() & 0xFFFFFFFFL;
            case CTRL -> ctrl;
            case COUNT -> fifo.count();
            default -> 0;
        };
        updateIrq();
        return v;
    }

    @Override
    public synchronized void write(long offset, int size, long value) {
        switch (Mmio.reg(this, offset, size, true)) {
            case STATUS -> { if ((value & STATUS_OVERFLOW) != 0) fifo.overflow = false; }
            case CTRL -> ctrl = (int) value & 1;
            default -> { }
        }
        updateIrq();
    }

    @Override
    public synchronized void reset() {
        fifo.clear();
        ctrl = 0;
        updateIrq();
    }

    private record KeyboardState(int[] fifo, int ctrl) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 48 + 4L * fifo.length; }
    }

    @Override public synchronized State saveState(State previous) { return new KeyboardState(fifo.save(), ctrl); }

    @Override
    public synchronized void restoreState(State state) {
        KeyboardState s = Stateful.cast(state, KeyboardState.class);
        fifo.restore(s.fifo);
        ctrl = s.ctrl;
        updateIrq();
    }

    private void updateIrq() { irq.set((ctrl & 1) != 0 && fifo.count() > 0); }
}
