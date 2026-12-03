package io.github.alenewport.silicon.asm.riscv;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.asm.LineEntry;
import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Relocation;
import io.github.alenewport.silicon.asm.Section;
import io.github.alenewport.silicon.asm.Symbol;
import io.github.alenewport.silicon.elf.ElfObjects;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Compares the assembler with LLVM: each {@code asm/golden/*.s} was assembled by llvm-mc into the
 * committed {@code .o} (see {@code tools/asm-golden/gen.sh}); our output must have the same section
 * bytes, alignment, relocations and global symbols.
 */
class AsmGoldenTest {
    static Path golden() throws URISyntaxException {
        return Path.of(AsmGoldenTest.class.getResource("/asm/golden/LLVM_VERSION").toURI()).getParent();
    }

    @TestFactory
    Stream<DynamicTest> matchesLlvm() throws Exception {
        List<Path> sources;
        try (Stream<Path> s = Files.list(golden())) {
            sources = s.filter(p -> p.toString().endsWith(".s")).sorted().toList();
        }
        assertFalse(sources.isEmpty());
        return sources.stream().map(src -> DynamicTest.dynamicTest(src.getFileName().toString(), () -> compare(src)));
    }

    private static void compare(Path src) throws IOException {
        String name = src.getFileName().toString();
        int xlen = Integer.parseInt(name.substring(2, 4));
        ObjectFile ours = Assembler.assemble(name, Files.readString(src), xlen);
        ObjectFile llvm = ElfObjects.read(src.resolveSibling(name.replace(".s", ".o")));
        for (Section want : llvm.sections()) {
            Section got = ours.section(want.name());
            assertNotNull(got, name + ": missing section " + want.name());
            assertEquals(want.alignment(), got.alignment(), name + ": alignment of " + want.name());
            assertEquals(want.nobits(), got.nobits(), name + ": type of " + want.name());
            if (!want.nobits()) {
                for (int i = 0; i < Math.min(want.data().length, got.data().length); i++)
                    if (want.data()[i] != got.data()[i])
                        fail(String.format("%s: %s+0x%x (%s): llvm %s, ours %s", name, want.name(), i, line(got, i),
                                hex(want.data(), i), hex(got.data(), i)));
            }
            assertEquals(want.size(), got.size(), name + ": size of " + want.name());
            assertEquals(relocs(llvm, want), relocs(ours, got), name + ": relocations of " + want.name());
        }
        assertEquals(globals(llvm), globals(ours), name + ": global symbols");
    }

    private static String line(Section s, long offset) {
        for (LineEntry e : s.lines()) if (offset >= e.offset() && offset < e.offset() + e.size()) return e.file() + ":" + e.line();
        return "?";
    }

    private static String hex(byte[] d, int i) {
        int a = i & ~3;
        StringBuilder b = new StringBuilder();
        for (int k = Math.min(d.length, a + 4) - 1; k >= a; k--) b.append(String.format("%02x", d[k]));
        return b.toString();
    }

    /** Relocations keyed by what they refer to: global names, or section+offset for local symbols. */
    private static List<String> relocs(ObjectFile o, Section s) {
        List<String> out = new ArrayList<>();
        for (Relocation r : s.relocations()) {
            String target = "-";
            long addend = r.addend();
            if (r.symbol() >= 0) {
                Symbol sym = o.symbols().get(r.symbol());
                if (sym.binding() == Symbol.Binding.LOCAL && sym.section() >= 0) {
                    target = o.sections().get(sym.section()).name();
                    addend += sym.value();
                } else {
                    target = sym.name();
                }
            }
            out.add(String.format("0x%x %s %s%+d", r.offset(), Relocs.name(r.type()), target, addend));
        }
        out.sort(null);
        return out;
    }

    private static TreeSet<String> globals(ObjectFile o) {
        TreeSet<String> out = new TreeSet<>();
        for (Symbol s : o.symbols()) {
            if (s.binding() == Symbol.Binding.LOCAL) continue;
            String sec = s.section() >= 0 ? o.sections().get(s.section()).name() : s.section() == Symbol.UNDEFINED ? "UND" : "ABS";
            out.add(s.name() + " " + s.binding() + " " + sec + " " + s.value());
        }
        return out;
    }
}
