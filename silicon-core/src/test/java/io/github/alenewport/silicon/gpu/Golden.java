package io.github.alenewport.silicon.gpu;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.dev.Png;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/**
 * Golden-image comparison. Expected images live in
 * {@code src/test/resources/io/github/alenewport/silicon/gpu/golden/}. Run the tests with
 * {@code SILICON_UPDATE_GOLDEN=1} to (re)write them; on a mismatch the actual image is saved under
 * {@code build/golden-actual/} for inspection.
 */
final class Golden {
    private Golden() { }

    static void check(String name, int width, int height, int[] argb) throws IOException {
        byte[] png = Png.encode(width, height, argb);
        if ("1".equals(System.getenv("SILICON_UPDATE_GOLDEN"))) {
            Path p = Path.of("src/test/resources/io/github/alenewport/silicon/gpu/golden", name + ".png");
            Files.createDirectories(p.getParent());
            Files.write(p, png);
            return;
        }
        try (InputStream in = Golden.class.getResourceAsStream("golden/" + name + ".png")) {
            assertNotNull(in, "missing golden image " + name + ".png (run with SILICON_UPDATE_GOLDEN=1)");
            BufferedImage img = ImageIO.read(in);
            boolean same = img.getWidth() == width && img.getHeight() == height;
            for (int i = 0; same && i < argb.length; i++) same = img.getRGB(i % width, i / width) == (argb[i] | 0xFF00_0000);
            if (!same) {
                Path out = Path.of("build/golden-actual", name + ".png");
                Files.createDirectories(out.getParent());
                Files.write(out, png);
                fail("image differs from golden " + name + ".png; actual written to " + out.toAbsolutePath());
            }
        }
    }

    /** Places equally sized frames side by side. */
    static int[] strip(int width, int height, int[]... frames) {
        int[] out = new int[width * frames.length * height];
        for (int f = 0; f < frames.length; f++)
            for (int y = 0; y < height; y++) System.arraycopy(frames[f], y * width, out, y * width * frames.length + f * width, width);
        return out;
    }
}
