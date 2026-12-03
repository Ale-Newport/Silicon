package io.github.alenewport.silicon.elf;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.asm.riscv.Assembler;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Checks the riscv-tests images built by tools/riscv-tests/build.sh and their manifest. */
class RiscvTestImagesTest {
    record Entry(String name, int xlen, long entry, long tohost, long fromhost, long memSize, String ownAsm) { }

    static List<Entry> manifest() {
        List<Entry> out = new ArrayList<>();
        for (String line : new String(ElfFileTest.resource("/riscv-tests/manifest.txt"), StandardCharsets.UTF_8).split("\n")) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] f = line.trim().split("\\s+");
            assertEquals(7, f.length, line);
            out.add(new Entry(f[0], Integer.parseInt(f[1]), Long.decode(f[2]), Long.decode(f[3]), Long.decode(f[4]),
                    Long.parseLong(f[5]), f[6]));
        }
        return out;
    }

    static Entry entry(String name) {
        return manifest().stream().filter(e -> e.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void manifestDescribesEveryImage() {
        Map<String, Integer> perSuite = new TreeMap<>();
        for (Entry e : manifest()) {
            perSuite.merge(e.name().substring(0, e.name().indexOf('-')), 1, Integer::sum);
            byte[] img = ElfFileTest.resource("/riscv-tests/" + e.name() + ".img");
            assertEquals(e.name().startsWith("rv64") ? 64 : 32, e.xlen(), e.name());
            assertEquals(Linker.DEFAULT_BASE, e.entry(), e.name());
            assertTrue(img.length > 0 && img.length <= e.memSize(), e.name());
            assertEquals(0, e.tohost() % 64, "tohost is 64-byte aligned in riscv_test.h");
            assertEquals(e.tohost() + 64, e.fromhost(), e.name());
            assertTrue(e.fromhost() + 8 <= e.entry() + e.memSize(), e.name());
            assertEquals("identical", e.ownAsm(), e.name() + ": the Silicon assembler reproduces the clang image");
        }
        assertEquals(Map.of("rv32ua", 10, "rv32ui", 43, "rv32um", 8, "rv64ua", 19, "rv64ui", 55, "rv64um", 13), perSuite);
    }

    /** Preprocessed sources kept by build.sh: the Silicon assembler and linker reproduce the images. */
    @ParameterizedTest
    @ValueSource(strings = {"rv32ui-p-simple", "rv32ui-p-add", "rv32um-p-mulh", "rv64ui-p-ld_st", "rv64ua-p-lrsc"})
    void siliconToolchainReproducesImage(String name) {
        Entry e = entry(name);
        String src = new String(ElfFileTest.resource("/riscv-tests/src/" + name + ".s"), StandardCharsets.UTF_8);
        LinkedImage img = Linker.link(List.of(Assembler.assemble(name + ".s", src, e.xlen())));
        assertArrayEquals(ElfFileTest.resource("/riscv-tests/" + name + ".img"), img.image());
        assertEquals(e.entry(), img.entry());
        assertEquals(e.tohost(), img.symbol("tohost"));
        assertEquals(e.memSize(), img.memSize());
        String file = img.lineAt(img.entry()).file();
        assertTrue(file.endsWith("/" + name.substring(name.lastIndexOf('-') + 1) + ".S"), "source map follows cpp line markers: " + file);
    }
}
