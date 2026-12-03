package io.github.alenewport.silicon.os;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.Size;
import org.junit.jupiter.api.Test;

class SfsImageTest {
    @Test
    void buildsAndReadsBackFilesAndKernel() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("readme.txt", "hello\n".getBytes(StandardCharsets.UTF_8));
        files.put("big", new byte[1300]);
        files.get("big")[1299] = 7;
        byte[] kernel = {1, 2, 3};
        byte[] img = SfsImage.build(kernel, files, Set.of("big"), 64, 1);
        assertEquals(64 * 512, img.length);
        assertArrayEquals(kernel, SfsImage.kernel(img));
        var list = SfsImage.list(img);
        assertEquals(2, list.size());
        assertEquals(SfsImage.FLAG_EXEC, list.get(1).flags());
        assertEquals(3, list.get(0).start(), "kernel occupies sector 2, files follow");
        Map<String, byte[]> back = SfsImage.read(img);
        assertArrayEquals(files.get("readme.txt"), back.get("readme.txt"));
        assertArrayEquals(files.get("big"), back.get("big"));
    }

    @Test
    void rejectsOverflowAndCorruptImages() {
        assertThrows(IllegalArgumentException.class, () -> SfsImage.build(new byte[0], Map.of("x", new byte[64 * 512]), Set.of(), 64, 1));
        byte[] img = SfsImage.build(new byte[0], Map.of("a", new byte[10]), Set.of(), 8, 1);
        img[512 + 48] = 100; // start sector beyond the image
        assertThrows(IllegalArgumentException.class, () -> SfsImage.list(img));
        assertThrows(IllegalArgumentException.class, () -> SfsImage.list(new byte[1024]));
    }

    @Property(tries = 200)
    void corruptedImagesFailCleanly(@ForAll @Size(max = 4096) byte[] junk) {
        byte[] img = new byte[Math.max(1024, (junk.length + 511) / 512 * 512)];
        System.arraycopy(junk, 0, img, 0, junk.length);
        try {
            SfsImage.read(img);
            SfsImage.kernel(img);
        } catch (IllegalArgumentException expected) {
            // rejected with a message
        }
    }
}
