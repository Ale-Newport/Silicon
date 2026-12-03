package io.github.alenewport.silicon.gpu;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.dev.Framebuffer;
import io.github.alenewport.silicon.mem.Bus;

/**
 * Host-side stand-in for a guest driver: talks to the GPU only through bus loads and stores, the
 * way RV32 code will (see "Guest programming" in docs/gpu.md).
 */
final class GpuDriver {
    static final long GPU = 0x3000_0000L, FB = 0x2000_0000L;
    static final int RING = 0, RING_BYTES = 64 * 1024;

    final Bus bus = new Bus();
    final Framebuffer fb;
    final Gpu gpu;
    private int tail;

    GpuDriver(int width, int height) {
        fb = new Framebuffer("fb", width, height, 2, 1000, l -> { });
        gpu = new Gpu("gpu", fb, l -> { });
        bus.map(FB, fb).map(GPU, gpu);
        reg(Gpu.RING_BASE, RING);
        reg(Gpu.RING_SIZE, RING_BYTES);
    }

    void reg(int off, long v) { bus.store(GPU + off, 4, v); }
    long reg(int off) { return bus.load(GPU + off, 4); }

    /** Stores words into VRAM through the aperture. */
    void upload(int vramAddr, int... words) {
        for (int i = 0; i < words.length; i++) bus.store(GPU + Gpu.VRAM + vramAddr + 4L * i, 4, words[i] & 0xFFFFFFFFL);
    }

    int peek(int vramAddr) { return (int) bus.load(GPU + Gpu.VRAM + vramAddr, 4); }

    /** Appends one command to the ring and publishes it by advancing RING_TAIL. */
    GpuDriver cmd(int op, int... args) {
        int[] words = new int[1 + args.length];
        words[0] = op | args.length << 16;
        System.arraycopy(args, 0, words, 1, args.length);
        int head = (int) reg(Gpu.RING_HEAD);
        assertTrue(Math.floorMod(head - tail - 4, RING_BYTES) >= 4 * words.length, "ring full");
        for (int w : words) {
            upload(RING + tail, w);
            tail = (tail + 4) % RING_BYTES;
        }
        reg(Gpu.RING_TAIL, tail);
        return this;
    }

    /** Lets guest time pass until the GPU is idle; fails on a GPU error. Returns cycles waited. */
    long finish() {
        long waited = 0;
        while ((reg(Gpu.STATUS) & Gpu.STATUS_BUSY) != 0 && (reg(Gpu.STATUS) & Gpu.STATUS_ERROR) == 0) {
            bus.tick(1000);
            waited += 1000;
            assertTrue(waited < 2_000_000_000L, "GPU never finished");
        }
        assertEquals(0, reg(Gpu.ERROR), "GPU error");
        return waited;
    }

    /** Presents the target to the back page, flips at vsync, and returns the displayed frame. */
    int[] showFrame() {
        int back = 1 - (int) bus.load(FB + Framebuffer.FRONT, 4);
        cmd(Gpu.OP_PRESENT, back);
        finish();
        bus.store(FB + Framebuffer.FRONT, 4, back);
        long v = bus.load(FB + Framebuffer.VSYNC, 4);
        while (bus.load(FB + Framebuffer.VSYNC, 4) == v) bus.tick(100);
        return fb.frame();
    }
}
