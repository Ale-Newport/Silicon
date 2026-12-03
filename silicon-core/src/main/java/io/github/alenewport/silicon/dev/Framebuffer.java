package io.github.alenewport.silicon.dev;

import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;
import io.github.alenewport.silicon.machine.PageSnapshot;
import java.util.Arrays;

/**
 * A linear 32-bit XRGB framebuffer with one or two pages. Registers live in the first 4 KiB, the
 * pixel pages follow at {@link #PIXELS}. Writing FRONT requests a page flip that takes effect at the
 * next vertical sync; a vsync happens every {@code cyclesPerFrame} guest cycles. See
 * {@code docs/devices.md}.
 */
public final class Framebuffer implements Device, Stateful {
    public static final int WIDTH = 0x00, HEIGHT = 0x04, STRIDE = 0x08, FORMAT = 0x0C, PAGES = 0x10,
            FRONT = 0x14, VSYNC = 0x18, CTRL = 0x1C, STATUS = 0x20, PAGE_BYTES = 0x24;
    public static final int PIXELS = 0x1000;
    public static final int FORMAT_XRGB8888 = 1;
    public static final int MAX_DIM = 4096;

    private final String name;
    private final int width, height, pages;
    private final long cyclesPerFrame;
    private final IrqLine irq;
    private final int[] pixels;
    private int front, requested, ctrl, status;
    private long vsync, frameCycles;

    public Framebuffer(String name, int width, int height, int pages, long cyclesPerFrame, IrqLine irq) {
        if (width < 1 || height < 1 || width > MAX_DIM || height > MAX_DIM) throw new IllegalArgumentException("resolution must be 1.." + MAX_DIM);
        if (pages < 1 || pages > 2) throw new IllegalArgumentException("pages must be 1 or 2");
        if (cyclesPerFrame < 1) throw new IllegalArgumentException("cyclesPerFrame must be positive");
        this.name = name;
        this.width = width;
        this.height = height;
        this.pages = pages;
        this.cyclesPerFrame = cyclesPerFrame;
        this.irq = irq;
        this.pixels = new int[pages * width * height];
    }

    /** 320x240, double-buffered, 60 frames per second of a 10 MHz guest. */
    public Framebuffer(String name, IrqLine irq) { this(name, 320, 240, 2, 10_000_000 / 60, irq); }

    @Override public String name() { return name; }
    @Override public long size() { return PIXELS + 4L * pixels.length; }
    public int width() { return width; }
    public int height() { return height; }
    public int pages() { return pages; }
    public int frontPage() { return front; }
    public long vsyncCount() { return vsync; }

    /** All pages, page p starting at index {@code p * width * height}; for fast host-side writers such as the GPU. */
    public int[] pixels() { return pixels; }

    /** A copy of the displayed page as opaque ARGB pixels, row-major. */
    public int[] frame() {
        int n = width * height;
        int[] f = Arrays.copyOfRange(pixels, front * n, front * n + n);
        for (int i = 0; i < n; i++) f[i] |= 0xFF00_0000;
        return f;
    }

    /** The displayed page encoded as PNG. */
    public byte[] toPng() { return Png.encode(width, height, frame()); }

    @Override
    public long read(long offset, int size) {
        if (offset >= PIXELS) return Mmio.readWords(pixels, offset - PIXELS, size);
        return switch (Mmio.reg(this, offset, size, false)) {
            case WIDTH -> width;
            case HEIGHT -> height;
            case STRIDE -> 4L * width;
            case FORMAT -> FORMAT_XRGB8888;
            case PAGES -> pages;
            case FRONT -> front;
            case VSYNC -> vsync & 0xFFFFFFFFL;
            case CTRL -> ctrl;
            case STATUS -> status;
            case PAGE_BYTES -> 4L * width * height;
            default -> 0;
        };
    }

    @Override
    public void write(long offset, int size, long value) {
        if (offset >= PIXELS) {
            Mmio.writeWords(pixels, offset - PIXELS, size, value);
            return;
        }
        switch (Mmio.reg(this, offset, size, true)) {
            case FRONT -> { if ((value & 0xFFFFFFFFL) < pages) requested = (int) value; }
            case CTRL -> ctrl = (int) value & 1;
            case STATUS -> status &= ~(int) value;
            default -> { }
        }
        updateIrq();
    }

    @Override
    public void tick(long cycles) {
        frameCycles += cycles;
        if (frameCycles < cyclesPerFrame) return;
        vsync += frameCycles / cyclesPerFrame;
        frameCycles %= cyclesPerFrame;
        front = requested;
        status |= 1;
        updateIrq();
    }

    @Override
    public void reset() {
        Arrays.fill(pixels, 0);
        front = requested = ctrl = status = 0;
        vsync = frameCycles = 0;
        updateIrq();
    }

    private record FramebufferState(PageSnapshot pixels, int front, int requested, int ctrl, int status, long vsync, long frameCycles)
            implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 64 + pixels.bytesExcluding(pixelsOf(a), pixelsOf(b)); }
    }

    private static PageSnapshot pixelsOf(State s) { return s instanceof FramebufferState f ? f.pixels : null; }

    /** All pages and registers; unchanged pixel pages are shared with {@code previous}. */
    @Override
    public State saveState(State previous) {
        return new FramebufferState(PageSnapshot.of(pixels, pixels.length, pixelsOf(previous), null), front, requested, ctrl, status, vsync, frameCycles);
    }

    @Override
    public void restoreState(State state) {
        FramebufferState s = Stateful.cast(state, FramebufferState.class);
        if (s.pixels.length() != pixels.length) throw new IllegalArgumentException("state is for a framebuffer of another size");
        s.pixels.restoreInto(pixels);
        front = s.front;
        requested = s.requested;
        ctrl = s.ctrl;
        status = s.status;
        vsync = s.vsync;
        frameCycles = s.frameCycles;
        updateIrq();
    }

    private void updateIrq() { irq.set((ctrl & status & 1) != 0); }
}
