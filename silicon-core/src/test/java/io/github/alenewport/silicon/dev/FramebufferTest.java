package io.github.alenewport.silicon.dev;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.MemoryAccessException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class FramebufferTest {
    static final long BASE = 0x2000_0000L;
    final boolean[] irq = new boolean[1];
    final Framebuffer fb = new Framebuffer("fb", 4, 3, 2, 100, l -> irq[0] = l);
    final Bus bus = new Bus().map(BASE, fb);

    long r(int off) { return bus.load(BASE + off, 4); }

    @Test
    void registersDescribeTheMode() {
        assertEquals(4, r(Framebuffer.WIDTH));
        assertEquals(3, r(Framebuffer.HEIGHT));
        assertEquals(16, r(Framebuffer.STRIDE));
        assertEquals(Framebuffer.FORMAT_XRGB8888, r(Framebuffer.FORMAT));
        assertEquals(2, r(Framebuffer.PAGES));
        assertEquals(48, r(Framebuffer.PAGE_BYTES));
        assertEquals(Framebuffer.PIXELS + 2 * 48, fb.size());
        Framebuffer def = new Framebuffer("d", IrqLine.NONE);
        assertEquals(320, def.width());
        assertEquals(240, def.height());
        assertThrows(MemoryAccessException.class, () -> bus.load(BASE + 1, 4));
        assertThrows(IllegalArgumentException.class, () -> new Framebuffer("x", 0, 1, 1, 1, IrqLine.NONE));
        assertThrows(IllegalArgumentException.class, () -> new Framebuffer("x", 1, 1, 3, 1, IrqLine.NONE));
    }

    @Test
    void pixelWritesOfAnySizeLandInTheFrame() {
        bus.store(BASE + Framebuffer.PIXELS + 4 * 5, 4, 0x00FF_8040L); // (1,1)
        bus.store(BASE + Framebuffer.PIXELS, 1, 0x12);
        bus.store(BASE + Framebuffer.PIXELS + 1, 2, 0xABCD);
        bus.store(BASE + Framebuffer.PIXELS + 8, 8, 0x0000_0002_0000_0001L);
        int[] f = fb.frame();
        assertEquals(0xFFFF_8040, f[5]);
        assertEquals(0xFFAB_CD12, f[0]);
        assertEquals(0xFF00_0001, f[2]);
        assertEquals(0xFF00_0002, f[3]);
        assertEquals(0xAB, bus.load(BASE + Framebuffer.PIXELS + 2, 1));
    }

    @Test
    void pageFlipWaitsForVsyncAndRaisesInterrupt() {
        bus.store(BASE + Framebuffer.PIXELS + 48, 4, 0x00_11_22_33); // page 1, pixel 0
        bus.store(BASE + Framebuffer.CTRL, 4, 1);
        bus.store(BASE + Framebuffer.FRONT, 4, 1);
        bus.store(BASE + Framebuffer.FRONT, 4, 0xFFFF_FFFFL); // invalid page: ignored
        assertEquals(0, r(Framebuffer.FRONT));
        bus.tick(99);
        assertFalse(irq[0]);
        assertEquals(0, fb.vsyncCount());
        bus.tick(1);
        assertTrue(irq[0]);
        assertEquals(1, r(Framebuffer.FRONT));
        assertEquals(1, r(Framebuffer.VSYNC));
        assertEquals(0xFF11_2233, fb.frame()[0]);
        bus.store(BASE + Framebuffer.STATUS, 4, 1);
        assertFalse(irq[0]);
        bus.tick(1050);
        assertEquals(11, fb.vsyncCount());
        assertTrue(irq[0]);
        bus.reset();
        assertFalse(irq[0]);
        assertEquals(0, fb.frontPage());
    }

    @Test
    void pngRoundTripsThroughImageIo() throws IOException {
        for (int i = 0; i < 12; i++) fb.pixels()[i] = i * 0x0102_0304;
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(fb.toPng()));
        assertEquals(4, img.getWidth());
        assertEquals(3, img.getHeight());
        for (int i = 0; i < 12; i++) assertEquals(fb.frame()[i], img.getRGB(i % 4, i / 4));
        assertThrows(IllegalArgumentException.class, () -> Png.encode(2, 2, new int[3]));
    }

    @Property(tries = 30)
    void pngEncodesArbitraryImages(@ForAll @IntRange(min = 1, max = 40) int w, @ForAll @IntRange(min = 1, max = 40) int h,
                                   @ForAll long seed) throws IOException {
        int[] px = new java.util.Random(seed).ints(w * h).toArray();
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(Png.encode(w, h, px)));
        for (int i = 0; i < w * h; i++) assertEquals(px[i] | 0xFF00_0000, img.getRGB(i % w, i / w));
    }
}
