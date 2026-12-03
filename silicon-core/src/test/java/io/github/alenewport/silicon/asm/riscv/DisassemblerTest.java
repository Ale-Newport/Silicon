package io.github.alenewport.silicon.asm.riscv;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Section;
import java.util.Map;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import org.junit.jupiter.api.Test;

class DisassemblerTest {
    /** Random valid words: a random table entry with random bits in every free field. */
    @Provide
    Arbitrary<Integer> words() {
        return Arbitraries.of(Isa.ops()).flatMap(op -> Arbitraries.integers().map(r -> op.match() | r & ~op.mask()));
    }

    static int word(ObjectFile o, int index) {
        byte[] d = o.section(".text").data();
        int i = index * 4;
        return d[i] & 0xFF | (d[i + 1] & 0xFF) << 8 | (d[i + 2] & 0xFF) << 16 | d[i + 3] << 24;
    }

    private static void roundTrip(int w, int xlen, boolean aliases) {
        if (Disassembler.decode(w, xlen) == null) return;
        String text = new Disassembler(xlen, aliases, null).disassemble(w, 0);
        ObjectFile o = Assembler.assemble("rt.s", text, xlen);
        Section s = o.section(".text");
        assertEquals(4, s.size(), text);
        assertTrue(s.relocations().isEmpty(), text);
        assertEquals(Integer.toHexString(w), Integer.toHexString(word(o, 0)), text);
    }

    @Property(tries = 3000, seed = "20261203")
    void roundTripsRv32(@ForAll("words") int w) {
        roundTrip(w, 32, false);
        roundTrip(w, 32, true);
    }

    @Property(tries = 3000, seed = "20261203")
    void roundTripsRv64(@ForAll("words") int w) {
        roundTrip(w, 64, false);
        roundTrip(w, 64, true);
    }

    @Property(tries = 2000, seed = "20261203")
    void arbitraryWordsNeverCrash(@ForAll int w) {
        roundTrip(w, 32, true);
        roundTrip(w, 64, false);
    }

    @Test
    void canonicalText() {
        Disassembler d = new Disassembler(64, false, null);
        assertEquals("addi a0, a1, -5", d.disassemble(0xFFB58513, 0));
        assertEquals("lui a0, 0x12345", d.disassemble(0x12345537, 0));
        assertEquals("sd ra, 8(sp)", d.disassemble(0x00113423, 0));
        assertEquals("amoadd.w.aqrl a2, a1, (a0)", d.disassemble(0x06b5262f, 0));
        assertEquals("csrrs a0, mstatus, zero", d.disassemble(0x30002573, 0));
        assertEquals("fence iorw, iorw", d.disassemble(0x0ff0000f, 0));
        assertEquals("fence.tso", d.disassemble(0x8330000f, 0));
        assertEquals("slli a0, a0, 40", d.disassemble(0x02851513, 0));
        assertEquals(".word 0x00000000", d.disassemble(0, 0));
        assertEquals(".word 0x02851513", new Disassembler(32).disassemble(0x02851513, 0), "shamt 40 is RV64 only");
        assertEquals(".word 0x0000003b", new Disassembler(32).disassemble(0x0000003b, 0), "addw is RV64 only");
    }

    @Test
    void aliasesAndSymbols() {
        Map<Long, String> syms = Map.of(0x80000010L, "loop");
        Disassembler d = new Disassembler(32, true, syms::get);
        assertEquals("nop", d.disassemble(0x00000013, 0));
        assertEquals("ret", d.disassemble(0x00008067, 0));
        assertEquals("li a0, -1", d.disassemble(0xfff00513, 0));
        assertEquals("j loop", d.disassemble(0x0100006f, 0x80000000L));
        assertEquals("bnez a0, -16", d.disassemble(0xfe0518e3, 0x80000000L));
        assertEquals("csrr a0, mhartid", d.disassemble(0xf1402573, 0));
        assertEquals("unimp", d.disassemble(0xc0001073, 0));
        String listing = d.listing(new byte[] {0x13, 0, 0, 0, 0x6f, 0, 0, 0}, 0x8000000cL);
        assertEquals("8000000c: 00000013  nop\nloop:\n80000010: 0000006f  j loop\n", listing);
    }
}
