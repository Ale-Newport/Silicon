package io.github.alenewport.silicon.dev;

import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;

/**
 * Absolute-position mouse (for example over a framebuffer) with three buttons and a 64-entry event
 * FIFO. Every state change queues a snapshot event {@code VALID | buttons << 24 | y << 12 | x}. The
 * interrupt line is high while interrupts are enabled and the FIFO is not empty. See
 * {@code docs/devices.md}.
 *
 * <p>Host methods are thread-safe so a UI thread may call them.
 */
public final class Mouse implements Device, Stateful {
    public static final int STATUS = 0x00, X = 0x04, Y = 0x08, BUTTONS = 0x0C, EVENT = 0x10, CTRL = 0x14, COUNT = 0x18;
    public static final int STATUS_READY = 1, STATUS_OVERFLOW = 2;
    public static final int VALID = 0x8000_0000;
    public static final int LEFT = 0, RIGHT = 1, MIDDLE = 2;
    public static final int MAX_DIM = 4096;

    private final String name;
    private final int width, height;
    private final IrqLine irq;
    private final EventFifo fifo = new EventFifo();
    private int x, y, buttons, ctrl;

    /** Positions are clamped to {@code 0..width-1} and {@code 0..height-1}. */
    public Mouse(String name, int width, int height, IrqLine irq) {
        if (width < 1 || height < 1 || width > MAX_DIM || height > MAX_DIM) throw new IllegalArgumentException("area must be 1.." + MAX_DIM);
        this.name = name;
        this.width = width;
        this.height = height;
        this.irq = irq;
    }

    @Override public String name() { return name; }
    @Override public long size() { return 0x20; }

    public synchronized void move(int newX, int newY) {
        set(Math.clamp(newX, 0, width - 1), Math.clamp(newY, 0, height - 1), buttons);
    }

    public synchronized void press(int button) { set(x, y, buttons | bit(button)); }

    public synchronized void release(int button) { set(x, y, buttons & ~bit(button)); }

    private static int bit(int button) {
        if (button < LEFT || button > MIDDLE) throw new IllegalArgumentException("button must be 0..2");
        return 1 << button;
    }

    private void set(int nx, int ny, int nb) {
        if (nx == x && ny == y && nb == buttons) return;
        x = nx;
        y = ny;
        buttons = nb;
        fifo.push(VALID | buttons << 24 | y << 12 | x);
        updateIrq();
    }

    @Override
    public synchronized long read(long offset, int size) {
        long v = switch (Mmio.reg(this, offset, size, false)) {
            case STATUS -> (fifo.count() > 0 ? STATUS_READY : 0) | (fifo.overflow ? STATUS_OVERFLOW : 0);
            case X -> x;
            case Y -> y;
            case BUTTONS -> buttons;
            case EVENT -> fifo.pop() & 0xFFFFFFFFL;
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

    /** Clears the FIFO and interrupt enable; position and buttons follow the physical mouse and are kept. */
    @Override
    public synchronized void reset() {
        fifo.clear();
        ctrl = 0;
        updateIrq();
    }

    private record MouseState(int[] fifo, int x, int y, int buttons, int ctrl) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 56 + 4L * fifo.length; }
    }

    /** FIFO, interrupt enable, and the position and buttons (which the guest can read, so they rewind too). */
    @Override public synchronized State saveState(State previous) { return new MouseState(fifo.save(), x, y, buttons, ctrl); }

    @Override
    public synchronized void restoreState(State state) {
        MouseState s = Stateful.cast(state, MouseState.class);
        fifo.restore(s.fifo);
        x = s.x;
        y = s.y;
        buttons = s.buttons;
        ctrl = s.ctrl;
        updateIrq();
    }

    private void updateIrq() { irq.set((ctrl & 1) != 0 && fifo.count() > 0); }
}
