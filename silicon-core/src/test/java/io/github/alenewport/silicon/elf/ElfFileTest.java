package io.github.alenewport.silicon.elf;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Section;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

class ElfFileTest {
    static byte[] resource(String name) {
        try (InputStream in = ElfFileTest.class.getResourceAsStream(name)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void readsLlvmObject() {
        ElfFile elf = ElfFile.parse(resource("/asm/golden/rv32-relocs.o"));
        assertFalse(elf.is64());
        assertEquals(ElfFile.ET_REL, elf.type());
        assertNotNull(elf.section(".text"));
        ObjectFile o = ElfObjects.toObject(elf, "rv32-relocs.o");
        assertEquals(32, o.xlen());
        Section text = o.section(".text");
        assertTrue(text.isExec() && text.isAlloc());
        assertFalse(text.relocations().isEmpty());
        assertTrue(o.section(".bss").nobits());
        assertNull(o.section(".comment"), "non-allocated sections are dropped");
        assertEquals(64, ElfFile.parse(resource("/asm/golden/rv64-base.o")).xlen());
    }

    @Test
    void rejectsMalformedHeaders() {
        byte[] good = resource("/asm/golden/rv32-relocs.o");
        assertEquals("not an ELF file", assertThrows(ElfException.class, () -> ElfFile.parse(new byte[3])).getMessage());
        byte[] be = good.clone();
        be[5] = 2;
        assertEquals("only little-endian ELF is supported", assertThrows(ElfException.class, () -> ElfFile.parse(be)).getMessage());
        byte[] arm = good.clone();
        arm[18] = 40;
        assertTrue(assertThrows(ElfException.class, () -> ElfFile.parse(arm)).getMessage().contains("not a RISC-V"));
        assertTrue(assertThrows(ElfException.class, () -> ElfFile.parse(Arrays.copyOf(good, 200))).getMessage().contains("outside the file"));
        byte[] shoff = good.clone();
        shoff[35] = 0x7F; // e_shoff far beyond the end
        assertThrows(ElfException.class, () -> ElfFile.parse(shoff));
    }

    /** Corrupting any bytes must produce a clean ElfException (or a valid parse), never another failure. */
    @Property(tries = 3000, seed = "1")
    void corruptedFilesFailCleanly(@ForAll @IntRange(min = 0, max = 2000) int pos, @ForAll byte value,
                                   @ForAll @IntRange(min = 0, max = 2000) int pos2, @ForAll byte value2, @ForAll boolean wide) {
        byte[] d = resource(wide ? "/asm/golden/rv64-base.o" : "/asm/golden/rv32-relocs.o");
        d[pos % d.length] = value;
        d[pos2 % d.length] = value2;
        try {
            ElfFile elf = ElfFile.parse(d);
            elf.symbols();
            for (ElfFile.SectionHeader s : elf.sections()) {
                elf.contents(s);
                if (s.type() == ElfFile.SHT_RELA) elf.relocations(s);
            }
            ElfObjects.toObject(elf, "fuzz.o");
        } catch (ElfException expected) {
            // fine
        }
    }
}
