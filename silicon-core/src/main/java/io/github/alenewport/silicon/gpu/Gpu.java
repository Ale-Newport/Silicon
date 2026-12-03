package io.github.alenewport.silicon.gpu;

import io.github.alenewport.silicon.dev.Framebuffer;
import io.github.alenewport.silicon.dev.IrqLine;
import io.github.alenewport.silicon.dev.Mmio;
import io.github.alenewport.silicon.machine.PageSnapshot;
import io.github.alenewport.silicon.machine.Stateful;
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
public final class Gpu implements Device, Stateful {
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
            OP_SET_TEXTURE = 0x0A, OP_BLIT = 0x0B, OP_PRESENT = 0x0C, OP_TRIANGLE = 0x0D, OP_SET_STATE = 0x0E,
            OP_SET_MATRIX = 0x0F, OP_SET_VIEWPORT = 0x10, OP_DRAW = 0x11, OP_SET_SHADER = 0x12, OP_SET_CONST = 0x13,
            OP_DISPATCH = 0x14;
    /** Argument count of each opcode, indexed by opcode. */
    private static final int[] ARGC = {0, 1, 3, 1, 1, 1, 3, 5, 5, 5, 3, 7, 1, 9, 1, 17, 4, 2, 2, 2, 4};

    public static final int MAX_DIM = 4096;
    /** Line and 2D triangle coordinates must lie in [-COORD_LIMIT, COORD_LIMIT]. */
    public static final int COORD_LIMIT = 32768;
    public static final int BLIT_TRANSPARENT = 1;
    public static final int STATE_DEPTH = 1, STATE_CULL_BACK = 2, STATE_FLAT = 4;
    public static final int MATRIX_PROJECTION = 0, MATRIX_MODELVIEW = 1;
    /** Words per vertex in a DRAW vertex buffer: x, y, z (16.16), colour (ARGB), u, v (16.16). */
    public static final int VERTEX_WORDS = 6;
    /** Cost model, in GPU cycles. */
    public static final int VERTEX_COST = 20, TRIANGLE_COST = 16, DISPATCH_COST = 16;
    /** Largest compute grid (gridX * gridY). */
    public static final int MAX_INVOCATIONS = 1 << 20;
    /** Triangles with any vertex outside |x|,|y| &lt;= GUARD_BAND (NDC, 16.16) are dropped rather than clipped. */
    public static final int GUARD_BAND = 16 << 16;
    private static final int ONE = 1 << 16;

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
    private long cycles, commands, pixels, triangles, invocations;
    private long work; // cost of the command (or step of one) being executed
    // A TRIANGLE or DRAW runs a triangle setup or a band of rows at a time while credit lasts, so one
    // command cannot hold the host for long. inFlight is its length in ring bytes (0: none); drawAt
    // and drawEnd are the next vertex and the end of a DRAW's vertex buffer (word indices); scan is
    // the triangle being rasterized (null: none), scanY its next row, scanDepth whether it is depth tested.
    private int inFlight, drawAt, drawEnd, scanY;
    private boolean scanDepth;
    private Raster scan;
    private final int[] args = new int[32];

    private int targetBase, targetW, targetH, depthAddr, texAddr, texW, texH;
    private int state, vpX, vpY, vpW, vpH;
    private final int[][] matrices = {identity(), identity()};
    private final Raster.Fragments frags = new Raster.Fragments();
    private boolean[] killed = new boolean[0];
    private Shader fragmentShader;
    private final int[] consts = new int[Shader.CONSTANTS];
    private final ComputeUnits cu;

    /**
     * @param vramBytes    VRAM size, a multiple of 4 from 4 KiB to 256 MiB
     * @param computeUnits number of modelled compute units (1..64)
     * @param lanes        lanes per compute unit, the wave width (1..64)
     * @param framebuffer  display for PRESENT, or null
     */
    public Gpu(String name, int vramBytes, int computeUnits, int lanes, Framebuffer framebuffer, IrqLine irq) {
        if (vramBytes < 4096 || vramBytes > 256 << 20 || vramBytes % 4 != 0) throw new IllegalArgumentException("VRAM must be 4 KiB..256 MiB, word multiple");
        if (computeUnits < 1 || computeUnits > 64 || lanes < 1 || lanes > 64) throw new IllegalArgumentException("compute units and lanes must be 1..64");
        this.name = name;
        this.vram = new int[vramBytes / 4];
        this.framebuffer = framebuffer;
        this.irq = irq;
        this.cu = new ComputeUnits(computeUnits, lanes);
    }

    /** 4 MiB of VRAM, 4 compute units of 16 lanes. */
    public Gpu(String name, Framebuffer framebuffer, IrqLine irq) { this(name, 4 << 20, 4, 16, framebuffer, irq); }

    /**
     * Selects host execution of shader work: sequential, or spread over the compute units with
     * Java worker threads. Results, counters and modelled cycles are identical either way.
     */
    public void setParallel(boolean parallel) { cu.parallel = parallel; }
    public boolean isParallel() { return cu.parallel; }

    @Override public String name() { return name; }
    @Override public long size() { return VRAM + 4L * vram.length; }

    /** Live VRAM words, for host-side inspection and tools. */
    public int[] vram() { return vram; }

    public boolean isBusy() { return head != tail || credit < 0 || inFlight != 0; }
    public int errorCode() { return error; }

    public Stats stats() { return new Stats(cycles, commands, pixels, triangles, invocations, cu.instructions, cu.faults); }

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
            case INSTRUCTIONS -> cu.instructions;
            case FAULTS -> cu.faults;
            case COMPUTE_UNITS -> cu.units;
            case LANES -> cu.lanes;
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
                    cancel();
                }
            }
            case IRQ_ENABLE -> irqEnable = v & (IRQ_FENCE | IRQ_ERROR);
            case IRQ_STATUS -> irqStatus &= ~v;
            case RING_BASE -> { ringBase = v; head = tail = 0; cancel(); }
            case RING_SIZE -> { ringSize = v; head = tail = 0; cancel(); }
            case RING_TAIL -> tail = v;
            default -> { }
        }
        updateIrq();
    }

    @Override
    public void reset() {
        Arrays.fill(vram, 0);
        irqEnable = irqStatus = ringBase = ringSize = head = tail = fence = error = errorAt = 0;
        credit = cycles = commands = pixels = triangles = invocations = cu.instructions = cu.faults = 0;
        fragmentShader = null;
        Arrays.fill(consts, 0);
        targetBase = targetW = targetH = depthAddr = texAddr = texW = texH = 0;
        state = vpX = vpY = vpW = vpH = 0;
        matrices[0] = identity();
        matrices[1] = identity();
        cancel();
        updateIrq();
    }

    /** Abandons the command in flight, if any. */
    private void cancel() {
        inFlight = drawAt = drawEnd = scanY = 0;
        scanDepth = false;
        scan = null;
    }

    private void updateIrq() { irq.set((irqStatus & irqEnable) != 0); }

    // ---- snapshots ----

    private record GpuState(PageSnapshot vram, int[] regs, long[] counters, int[][] matrices, int[] consts, Shader fragmentShader,
                            Raster scan)
            implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 400 + vram.bytesExcluding(vramOf(a), vramOf(b)); }
    }

    private static PageSnapshot vramOf(State s) { return s instanceof GpuState g ? g.vram : null; }

    /**
     * VRAM (pages unchanged since {@code previous} are shared), registers, ring position, pending
     * time credit, statistics, all render state and the progress of the command in flight. The
     * framebuffer it presents to saves its own state.
     */
    @Override
    public State saveState(State previous) {
        int[] regs = {irqEnable, irqStatus, ringBase, ringSize, head, tail, fence, error, errorAt,
                targetBase, targetW, targetH, depthAddr, texAddr, texW, texH, state, vpX, vpY, vpW, vpH,
                inFlight, drawAt, drawEnd, scanY, scanDepth ? 1 : 0};
        long[] counters = {credit, cycles, commands, pixels, triangles, invocations, cu.instructions, cu.faults};
        return new GpuState(PageSnapshot.of(vram, vram.length, vramOf(previous), null), regs, counters,
                new int[][] {matrices[0].clone(), matrices[1].clone()}, consts.clone(), fragmentShader, scan);
    }

    @Override
    public void restoreState(State st) {
        GpuState s = Stateful.cast(st, GpuState.class);
        if (s.vram.length() != vram.length) throw new IllegalArgumentException("state is for a GPU with another VRAM size");
        s.vram.restoreInto(vram);
        int[] r = s.regs;
        irqEnable = r[0]; irqStatus = r[1]; ringBase = r[2]; ringSize = r[3]; head = r[4]; tail = r[5]; fence = r[6]; error = r[7];
        errorAt = r[8]; targetBase = r[9]; targetW = r[10]; targetH = r[11]; depthAddr = r[12]; texAddr = r[13]; texW = r[14];
        texH = r[15]; state = r[16]; vpX = r[17]; vpY = r[18]; vpW = r[19]; vpH = r[20];
        inFlight = r[21]; drawAt = r[22]; drawEnd = r[23]; scanY = r[24]; scanDepth = r[25] != 0;
        scan = s.scan; // immutable
        long[] c = s.counters;
        credit = c[0]; cycles = c[1]; commands = c[2]; pixels = c[3]; triangles = c[4]; invocations = c[5];
        cu.instructions = c[6]; cu.faults = c[7];
        matrices[0] = s.matrices[0].clone();
        matrices[1] = s.matrices[1].clone();
        System.arraycopy(s.consts, 0, consts, 0, consts.length);
        fragmentShader = s.fragmentShader; // immutable
        updateIrq();
    }

    // ---- command processor ----

    /**
     * A command starts while credit is positive. A TRIANGLE or DRAW then continues a step at a time
     * while credit is not negative, so it is paid off exactly when it would be had it run whole at
     * its start, with the same cycles, counters and image.
     */
    @Override
    public void tick(long guestCycles) {
        credit += guestCycles;
        while (error == 0 && (inFlight != 0 ? credit >= 0 : credit > 0 && head != tail)) {
            boolean resume = inFlight != 0;
            int op = 0;
            work = 0;
            if (!resume) {
                if (!ringValid()) {
                    fail(ERR_RING);
                    break;
                }
                int avail = Math.floorMod(tail - head, ringSize);
                int header = ringWord(0), argc = header >>> 16;
                op = header & 0xFF;
                if (op >= ARGC.length || ARGC[op] != argc) {
                    fail(ERR_COMMAND);
                    break;
                }
                if (avail < 4 * (1 + argc)) break; // guest has not published the whole command yet
                for (int i = 0; i < argc; i++) args[i] = ringWord(1 + i);
                work = 2 + argc;
                inFlight = 4 * (1 + argc);
            }
            try {
                if (resume) step();
                else execute(op);
            } catch (GpuError e) {
                fail(e.code);
                cancel();
                break;
            }
            credit -= work;
            cycles += work;
            if (scan == null && drawAt == drawEnd) { // command complete
                head = (head + inFlight) % ringSize;
                inFlight = 0;
                commands++;
            }
        }
        if (credit > 0) credit = 0; // time spent idle, stalled or halted on an error is not banked
    }

    private boolean ringValid() {
        long base = ringBase & 0xFFFFFFFFL, size = ringSize & 0xFFFFFFFFL, t = tail & 0xFFFFFFFFL, h = head & 0xFFFFFFFFL;
        return base % 4 == 0 && size % 4 == 0 && size >= 8 && base + size <= 4L * vram.length && t % 4 == 0 && t < size
                && h % 4 == 0 && h < size;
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
                targetW = vpW = a[1];
                targetH = vpH = a[2];
                vpX = vpY = 0;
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
            case OP_TRIANGLE -> {
                targetW();
                work += TRIANGLE_COST;
                Raster.Vertex v0 = new Raster.Vertex(coord(a[0]) * 16L, coord(a[1]) * 16L, 0, a[2], 0, 0);
                Raster.Vertex v1 = new Raster.Vertex(coord(a[3]) * 16L, coord(a[4]) * 16L, 0, a[5], 0, 0);
                Raster.Vertex v2 = new Raster.Vertex(coord(a[6]) * 16L, coord(a[7]) * 16L, 0, a[8], 0, 0);
                beginScan(Raster.setup(v0, v1, v2, targetW, targetH, false, (state & STATE_FLAT) != 0), false);
            }
            case OP_SET_STATE -> state = a[0] & (STATE_DEPTH | STATE_CULL_BACK | STATE_FLAT);
            case OP_SET_MATRIX -> {
                if (a[0] != MATRIX_PROJECTION && a[0] != MATRIX_MODELVIEW) throw new GpuError(ERR_ARGUMENT, "matrix slot");
                matrices[a[0]] = Arrays.copyOfRange(a, 1, 17);
            }
            case OP_SET_VIEWPORT -> {
                if (a[2] < 1 || a[3] < 1 || a[2] > MAX_DIM || a[3] > MAX_DIM) throw new GpuError(ERR_ARGUMENT, "viewport size");
                vpX = coord(a[0]);
                vpY = coord(a[1]);
                vpW = a[2];
                vpH = a[3];
            }
            case OP_DRAW -> draw(a[0], a[1]);
            case OP_SET_SHADER -> fragmentShader = a[1] == 0 ? null : shader(a[0], a[1]);
            case OP_SET_CONST -> {
                if (a[0] < 0 || a[0] >= Shader.CONSTANTS) throw new GpuError(ERR_ARGUMENT, "constant index");
                consts[a[0]] = a[1];
            }
            case OP_DISPATCH -> dispatch(shader(a[0], a[1]), a[2], a[3]);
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

    private static int[] identity() {
        int[] m = new int[16];
        m[0] = m[5] = m[10] = m[15] = ONE;
        return m;
    }

    /**
     * Validates a triangle list and starts it; {@link #step} then transforms, perspective divides,
     * viewport maps, culls, rasterizes and depth tests it a triangle or a band of rows at a time.
     */
    private void draw(int addr, int count) {
        targetW();
        long a = addr & 0xFFFFFFFFL;
        if (count < 0 || count % 3 != 0) throw new GpuError(ERR_ARGUMENT, "vertex count");
        if (a % 4 != 0 || a + 4L * VERTEX_WORDS * count > 4L * vram.length) throw new GpuError(ERR_ADDRESS, "vertex buffer outside VRAM");
        if ((state & STATE_DEPTH) != 0) depthBase();
        drawAt = (int) (a >>> 2);
        drawEnd = drawAt + VERTEX_WORDS * count;
    }

    /** Runs the next piece of the command in flight: a band of the current triangle, or the next DRAW triangle's setup. */
    private void step() {
        if (scan != null) {
            scanBand();
            return;
        }
        int[] m = multiply(matrices[MATRIX_PROJECTION], matrices[MATRIX_MODELVIEW]);
        Raster.Vertex[] v = new Raster.Vertex[3];
        boolean visible = true;
        for (int k = 0; k < 3; k++) visible &= (v[k] = transform(m, drawAt + k * VERTEX_WORDS)) != null;
        drawAt += 3 * VERTEX_WORDS;
        work += 3 * VERTEX_COST + TRIANGLE_COST;
        if (visible)
            beginScan(Raster.setup(v[0], v[1], v[2], targetW, targetH, (state & STATE_CULL_BACK) != 0, (state & STATE_FLAT) != 0),
                    (state & STATE_DEPTH) != 0);
    }

    /** Row-major 16.16 product p x q; entries saturate to the int range. */
    static int[] multiply(int[] p, int[] q) {
        int[] r = new int[16];
        for (int i = 0; i < 4; i++)
            for (int j = 0; j < 4; j++) {
                long s = 0;
                for (int k = 0; k < 4; k++) s += (long) p[4 * i + k] * q[4 * k + j] >> 16;
                r[4 * i + j] = Math.clamp(s, Integer.MIN_VALUE, Integer.MAX_VALUE);
            }
        return r;
    }

    /** Transforms the vertex at word {@code i} to screen space, or returns null if it must be dropped. */
    private Raster.Vertex transform(int[] m, int i) {
        long[] c = new long[4];
        for (int r = 0; r < 4; r++)
            c[r] = ((long) m[4 * r] * vram[i] >> 16) + ((long) m[4 * r + 1] * vram[i + 1] >> 16)
                    + ((long) m[4 * r + 2] * vram[i + 2] >> 16) + m[4 * r + 3];
        long w = c[3];
        if (w < 256 || w > Integer.MAX_VALUE) return null; // behind the eye or degenerate: no clipping, see docs
        for (int r = 0; r < 3; r++) if (Math.abs(c[r]) > Integer.MAX_VALUE) return null;
        long nx = (c[0] << 16) / w, ny = (c[1] << 16) / w, nz = (c[2] << 16) / w;
        if (Math.abs(nx) > GUARD_BAND || Math.abs(ny) > GUARD_BAND || Math.abs(nz) > ONE) return null;
        long sx = vpX * 16L + ((nx + ONE) * vpW * 16 >> 17), sy = vpY * 16L + ((ONE - ny) * vpH * 16 >> 17);
        return new Raster.Vertex(sx, sy, (int) nz, vram[i + 3], vram[i + 4], vram[i + 5]);
    }

    /** Makes a prepared triangle (null if culled or empty) the one {@link #scanBand} rasterizes. */
    private void beginScan(Raster r, boolean depthTest) {
        if (r == null) return;
        triangles++;
        if (r.minY > r.maxY) return;
        scan = r;
        scanY = r.minY;
        scanDepth = depthTest;
    }

    /**
     * Scans the current triangle's next band of rows: early depth test against the depth buffer,
     * fragment shader (if bound) on the compute units, then depth and colour writes in raster order.
     */
    private void scanBand() {
        Raster r = scan;
        boolean depthTest = scanDepth;
        int tw = targetW, db = depthTest ? depthBase() : 0, y0 = scanY;
        Shader.Env env = fragmentShader == null ? null : env(false);
        scanY += BAND;
        if (scanY > r.maxY) scan = null;
        Raster.Fragments f = frags;
        r.scan(y0, Math.min(r.maxY, y0 + BAND - 1), f);
        work += f.count;
        if (depthTest) {
            int n = 0;
            for (int i = 0; i < f.count; i++)
                if (f.z[i] < vram[db + f.y[i] * tw + f.x[i]]) f.move(i, n++);
            f.count = n;
        }
        if (killed.length < f.count) killed = new boolean[f.x.length];
        if (env != null) {
            Shader s = fragmentShader;
            boolean[] k = killed;
            work += cu.run(f.count, (i, lane) -> {
                int[] reg = lane.r;
                reg[0] = f.x[i];
                reg[1] = f.y[i];
                reg[2] = f.color[i];
                reg[3] = f.u[i];
                reg[4] = f.v[i];
                reg[5] = f.z[i];
                s.run(lane, env);
                f.color[i] = reg[2];
                k[i] = lane.killed;
            }, vram);
            invocations += f.count;
        }
        for (int i = 0; i < f.count; i++) {
            if (env != null && killed[i]) continue;
            int p = f.y[i] * tw + f.x[i];
            if (depthTest) vram[db + p] = f.z[i];
            vram[targetBase + p] = f.color[i];
            pixels++;
        }
    }

    /** Validates and loads a shader of {@code words} words at VRAM byte address {@code addr}. */
    private Shader shader(int addr, int words) {
        long a = addr & 0xFFFFFFFFL;
        if (words < 1 || words > Shader.MAX_WORDS) throw new GpuError(ERR_SHADER, "shader length");
        if (a % 4 != 0 || a + 4L * words > 4L * vram.length) throw new GpuError(ERR_ADDRESS, "shader outside VRAM");
        try {
            return Shader.load(vram, (int) (a >>> 2), words);
        } catch (IllegalArgumentException e) {
            throw new GpuError(ERR_SHADER, e.getMessage());
        }
    }

    /** Shader environment: VRAM, constants and the bound texture (validated by SET_TEXTURE). */
    private Shader.Env env(boolean compute) {
        return new Shader.Env(vram, consts, texAddr >>> 2, texW, texH, compute);
    }

    /** Runs a compute shader once per grid cell: r0 = x, r1 = y, r2 = y * gridX + x. */
    private void dispatch(Shader s, int gx, int gy) {
        if (gx < 0 || gy < 0 || (long) gx * gy > MAX_INVOCATIONS) throw new GpuError(ERR_ARGUMENT, "grid size");
        Shader.Env env = env(true);
        int n = gx * gy;
        work += DISPATCH_COST + cu.run(n, (i, lane) -> {
            lane.r[0] = i % gx;
            lane.r[1] = i / gx;
            lane.r[2] = i;
            s.run(lane, env);
        }, vram);
        invocations += n;
    }

    /** Rows rasterized per scan; bounds fragment memory to BAND x MAX_DIM. */
    private static final int BAND = 64;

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
