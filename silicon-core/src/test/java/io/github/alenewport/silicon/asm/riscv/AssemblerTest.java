package io.github.alenewport.silicon.asm.riscv;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.asm.AsmException;
import io.github.alenewport.silicon.asm.Diagnostic;
import io.github.alenewport.silicon.asm.LineEntry;
import io.github.alenewport.silicon.asm.ObjectFile;
import io.github.alenewport.silicon.asm.Relocation;
import io.github.alenewport.silicon.asm.Section;
import io.github.alenewport.silicon.asm.Symbol;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

class AssemblerTest {
    static ObjectFile asm(String src) { return Assembler.assemble("t.s", src, 32); }

    static int[] words(ObjectFile o, String section) {
        byte[] d = o.section(section).data();
        int[] w = new int[d.length / 4];
        for (int i = 0; i < w.length; i++)
            w[i] = d[4 * i] & 0xFF | (d[4 * i + 1] & 0xFF) << 8 | (d[4 * i + 2] & 0xFF) << 16 | d[4 * i + 3] << 24;
        return w;
    }

    static List<Diagnostic> errors(String src) {
        AsmException e = assertThrows(AsmException.class, () -> asm(src));
        return e.diagnostics();
    }

    static Diagnostic error(String src) {
        List<Diagnostic> d = errors(src);
        assertEquals(1, d.size(), d.toString());
        return d.getFirst();
    }

    /** Evaluates an li sequence the way the CPU would. */
    static long run(List<Li.Step> seq, boolean rv64) {
        long x = 0;
        for (Li.Step s : seq) {
            x = switch (s.op()) {
                case "lui" -> (int) (s.imm() << 12);
                case "addi" -> x + s.imm();
                case "addiw" -> (int) (x + s.imm());
                case "slli" -> x << s.imm();
                case "srli" -> x >>> s.imm();
                case "xori" -> x ^ s.imm();
                default -> throw new AssertionError(s.op());
            };
            if (!rv64) x = (int) x;
        }
        return x;
    }

    @Property(tries = 5000, seed = "20261203")
    void liMaterializesEveryConstant(@ForAll long v, @ForAll int v32) {
        List<Li.Step> seq = Li.sequence(v, true);
        assertEquals(v, run(seq, true));
        assertTrue(seq.size() <= 8, seq::toString);
        List<Li.Step> seq32 = Li.sequence(v32, false);
        assertEquals(v32, run(seq32, false));
        assertTrue(seq32.size() <= 2);
        for (Li.Step s : seq32) assertNotEquals("addiw", s.op());
    }

    @Test
    void diagnosticsCarryFileLineAndColumn() {
        Diagnostic d = error("nop\n  addi a0, a1, 4096\n");
        assertEquals(new Diagnostic("t.s", 2, 16, "immediate 4096 out of range [-2048, 2047]"), d);
        assertEquals("t.s:2:16: error: immediate 4096 out of range [-2048, 2047]", d.toString());
        assertEquals("unknown instruction 'frob'", error("  frob a0").message());
        assertEquals(3, error("  frob a0").column());
        assertEquals("expected a register, got 'q9'", error("add a0, a1, q9").message());
        assertEquals("'add' expects 3 operands, got 2", error("add a0, a1").message());
        assertEquals("'sw' expects 2 operands, got 0", error("sw").message());
        assertEquals("unknown directive '.frob'", error(".frob").message());
        assertEquals("division by zero", error(".word 1 / 0").message());
        assertEquals("symbol 'x' is already defined", error("x: nop\nx: nop").message());
        assertEquals("undefined local label 1", error("j 1f").message());
        assertEquals("no previous definition of local label 2", error("j 2b").message());
        assertEquals("'addw' requires RV64", error("addw a0, a1, a2").message());
        assertEquals("unsupported .option pic", error(".option pic").message());
        assertEquals("unknown CSR 'mfoo'", error("csrr a0, mfoo").message());
        assertEquals("cannot emit instructions into NOBITS section .bss", error(".bss\nnop").message());
        assertEquals("missing .endm for .macro", error(".macro m\nnop").message());
        assertEquals("circular definition of 'b'", error(".equ a, b + 1\n.equ b, a\n.word a").message());
        assertTrue(error("lui a0, %lo(x)").message().contains("%lo is not allowed with lui"));
        assertTrue(error("j 5000000").message().contains("out of range"));
        assertTrue(error("beq a0, a1, 3").message().contains("must be even"));
        assertTrue(error("li a0, 0x100000000").message().contains("does not fit in 32 bits"));
        assertTrue(error("li a0, later\n.equ later, 1").message().contains("defined before"));
        assertTrue(error(".byte 256").message().contains("does not fit"));
        assertTrue(error("addi a0, a0, \"s\"").message().contains("unexpected"));
        assertTrue(error("li a0, 99999999999999999999").message().contains("does not fit in 64 bits"));
    }

    @Test
    void reportsEveryErrorAndHonoursLineMarkers() {
        List<Diagnostic> d = errors("# 10 \"orig.S\"\nfoo a0\nnop\nbar\n");
        assertEquals(2, d.size());
        assertEquals("orig.S", d.get(0).file());
        assertEquals(10, d.get(0).line());
        assertEquals(12, d.get(1).line());
    }

    @Test
    void localLabelsAndForwardReferences() {
        int[] w = words(asm("1: j 1f\n1: j 1b\nj 1b\n"), ".text");
        assertEquals(Isa.withImmJ(0x6F, 4), w[0]);
        assertEquals(Isa.withImmJ(0x6F, 0), w[1], "a label on the same line precedes the instruction");
        assertEquals(Isa.withImmJ(0x6F, -4), w[2]);
    }

    @Test
    void statementsSeparatedBySemicolonsWithComments() {
        ObjectFile o = asm("li a0, 1; li a1, 2 # comment ; not a statement\n/* block\n comment */ nop /* x */; nop");
        assertEquals(4, words(o, ".text").length);
    }

    @Test
    void macrosAndRept() {
        ObjectFile o = asm("""
                .macro twice r, v
                addi \\r, \\r, \\v ; addi \\r, \\r, \\v
                .endm
                .macro init; .endm
                init
                twice a0, 3
                .rept 3
                .rept 2
                nop
                .endr
                .endr
                """);
        int[] w = words(o, ".text");
        assertEquals(8, w.length);
        assertEquals(0x00350513, w[0]);
        assertEquals(0x00000013, w[7]);
        assertTrue(error(".rept 10\n.rept 10\n.rept 10\n.rept 10\n.rept 10\n.rept 10\n.rept 10\nnop\n.endr\n.endr\n.endr\n.endr\n.endr\n.endr\n.endr")
                .message().contains("too many statements"));
    }

    @Test
    void boundsHostileInput() {
        assertTrue(error(".zero 0x7fffffff").message().contains("out of range"));
        String sections = "";
        for (int i = 0; i < 5; i++) sections += ".section .d" + i + ", \"a\"\n.space 0x3F00000\n";
        assertTrue(error(sections).message().contains("sections together exceed"));
        assertTrue(error(".p2align 40").message().contains("exponent"));
        assertTrue(error("li a0, " + "(".repeat(5000) + "1" + ")".repeat(5000)).message().contains("nested too deeply"));
        assertTrue(error(".word 1" + "+1".repeat(10_000)).message().contains("nested too deeply"));
        assertTrue(error(".rept -1\n.endr").message().contains("out of range"));
        assertTrue(error(".macro m\nm\n.endm\nm").message().contains("nesting too deep"));
    }

    @Test
    void externalBranchesEmitRelocations() {
        ObjectFile o = asm(".globl g\ng: beq a0, a1, ext\nbnez a0, g\n");
        List<Relocation> r = o.section(".text").relocations();
        assertEquals(2, r.size());
        assertEquals(Relocs.BRANCH, r.get(0).type());
        assertEquals("ext", o.symbols().get(r.get(0).symbol()).name());
        assertEquals(Relocs.BRANCH, r.get(1).type());
        assertEquals(4, r.get(1).offset());
    }

    /**
     * A chain of n branches that each reach their target exactly until the next one is widened, plus
     * a last branch that is out of range from the start: n + 1 assembly rounds.
     */
    static String branchCascade(int n) {
        java.util.TreeMap<Integer, String> at = new java.util.TreeMap<>();
        for (int i = 0; i < n; i++) {
            at.put(2100 * i, "bne a0, a1, L" + i);
            at.put(2100 * i + 4092, "L" + i + ": nop");
        }
        at.put(2100 * n, "beq a0, a1, far");
        at.put(2100 * n + 5000, "far: nop");
        StringBuilder b = new StringBuilder();
        int pos = 0;
        for (var e : at.entrySet()) {
            if (e.getKey() > pos) b.append(".zero ").append(e.getKey() - pos).append('\n');
            b.append(e.getValue()).append('\n');
            pos = e.getKey() + 4;
        }
        return b.toString();
    }

    @Test
    void longBranchesAndGnuCompatibilityForms() {
        assertArrayEquals(words(asm("addi a0, a1, 5\nori gp, gp, 1\nslli t0, t0, 3"), ".text"),
                words(asm(".equ K, 3\nadd a0, a1, 5\nor gp, gp, 1\nsll t0, t0, K"), ".text"));
        assertEquals("expected a register, got '5'", error("sub a0, a1, 5").message());
        // zeros may go to .bss, other values may not
        assertEquals(10, asm(".bss\n.word 0, 0\n.half 0").section(".bss").size());
        assertEquals("cannot store a non-zero value in NOBITS section .bss", error(".bss\n.word 1").message());
        assertTrue(error(".bss\nx: .word x").message().contains("non-zero"));
        // branch relaxation converges over several rounds and widens every branch of the chain
        ObjectFile o = asm(branchCascade(5));
        assertEquals(2100 * 5 + 5000 + 4 + 4 * 6, o.section(".text").size());
        assertEquals(0x00b50463, words(o, ".text")[0], "bne inverted to beq a0, a1, .+8");
        // a chain that needs more rounds than allowed, and a long branch whose jal is out of range
        assertTrue(error(branchCascade(30)).message().contains("branch target out of range"));
        assertTrue(error("beq a0, a1, x\n.zero 0x100000\nx: nop").message().contains("out of range"));
    }

    @Test
    void symbolsSectionsAndSourceMap() {
        ObjectFile o = asm("""
                .text
                .globl start
                start: nop
                .weak hook
                call hook
                .section .tohost,"aw",@progbits
                .p2align 6
                tohost: .dword 0
                .bss
                buf: .zero 32
                .equ SIZE, 32
                .globl SIZE
                """);
        Symbol start = o.symbol("start"), hook = o.symbol("hook"), tohost = o.symbol("tohost"), size = o.symbol("SIZE");
        assertEquals(Symbol.Binding.GLOBAL, start.binding());
        assertEquals(Symbol.Binding.WEAK, hook.binding());
        assertFalse(hook.isDefined());
        assertEquals(Symbol.Binding.LOCAL, tohost.binding());
        assertEquals(Symbol.ABSOLUTE, size.section());
        assertEquals(32, size.value());
        Section th = o.section(".tohost");
        assertEquals(Section.ALLOC | Section.WRITE, th.flags());
        assertEquals(64, th.alignment());
        Section bss = o.section(".bss");
        assertTrue(bss.nobits());
        assertEquals(32, bss.size());
        assertEquals(List.of(new LineEntry(0, 4, "t.s", 3), new LineEntry(4, 8, "t.s", 5)), o.section(".text").lines());
    }

    @Test
    void rv64Assembly() {
        ObjectFile o = Assembler.assemble("t.s", "li a0, 0x123456789abcdef0\nld a1, 8(sp)\nsext.w a0, a0", 64);
        int[] w = words(o, ".text");
        assertEquals(0x00813583, w[w.length - 2]);
        assertEquals(0x0005051b, w[w.length - 1]);
    }
}
