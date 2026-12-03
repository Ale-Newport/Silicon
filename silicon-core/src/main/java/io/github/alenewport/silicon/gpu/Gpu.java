package io.github.alenewport.silicon.gpu;

import io.github.alenewport.silicon.dev.Framebuffer;
import io.github.alenewport.silicon.dev.IrqLine;
import io.github.alenewport.silicon.dev.Mmio;
import io.github.alenewport.silicon.mem.Device;
import java.util.Arrays;

/**
 * Educational virtual GPU: a command processor reading a ring buffer in its own VRAM. Registers
 * occupy the first 4 KiB of the mapping and VRAM follows at {@link #VRAM}. The guest writes
 * commands (a header word {@code opcode | argc << 16} followed by argc argument words) into the
 * ring and advances RING_TAIL; the GPU executes them as guest time passes, charging each its cost
 * from a documented cycle model. FENCE commands and errors raise the interrupt. See
 * {@code docs/gpu.md} for the register map, command set and cost model.
 *
 * <p>Not thread-safe: drive it from the simulation thread. Internally it may use worker threads
 * (parallel mode) with results identical to sequential mode.
 */
public final class Gpu implements Device {
    public static final int ID = 0x00, VRAM_SIZE = 0x04, STATUS = 0x08, CTRL = 0x0C, IRQ_ENABLE = 0x10, IRQ_STATUS = 0x14,
            RING_BASE = 0x18, RING_SIZE = 0x1C, RING_HEAD = 0x20, RING_TAIL = 0x24, FENCE = 0x28, ERROR = 0x2C,
            ERROR_AT = 0x30, COMPUTE_UNITS = 0x34, LANES = 0x38,
            CYCLES_LO = 0x40, CYCLES_HI = 0x44, COMMANDS = 0x48, PIXELS = 0x4C, TRIANGLES = 0x50, INVOCATIONS = 0x54,
            INSTRUCTIONS = 0x58, FAULTS = 0x5C;
    public static final int VRAM = 0x1000;
    public static final int MAGIC = 0x5550_4753; // "SGPU" in little-endian bytes
    public static final int STATUS_BUSY = 1, STATUS_ERROR = 2;
    public static final int IRQ_FENCE = 1, IRQ_ERROR = 2;
    public static final int CTRL_RESET = 1;
    public static final int ERR_RING = 1, ERR_COMMAND = 2, ERR_ADDRESS = 3, ERR_ARGUMENT = 4, ERR_SHADER = 5;

    public static final int OP_NOP = 0x00, OP_FENCE = 0x01, OP_SET_TARGET = 0x02, OP_SET_DEPTH = 0x03, OP_CLEAR = 0x04,
            OP_CLEAR_DEPTH = 0x05, OP_PIXEL = 0x06, OP_LINE = 0x07, OP_RECT = 0x08, OP_FILL_RECT = 0x09,
            OP_SET_TEXTURE = 0x0A, OP_BLIT = 0x0B, OP_PRESENT = 0x0C;
    /** Argument count of each opcode; -1 marks unassigned opcodes. */
    private static final int[] ARGC = {0, 1, 3, 1, 1, 1, 3, 5, 5, 5, 3, 7, 1};

    public static final int MAX_DIM = 4096;
    /** Line and 2D triangle coordinates must lie in [-COORD_LIMIT, COORD_LIMIT]. */
    public static final int COORD_LIMIT = 32768;
    public static final int BLIT_TRANSPARENT = 1;

    public record Stats(long cycles, long commands, long pixels, long triangles, long invocations, long instructions, long faults) { }

    private static final class GpuError extends RuntimeException {
        final int code;

        GpuError(int code, String msg) {
            super(msg, null, false, false);
            this.code = code;
        }
    }

    private final String name;
    private final int[] vram;
    private final Framebuffer framebuffer;
    private final IrqLine irq;

    private int irqEnable, irqStatus, ringBase, ringSize, head, tail, fence, error, errorAt;
    private long credit;
    private long cycles, commands, pixels, triangles, invocations, instructions, faults;
    private long work; // cost of the command being executed
    private final int[] args = new int[32];

    private int targetBase, targetW, targetH, depthAddr, texAddr, texW, texH;

    /**
     * @param vramBytes   VRAM size, a multiple of 4 up to 256 MiB
     * @param framebuffer display for PRESENT, or null
     */
    public Gpu(String name, int vramBytes, Framebuffer framebuffer, IrqLine irq) {
        if (vramBytes < 4096 || vramBytes > 256 << 20 || vramBytes % 4 != 0) throw new IllegalArgumentException("VRAM must be 4 KiB..256 MiB, word multiple");
        this.name = name;
        this.vram = new int[vramBytes / 4];
        this.framebuffer = framebuffer;
        this.irq = irq;
    }

    /** 4 MiB of VRAM. */
    public Gpu(String name, Framebuffer framebuffer, IrqLine irq) { this(name, 4 << 20, framebuffer, irq); }

    @Override public String name() { return name; }
    @Override public long size() { return VRAM + 4L * vram.length; }

    /** Live VRAM words, for host-side inspection and tools. */
    public int[] vram() { return vram; }

    public boolean isBusy() { return head != tail || credit < 0; }
    public int errorCode() { return error; }

    public Stats stats() { return new Stats(cycles, commands, pixels, triangles, invocations, instructions, faults); }

    // ---- MMIO ----

    @Override
    public long read(long offset, int size) {
        if (offset >= VRAM) return Mmio.readWords(vram, offset - VRAM, size);
        long v = switch (Mmio.reg(this, offset, size, false)) {
            case ID -> MAGIC;
            case VRAM_SIZE -> 4L * vram.length;
            case STATUS -> (isBusy() ? STATUS_BUSY : 0) | (error != 0 ? STATUS_ERROR : 0);
            case IRQ_ENABLE -> irqEnable;
            case IRQ_STATUS -> irqStatus;
            case RING_BASE -> ringBase;
            case RING_SIZE -> ringSize;
            case RING_HEAD -> head;
            case RING_TAIL -> tail;
            case FENCE -> fence;
            case ERROR -> error;
            case ERROR_AT -> errorAt;
            case CYCLES_LO -> cycles;
            case CYCLES_HI -> cycles >>> 32;
            case COMMANDS -> commands;
            case PIXELS -> pixels;
            case TRIANGLES -> triangles;
            case INVOCATIONS -> invocations;
            case INSTRUCTIONS -> instructions;
            case FAULTS -> faults;
            default -> 0;
        };
        return v & 0xFFFFFFFFL;
    }

    @Override
    public void write(long offset, int size, long value) {
        if (offset >= VRAM) {
            Mmio.writeWords(vram, offset - VRAM, size, value);
            return;
        }
        int v = (int) value;
        switch (Mmio.reg(this, offset, size, true)) {
            case CTRL -> {
                if ((v & CTRL_RESET) != 0) {
                    error = errorAt = 0;
                    head = tail;
                    credit = 0;
                }
            }
            case IRQ_ENABLE -> irqEnable = v & (IRQ_FENCE | IRQ_ERROR);
            case IRQ_STATUS -> irqStatus &= ~v;
            case RING_BASE -> { ringBase = v; head = tail = 0; }
            case RING_SIZE -> { ringSize = v; head = tail = 0; }
            case RING_TAIL -> tail = v;
            default -> { }
        }
        updateIrq();
    }

    @Override
    public void reset() {
        Arrays.fill(vram, 0);
        irqEnable = irqStatus = ringBase = ringSize = head = tail = fence = error = errorAt = 0;
        credit = cycles = commands = pixels = triangles = invocations = instructions = faults = 0;
        targetBase = targetW = targetH = depthAddr = texAddr = texW = texH = 0;
        updateIrq();
    }

    private void updateIrq() { irq.set((irqStatus & irqEnable) != 0); }

    // ---- command processor ----

    @Override
    public void tick(long guestCycles) {
        credit += guestCycles;
        while (credit > 0 && error == 0 && head != tail) {
            if (!ringValid()) {
                fail(ERR_RING);
                break;
            }
            int avail = Math.floorMod(tail - head, ringSize);
            int header = ringWord(0), op = header & 0xFF, argc = header >>> 16;
            if (op >= ARGC.length || ARGC[op] != argc) {
                fail(ERR_COMMAND);
                break;
            }
            if (avail < 4 * (1 + argc)) break; // guest has not published the whole command yet
            for (int i = 0; i < argc; i++) args[i] = ringWord(1 + i);
            work = 2 + argc;
            try {
                execute(op);
            } catch (GpuError e) {
                fail(e.code);
                break;
            }
            head = (head + 4 * (1 + argc)) % ringSize;
            credit -= work;
            cycles += work;
            commands++;
        }
        if (head == tail && credit > 0) credit = 0; // idle time is not banked
    }

    private boolean ringValid() {
        long base = ringBase & 0xFFFFFFFFL, size = ringSize & 0xFFFFFFFFL, t = tail & 0xFFFFFFFFL;
        return base % 4 == 0 && size % 4 == 0 && size >= 8 && base + size <= 4L * vram.length && t % 4 == 0 && t < size;
    }

    private int ringWord(int i) { return vram[(ringBase + (head + 4 * i) % ringSize) >>> 2]; }

    private void fail(int code) {
        error = code;
        errorAt = head;
        irqStatus |= IRQ_ERROR;
        updateIrq();
    }

    private void execute(int op) {
        int[] a = args;
        switch (op) {
            case OP_NOP -> { }
            case OP_FENCE -> {
                fence = a[0];
                irqStatus |= IRQ_FENCE;
                updateIrq();
            }
            case OP_SET_TARGET -> {
                targetBase = surface(a[0], a[1], a[2]);
                targetW = a[1];
                targetH = a[2];
            }
            case OP_SET_DEPTH -> depthAddr = a[0];
            case OP_CLEAR -> fill(0, 0, targetW(), targetH, a[0]);
            case OP_CLEAR_DEPTH -> {
                int d = depthBase();
                Arrays.fill(vram, d, d + targetW * targetH, a[0]);
                work += (long) targetW * targetH;
            }
            case OP_PIXEL -> plot(a[0], a[1], a[2]);
            case OP_LINE -> line(coord(a[0]), coord(a[1]), coord(a[2]), coord(a[3]), a[4]);
            case OP_RECT -> rect(a[0], a[1], a[2], a[3], a[4]);
            case OP_FILL_RECT -> fill(a[0], a[1], a[2], a[3], a[4]);
            case OP_SET_TEXTURE -> {
                surface(a[0], a[1], a[2]);
                texAddr = a[0];
                texW = a[1];
                texH = a[2];
            }
            case OP_BLIT -> blit(a[0], a[1], a[2], a[3], a[4], a[5], a[6]);
            case OP_PRESENT -> present(a[0]);
            default -> throw new GpuError(ERR_COMMAND, "opcode " + op);
        }
    }

    /** Validates a width x height surface at VRAM byte address {@code addr} and returns its word index. */
    private int surface(int addr, int w, int h) {
        if (w < 1 || h < 1 || w > MAX_DIM || h > MAX_DIM) throw new GpuError(ERR_ARGUMENT, "surface size");
        long a = addr & 0xFFFFFFFFL;
        if (a % 4 != 0 || a + 4L * w * h > 4L * vram.length) throw new GpuError(ERR_ADDRESS, "surface outside VRAM");
        return (int) (a >>> 2);
    }

    private int targetW() {
        if (targetW == 0) throw new GpuError(ERR_ARGUMENT, "no render target");
        return targetW;
    }

    private int depthBase() { return surface(depthAddr, targetW(), targetH); }

    private static int coord(int c) {
        if (c < -COORD_LIMIT || c > COORD_LIMIT) throw new GpuError(ERR_ARGUMENT, "coordinate out of range");
        return c;
    }

    private void plot(int x, int y, int color) {
        work++;
        if (x >= 0 && y >= 0 && x < targetW() && y < targetH) {
            vram[targetBase + y * targetW + x] = color;
            pixels++;
        }
    }

    /** Fills the intersection of the rectangle with the render target. */
    private void fill(long x, long y, long w, long h, int color) {
        int tw = targetW();
        int x0 = (int) Math.max(x, 0), x1 = (int) Math.min(x + w, tw), y0 = (int) Math.max(y, 0), y1 = (int) Math.min(y + h, targetH);
        if (x0 >= x1 || y0 >= y1) return;
        for (int yy = y0; yy < y1; yy++) Arrays.fill(vram, targetBase + yy * tw + x0, targetBase + yy * tw + x1, color);
        long n = (long) (x1 - x0) * (y1 - y0);
        pixels += n;
        work += n;
    }

    private void rect(int x, int y, int w, int h, int color) {
        targetW();
        if (w <= 0 || h <= 0) return;
        fill(x, y, w, 1, color);
        if (h > 1) fill(x, (long) y + h - 1, w, 1, color);
        if (h > 2) {
            fill(x, (long) y + 1, 1, h - 2L, color);
            if (w > 1) fill((long) x + w - 1, (long) y + 1, 1, h - 2L, color);
        }
    }

    /** Bresenham's line algorithm; both endpoints are drawn. */
    private void line(int x0, int y0, int x1, int y1, int color) {
        targetW();
        int dx = Math.abs(x1 - x0), sx = x0 < x1 ? 1 : -1, dy = -Math.abs(y1 - y0), sy = y0 < y1 ? 1 : -1, err = dx + dy;
        while (true) {
            plot(x0, y0, color);
            if (x0 == x1 && y0 == y1) return;
            int e2 = 2 * err;
            if (e2 >= dy) {
                err += dy;
                x0 += sx;
            }
            if (e2 <= dx) {
                err += dx;
                y0 += sy;
            }
        }
    }

    /** Copies a w x h texel block from the bound texture; with BLIT_TRANSPARENT, texels with alpha 0 are skipped. */
    private void blit(int sx, int sy, int w, int h, int dx, int dy, int flags) {
        int tw = targetW();
        if (texW == 0) throw new GpuError(ERR_ARGUMENT, "no texture");
        int tex = surface(texAddr, texW, texH);
        boolean transparent = (flags & BLIT_TRANSPARENT) != 0;
        long i0 = Math.max(0, Math.max(-(long) sx, -(long) dx)), i1 = Math.min(w, Math.min((long) texW - sx, (long) tw - dx));
        long j0 = Math.max(0, Math.max(-(long) sy, -(long) dy)), j1 = Math.min(h, Math.min((long) texH - sy, (long) targetH - dy));
        for (long j = j0; j < j1; j++)
            for (long i = i0; i < i1; i++) {
                int c = vram[tex + (int) ((sy + j) * texW + sx + i)];
                work++;
                if (transparent && c >>> 24 == 0) continue;
                vram[targetBase + (int) ((dy + j) * tw + dx + i)] = c;
                pixels++;
            }
    }

    /** Copies the render target (clipped to the display) into a framebuffer page. */
    private void present(int page) {
        int tw = targetW();
        Framebuffer fb = framebuffer;
        if (fb == null || page < 0 || page >= fb.pages()) throw new GpuError(ERR_ARGUMENT, "no such framebuffer page");
        int w = Math.min(tw, fb.width()), h = Math.min(targetH, fb.height());
        int[] dst = fb.pixels();
        for (int y = 0; y < h; y++) System.arraycopy(vram, targetBase + y * tw, dst, (page * fb.height() + y) * fb.width(), w);
        work += (long) w * h;
    }
}
