package io.github.alenewport.silicon.elf;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Relocation;
import io.github.alenewport.silicon.asm.Section;
import io.github.alenewport.silicon.asm.Symbol;
import io.github.alenewport.silicon.asm.riscv.Assembler;
import io.github.alenewport.silicon.asm.riscv.Relocs;
import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.Ram;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class LinkerTest {
    static String text(String name) { return new String(ElfFileTest.resource(name), StandardCharsets.UTF_8); }

    static ObjectFile clang(String name) { return ElfObjects.toObject(ElfFile.parse(ElfFileTest.resource("/asm/link/" + name)), name); }

    static ObjectFile asm(String name, int xlen) { return Assembler.assemble(name, text("/asm/link/" + name), xlen); }

    static LinkedImage program(String variant, boolean ownAlign) {
        int xlen = variant.startsWith("rv64") ? 64 : 32;
        List<ObjectFile> objs = new ArrayList<>(List.of(asm("start.s", xlen), clang("main." + variant + ".o"), clang("lib." + variant + ".o")));
        objs.add(ownAlign ? asm("align.s", xlen) : clang("align." + variant + ".o"));
        return Linker.link(objs);
    }

    /** Runs the C fixture: main() checks calls, data, jump tables, weak/common symbols and alignment. */
    @ParameterizedTest
    @ValueSource(strings = {"rv32", "rv32-norelax", "rv64", "rv64-norelax"})
    void clangProgramRunsCorrectly(String variant) {
        LinkedImage img = program(variant, false);
        assertEquals(Linker.DEFAULT_BASE, img.entry(), "_start in .text.init comes first");
        assertEquals(img.entry(), img.symbol("_start"));
        assertEquals(0, new MiniRv(img).run(img.entry(), 100_000), "bit mask of failed checks in main.c");
        assertNotNull(img.symbol("tentative"), "common symbol allocated");
        assertNull(img.symbol("weak_missing"));
        assertEquals("hook", img.labels().apply(img.symbol("hook")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"rv32", "rv64"})
    void relaxedObjectsLinkLikeUnrelaxedOnes(String xlen) {
        assertArrayEquals(program(xlen + "-norelax", false).image(), program(xlen, false).image(),
                "R_RISCV_ALIGN trimming must reproduce the -mno-relax layout");
    }

    @ParameterizedTest
    @ValueSource(strings = {"rv32", "rv64"})
    void siliconAssemblerMatchesClangAfterLinking(String xlen) {
        LinkedImage ours = program(xlen + "-norelax", true), clang = program(xlen, false);
        assertArrayEquals(clang.image(), ours.image());
        assertEquals(clang.symbol("aligned_span"), ours.symbol("aligned_span"));
    }

    @Test
    void sourceMapAndListing() {
        LinkedImage img = program("rv32", false);
        assertEquals("start.s", img.lineAt(img.entry()).file());
        assertEquals(6, img.lineAt(img.entry()).line());
        assertNull(img.lineAt(img.symbol("main")), "clang objects carry no line info");
    }

    @ParameterizedTest
    @ValueSource(strings = {"rv32", "rv64"})
    void executableElfRoundTripsAndLoads(String xlen) {
        LinkedImage img = program(xlen, false);
        ElfFile elf = ElfFile.parse(ElfWriter.executable(img));
        assertEquals(img.entry(), elf.entry());
        assertEquals(img.xlen(), elf.xlen());
        Bus bus = new Bus();
        Ram ram = new Ram("ram", 1 << 20);
        bus.map(Linker.DEFAULT_BASE, ram);
        ElfLoader.Program p = ElfLoader.load(elf, bus);
        assertEquals(img.entry(), p.entry());
        assertEquals(img.symbol("main"), p.symbols().get("main"));
        for (int i = 0; i < img.image().length; i++) assertEquals(img.image()[i], ram.data()[i], "byte " + i);
        Bus bus2 = new Bus();
        Ram ram2 = new Ram("ram", 1 << 20);
        bus2.map(Linker.DEFAULT_BASE, ram2);
        assertEquals(img.entry(), img.loadInto(bus2));
        assertArrayEquals(ram.data(), ram2.data());
    }

    @Test
    void tooManySectionsForElfAreRejected() {
        StringBuilder src = new StringBuilder();
        for (int i = 0; i < ElfFile.SHN_LORESERVE - 4; i++) src.append(".section .d").append(i).append(", \"a\"\n.byte 1\n");
        ObjectFile o = Assembler.assemble("many.s", src.toString(), 32);
        assertTrue(assertThrows(ElfException.class, () -> ElfWriter.relocatable(o)).getMessage().contains("too many sections"));
    }

    @Test
    void relocatableElfRoundTrips() {
        ObjectFile o = Assembler.assemble("r.s", text("/asm/golden/rv32-relocs.s"), 32);
        ObjectFile back = ElfObjects.toObject(ElfFile.parse(ElfWriter.relocatable(o)), "r.o");
        assertEquals(o.sections().size(), back.sections().size());
        for (int i = 0; i < o.sections().size(); i++) {
            Section a = o.sections().get(i), b = back.sections().get(i);
            assertEquals(a.name(), b.name());
            assertArrayEquals(a.data(), b.data());
            assertEquals(a.size(), b.size());
            assertEquals(a.relocations(), b.relocations());
        }
        assertEquals(o.symbols(), back.symbols());
    }

    // ---- errors ----

    static ObjectFile src(String s) { return Assembler.assemble("x.s", s, 32); }

    static String linkError(ObjectFile... objs) {
        return assertThrows(LinkException.class, () -> Linker.link(List.of(objs))).getMessage();
    }

    @Test
    void reportsSymbolProblems() {
        assertTrue(linkError(src("call nowhere\ncall nowhere2")).contains("undefined symbol nowhere2"));
        assertTrue(linkError(src(".globl f\nf: ret"), src(".globl f\nf: ret")).contains("duplicate symbol f in x.s and x.s"));
        assertTrue(linkError(src("nop"), Assembler.assemble("y.s", "nop", 64)).contains("is RV64 but x.s is RV32"));
        assertTrue(assertThrows(LinkException.class, () -> Linker.link(List.of(src("nop")), Linker.DEFAULT_BASE, "boot"))
                .getMessage().contains("entry symbol boot is not defined"));
        // weak definitions lose to strong ones; undefined weak resolves to 0
        LinkedImage img = Linker.link(List.of(src(".weak f\nf: nop\n.globl _start\n_start: call f\n.word g\n.weak g"), src(".globl f\nf: ret")));
        assertEquals(Linker.DEFAULT_BASE + 16, img.symbol("f"));
        assertEquals(4, img.entry() - Linker.DEFAULT_BASE);
    }

    @Test
    void reportsRangeAndUnsupportedRelocations() {
        String far = linkError(src(".globl f\nf: j g"), src(".zero 0x200000\n.globl g\ng: ret"));
        assertTrue(far.contains("R_RISCV_JAL at x.s(.text+0x0): value 0x200004 out of range"), far);
        ObjectFile tls = new ObjectFile("tls.o", 32, 0,
                List.of(new Section(".text", Section.ALLOC | Section.EXEC, false, 4, new byte[8], 8,
                        List.of(new Relocation(0, Relocs.TPREL_HI20, 0, 0)), List.of())),
                List.of(new Symbol("ext", Symbol.UNDEFINED, 0, 0, Symbol.Binding.WEAK, Symbol.Type.NOTYPE)));
        assertTrue(linkError(tls).contains("unsupported relocation R_RISCV_TPREL_HI20 at tls.o(.text+0x0) (thread-local"));
        ObjectFile align = new ObjectFile("al.o", 32, 0,
                List.of(new Section(".text", Section.ALLOC | Section.EXEC, false, 4, new byte[16], 16,
                        List.of(new Relocation(0, Relocs.ALIGN, -1, 12)), List.of())), List.of());
        assertTrue(linkError(align).contains("R_RISCV_ALIGN to 16 bytes at al.o(.text+0x0) exceeds the section alignment 4"));
    }

    @Test
    void trimsAlignPaddingAndMovesSymbols() {
        // 4 bytes of code, then 12 bytes of NOP padding marked for 16-byte alignment, then a label.
        byte[] code = new byte[20];
        ObjectFile o = new ObjectFile("al.o", 32, 0,
                List.of(new Section(".text", Section.ALLOC | Section.EXEC, false, 16, code, 20,
                        List.of(new Relocation(4, Relocs.ALIGN, -1, 12), new Relocation(16, Relocs.R32, 0, 0)), List.of())),
                List.of(new Symbol("after", 0, 16, 0, Symbol.Binding.GLOBAL, Symbol.Type.NOTYPE)));
        LinkedImage img = Linker.link(List.of(o));
        assertEquals(20, img.image().length, "4 + 12 is already 16-aligned: all padding is kept");
        ObjectFile shifted = new ObjectFile("al.o", 32, 0,
                List.of(new Section(".text", Section.ALLOC | Section.EXEC, false, 16, new byte[24], 24,
                        List.of(new Relocation(8, Relocs.ALIGN, -1, 12), new Relocation(20, Relocs.R32, 0, 0)), List.of())),
                List.of(new Symbol("after", 0, 20, 0, Symbol.Binding.GLOBAL, Symbol.Type.NOTYPE)));
        LinkedImage s = Linker.link(List.of(shifted));
        assertEquals(20, s.image().length, "only 8 of the 12 padding bytes are kept");
        assertEquals(Linker.DEFAULT_BASE + 16, s.symbol("after"));
        assertEquals(0x13, s.image()[8] & 0xFF, "kept padding is NOPs");
        assertEquals(Linker.DEFAULT_BASE + 16, (s.image()[16] & 0xFFL) | (s.image()[17] & 0xFFL) << 8 | (s.image()[18] & 0xFFL) << 16 | (s.image()[19] & 0xFFL) << 24);
    }
}
