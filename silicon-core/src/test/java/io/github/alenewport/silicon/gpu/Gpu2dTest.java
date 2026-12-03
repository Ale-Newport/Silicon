package io.github.alenewport.silicon.gpu;

import static io.github.alenewport.silicon.gpu.Gpu.*;
import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.dev.IrqLine;
import io.github.alenewport.silicon.mem.MemoryAccessException;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class Gpu2dTest {
    static final int TARGET = 0x10000; // VRAM byte address of an 8x8 target
    final GpuDriver d = new GpuDriver(8, 8);

    int px(int x, int y) { return d.peek(TARGET + 4 * (y * 8 + x)); }

    String picture() {
        StringBuilder sb = new StringBuilder();
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) sb.append(px(x, y) == 0 ? '.' : '#');
            sb.append('\n');
        }
        return sb.toString();
    }

    @Test
    void identityAndAperture() {
        assertEquals(MAGIC, d.reg(ID));
        assertEquals(4 << 20, d.reg(VRAM_SIZE));
        d.bus.store(GpuDriver.GPU + VRAM + 3, 1, 0xAB);
        assertEquals(0xAB00_0000, d.gpu.vram()[0]);
        assertEquals(0xAB, d.bus.load(GpuDriver.GPU + VRAM + 3, 1));
        assertThrows(MemoryAccessException.class, () -> d.reg(2));
        assertThrows(IllegalArgumentException.class, () -> new Gpu("g", 100, 4, 16, null, IrqLine.NONE));
        assertThrows(IllegalArgumentException.class, () -> new Gpu("g", 4096, 0, 16, null, IrqLine.NONE));
    }

    @Test
    void clearFillRectAndLines() {
        d.cmd(OP_SET_TARGET, TARGET, 8, 8).cmd(OP_CLEAR, 0).cmd(OP_FILL_RECT, -2, 6, 4, 9, 0xFF0000)
                .cmd(OP_RECT, 3, 0, 5, 4, 0x00FF00).cmd(OP_LINE, 0, 0, 3, 5, 0x0000FF).cmd(OP_PIXEL, 7, 7, 1)
                .cmd(OP_PIXEL, 8, 0, 1).finish();
        assertEquals("""
                #..#####
                .#.#...#
                .#.#...#
                ..######
                ..#.....
                ...#....
                ##......
                ##.....#
                """, picture());
        assertEquals(0x0000FF, px(0, 0));
        assertEquals(0x00FF00, px(3, 3));
        assertEquals(0xFF0000, px(1, 7));
        Gpu.Stats s = d.gpu.stats();
        assertEquals(7, s.commands());
        assertEquals(64 + 4 + 14 + 6 + 1, s.pixels());
    }

    @Property(tries = 200)
    void bresenhamVisitsOnePixelPerMajorStep(@ForAll @IntRange(min = -3, max = 10) int x0, @ForAll @IntRange(min = -3, max = 10) int y0,
                                             @ForAll @IntRange(min = -3, max = 10) int x1, @ForAll @IntRange(min = -3, max = 10) int y1) {
        GpuDriver g = new GpuDriver(8, 8);
        g.cmd(OP_SET_TARGET, TARGET, 8, 8).cmd(OP_LINE, x0, y0, x1, y1, 7).finish();
        assertEquals(2 + 5 + Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0)) + 1 + 2 + 3, g.gpu.stats().cycles(),
                "cost: decode + one cycle per step");
        boolean in0 = x0 >= 0 && y0 >= 0 && x0 < 8 && y0 < 8, in1 = x1 >= 0 && y1 >= 0 && x1 < 8 && y1 < 8;
        if (in0) assertEquals(7, g.peek(TARGET + 4 * (y0 * 8 + x0)));
        if (in1) assertEquals(7, g.peek(TARGET + 4 * (y1 * 8 + x1)));
        if (!(in0 && in1)) return;
        assertEquals(Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0)) + 1, g.gpu.stats().pixels());
        GpuDriver r = new GpuDriver(8, 8);
        r.cmd(OP_SET_TARGET, TARGET, 8, 8).cmd(OP_LINE, x1, y1, x0, y0, 7).finish();
        assertEquals(g.gpu.stats().pixels(), r.gpu.stats().pixels());
    }

    @Test
    void blitClipsAndHonoursTransparency() {
        int tex = 0x20000;
        d.upload(tex, 0xFF00_0001, 0x0000_0002, 0xFF00_0003, 0xFF00_0004); // 2x2, texel 1 transparent
        d.cmd(OP_SET_TARGET, TARGET, 8, 8).cmd(OP_CLEAR, 9).cmd(OP_SET_TEXTURE, tex, 2, 2)
                .cmd(OP_BLIT, 0, 0, 2, 2, 0, 0, BLIT_TRANSPARENT)
                .cmd(OP_BLIT, 0, 0, 2, 2, 7, 7, 0)       // clipped to one texel
                .cmd(OP_BLIT, -1, 0, 5, 1, 3, 3, 0)      // source clipped on both sides
                .finish();
        assertEquals(0xFF00_0001, px(0, 0));
        assertEquals(9, px(1, 0), "transparent texel skipped");
        assertEquals(0xFF00_0003, px(0, 1));
        assertEquals(0xFF00_0001, px(7, 7));
        assertEquals(9, px(3, 3));
        assertEquals(0xFF00_0001, px(4, 3));
        assertEquals(0x0000_0002, px(5, 3));
        assertEquals(9, px(6, 3));
    }

    @Test
    void presentCopiesToFramebufferAndFenceInterrupts() {
        boolean[] line = new boolean[1];
        GpuDriver g = new GpuDriver(4, 4);
        Gpu gpu = new Gpu("gpu2", g.fb, l -> line[0] = l);
        g.bus.map(0x4000_0000L, gpu);
        gpu.write(RING_SIZE, 4, 4096);
        gpu.write(IRQ_ENABLE, 4, IRQ_FENCE);
        int[] words = {OP_SET_TARGET | 3 << 16, TARGET, 4, 4, OP_CLEAR | 1 << 16, 0x123456, OP_PRESENT | 1 << 16, 1,
                OP_FENCE | 1 << 16, 77};
        for (int i = 0; i < words.length; i++) gpu.write(VRAM + 4L * i, 4, words[i]);
        gpu.write(RING_TAIL, 4, 4L * words.length);
        gpu.tick(1);
        assertTrue(gpu.isBusy());
        assertFalse(line[0], "fence waits for earlier work to be paid for");
        gpu.tick(100);
        assertTrue(line[0]);
        assertEquals(77, gpu.read(FENCE, 4));
        gpu.write(IRQ_STATUS, 4, IRQ_FENCE);
        assertFalse(line[0]);
        assertEquals(0x123456, g.fb.pixels()[16 + 5], "page 1 written");
        assertEquals(0, g.fb.pixels()[5], "page 0 untouched");
    }

    @Test
    void costModelDelaysCompletion() {
        d.cmd(OP_SET_TARGET, TARGET, 8, 8).cmd(OP_FILL_RECT, 0, 0, 4, 4, 1);
        d.gpu.tick(5);
        assertTrue(d.gpu.isBusy());
        d.gpu.tick(5 + 7 + 16 - 5 - 1);
        assertTrue(d.gpu.isBusy());
        d.gpu.tick(1);
        assertFalse(d.gpu.isBusy());
        assertEquals(5 + 7 + 16, d.gpu.stats().cycles());
        d.gpu.tick(1_000_000);
        d.cmd(OP_FILL_RECT, 0, 0, 8, 8, 1);
        d.gpu.tick(1);
        assertTrue(d.gpu.isBusy(), "idle time is not banked");
    }

    @Test
    void waitsForIncompleteCommands() {
        d.upload(0, OP_SET_TARGET | 3 << 16, TARGET);
        d.reg(RING_TAIL, 8);
        d.gpu.tick(100);
        assertEquals(0, d.reg(RING_HEAD));
        assertEquals(0, d.reg(ERROR));
        d.gpu.tick(1_000_000);
        d.upload(8, 8, 8);
        d.reg(RING_TAIL, 16);
        d.gpu.tick(1);
        assertTrue(d.gpu.isBusy(), "stalled time is not banked: SET_TARGET (5 cycles) still being paid for");
        d.gpu.tick(100);
        assertEquals(16, d.reg(RING_HEAD));
    }

    @Test
    void reportsGuestErrorsAndRecovers() {
        boolean[] line = new boolean[1];
        GpuDriver g = new GpuDriver(8, 8);
        Gpu gpu = new Gpu("g", g.fb, l -> line[0] = l);
        gpu.write(RING_SIZE, 4, 4096);
        gpu.write(IRQ_ENABLE, 4, IRQ_ERROR);
        int[][] bad = {
                {0x7F},                                     // unknown opcode
                {OP_CLEAR | 2 << 16, 0, 0},                  // wrong argument count
                {OP_CLEAR | 1 << 16, 0},                     // no render target
                {OP_SET_TARGET | 3 << 16, 0x3FFFFC, 2, 2},   // surface past end of VRAM
                {OP_SET_TARGET | 3 << 16, 2, 2, 2},          // misaligned surface
                {OP_SET_TARGET | 3 << 16, 0, 0, 5},          // empty surface
                {OP_LINE | 5 << 16, 0, 0, 40000, 0, 0},      // coordinate range
                {OP_PRESENT | 1 << 16, 2},                   // no such page
                {OP_BLIT | 7 << 16, 0, 0, 1, 1, 0, 0, 0},     // no texture (target set below)
        };
        int[] codes = {ERR_COMMAND, ERR_COMMAND, ERR_ARGUMENT, ERR_ADDRESS, ERR_ADDRESS, ERR_ARGUMENT, ERR_ARGUMENT, ERR_ARGUMENT, ERR_ARGUMENT};
        for (int i = 0; i < bad.length; i++) {
            gpu.write(RING_SIZE, 4, 4096); // resets head and tail
            int at = 0;
            if (i >= 6) for (int w : new int[] {OP_SET_TARGET | 3 << 16, 0x2000, 4, 4}) gpu.write(VRAM + 4L * at++, 4, w);
            int start = 4 * at;
            for (int w : bad[i]) gpu.write(VRAM + 4L * at++, 4, w & 0xFFFFFFFFL);
            gpu.write(RING_TAIL, 4, 4L * at);
            gpu.tick(10_000);
            assertEquals(codes[i], gpu.read(ERROR, 4), "case " + i);
            assertEquals(start, gpu.read(ERROR_AT, 4));
            assertEquals(STATUS_BUSY | STATUS_ERROR, gpu.read(STATUS, 4));
            assertTrue(line[0]);
            gpu.write(CTRL, 4, CTRL_RESET);
            gpu.write(IRQ_STATUS, 4, IRQ_ERROR);
            assertEquals(0, gpu.read(STATUS, 4));
            assertFalse(line[0]);
        }
        gpu.write(RING_BASE, 4, 4096 - 8); // ring past VRAM end
        gpu.write(RING_SIZE, 4, 4 << 20);
        gpu.write(RING_TAIL, 4, 4);
        gpu.tick(10);
        assertEquals(ERR_RING, gpu.read(ERROR, 4));
    }

    @Test
    void resetOntoABogusTailIsARingError() {
        Gpu gpu = d.gpu;
        gpu.write(RING_SIZE, 4, 64);
        gpu.write(RING_TAIL, 4, 0x80000004L);
        gpu.write(CTRL, 4, CTRL_RESET); // head = the bogus tail
        gpu.write(RING_TAIL, 4, 0);
        gpu.tick(100);
        assertEquals(ERR_RING, gpu.read(ERROR, 4));
    }
}
