package io.github.alenewport.silicon.isa;

import static io.github.alenewport.silicon.isa.TestIsas.assertDiag;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class AssemblerTest {
    static final IsaSpec BYTE = IsaLoader.bundled("byte8");
    static final IsaSpec WORD = IsaLoader.bundled("word16");

    private static long[] cells(Program p, int from, int n) {
        long[] img = p.image(), out = new long[n];
        System.arraycopy(img, from, out, 0, n);
        return out;
    }

    private static List<Diagnostic> errors(IsaSpec spec, String src) {
        Assembler.Result r = Assembler.assemble(spec, src);
        assertFalse(r.ok(), "expected errors");
        return r.diagnostics();
    }

    @Test
    void addressingModesSelectEncodings() {
        Program p = Assembler.assembleOrThrow(BYTE, """
                LD r1, #0x7F      ; immediate
                LD r1, [r2]       ; register indirect
                LD r1, [r2 + 3]   ; indexed
                LD r1, [0x40]     ; direct
                MOV r1, r2        ; register
                """);
        assertArrayEquals(new long[]{0xE4, 0x7F, 0x86, 0xC6, 0x03, 0xF4, 0x40, 0x16}, cells(p, 0, 8));
    }

    @Test
    void labelsDirectivesExpressionsAndBases() {
        Program p = Assembler.assembleOrThrow(BYTE, """
                        .equ BASE, 0x10
                        .equ COUNT, (BASE >> 2) + 1   // 5
                start:  JMP end
                        .org BASE
                data:   .byte 1, 0b101, 0o17, 'A', "hi", -1, COUNT * 2
                words:  .word $, end - start
                end:    HLT
                        .space 2
                """);
        assertEquals(0x10, p.symbol("data"));
        assertEquals(5, p.symbol("COUNT"));
        assertArrayEquals(new long[]{0x03, p.symbol("end")}, cells(p, 0, 2));
        assertArrayEquals(new long[]{1, 5, 15, 'A', 'h', 'i', 0xFF, 10}, cells(p, 0x10, 8));
        assertEquals(0x18, p.symbol("words"));
        assertArrayEquals(new long[]{0x18, p.symbol("end")}, cells(p, 0x18, 2), ".word: $ is the statement address");
        assertEquals(0x01, p.image()[(int) p.symbol("end")]);
        assertTrue(p.defined()[(int) p.symbol("end") + 2], ".space defines zero cells");
        assertEquals(0, p.entry());
    }

    @Test
    void wordDataUsesIsaEndianness() {
        Program p = Assembler.assembleOrThrow(WORD, ".word 0x1234, -2");
        assertArrayEquals(new long[]{0x34, 0x12, 0xFE, 0xFF}, cells(p, 0, 4));
    }

    @Test
    void pcRelativeBranchesAndRange() {
        Program p = Assembler.assembleOrThrow(WORD, "top: NOP\nBEQ r1, r2, top\nJMP top");
        // BEQ at 2, next = 4, target 0: offset -4 bytes = -2 words
        long beq = p.image()[2] | p.image()[3] << 8;
        assertEquals(0x7000 | 1 << 9 | 2 << 6 | 0x3E, beq);
        List<Diagnostic> ds = errors(WORD, "BEQ r1, r2, far\n.org 0x200\nfar: HLT");
        assertDiag(ds, 1, 13, "out of range");
        assertDiag(errors(WORD, "BEQ r1, r2, 3"), 1, 13, "not a multiple of 2");
    }

    @Test
    void diagnosticsHaveLineAndColumn() {
        assertDiag(errors(BYTE, "  FROB r1"), 1, 3, "unknown instruction 'FROB'");
        assertDiag(errors(BYTE, "LD r1, r2, r3"), 1, 4, "invalid operands for LD; expected LD rd, [rs] |");
        assertDiag(errors(BYTE, "\nJMP nowhere"), 2, 5, "undefined symbol 'nowhere'");
        assertDiag(errors(BYTE, "LD r0, #300"), 1, 9, "does not fit the 8-bit field 'imm'");
        assertDiag(errors(BYTE, "x: NOP\nx: NOP"), 2, 1, "already defined on line 1");
        assertDiag(errors(BYTE, "r1: NOP"), 1, 1, "register name");
        assertDiag(errors(BYTE, "NOP\n.org 0\nHLT"), 3, 1, "already used by line 1");
        assertDiag(errors(BYTE, ".org 0x100"), 1, 1, "outside memory");
        assertDiag(errors(BYTE, ".org later\nlater: NOP"), 1, 6, "undefined symbol 'later'");
        assertDiag(errors(BYTE, ".byte 1, , 2"), 1, 10, "missing value");
        assertDiag(errors(BYTE, ".byte 256"), 1, 7, "does not fit in 8 bits");
        assertDiag(errors(BYTE, ".word \"no\""), 1, 7, "only allowed in .byte");
        assertDiag(errors(BYTE, ".frob 1"), 1, 1, "unknown directive");
        assertDiag(errors(BYTE, ".equ a, b\n.equ b, a\nLD r0, #a"), 3, 9, "defined in terms of itself");
        assertDiag(errors(BYTE, "LD r0, #1/0"), 1, 10, "division by zero");
        assertDiag(errors(BYTE, "LD r0, #'x"), 1, 9, "unterminated character literal");
        assertDiag(errors(BYTE, ".org 0xFF\nJMP 0"), 2, 1, "past the end of memory");
        assertDiag(errors(BYTE, ".org 0\n.space 200\n.org 0\n.space 200"), 4, 1, "more than the 256 cells of memory");
    }

    @Test
    void deepExpressionsAreErrorsNotCrashes() {
        assertDiag(errors(BYTE, "LD r0, #" + "-".repeat(20_000) + "1"), 1, 210, "nested too deeply");
        assertDiag(errors(BYTE, ".byte " + "(".repeat(3000) + "1" + ")".repeat(3000)), 1, 208, "nested too deeply");
        assertDiag(errors(BYTE, ".byte 1" + "+1".repeat(3000)), 1, 409, "nested too deeply");
        StringBuilder chain = new StringBuilder(".equ a0, 1\n");
        for (int i = 1; i < 2_000; i++) chain.append(".equ a").append(i).append(", a").append(i - 1).append(" + 1\n");
        assertTrue(errors(BYTE, chain + "LD r0, #a1999").stream().anyMatch(d -> d.message().contains("nested too deeply through .equ")));
    }

    @Test
    void doublingEquChainsAreErrorsNotHangs() {
        StringBuilder chain = new StringBuilder(".equ c0, 1\n");
        for (int i = 1; i < 40; i++) chain.append(".equ c").append(i).append(", c").append(i - 1).append(" + c").append(i - 1).append("\n");
        List<Diagnostic> d = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> errors(BYTE, chain + ".byte c39 & 0"));
        assertTrue(d.stream().anyMatch(x -> x.message().contains("too many steps")), d.toString());
    }

    @Test
    void errorCountIsBounded() {
        String src = "FROB\n".repeat(1000);
        Assembler.Result r = Assembler.assemble(BYTE, src);
        assertEquals(100, r.diagnostics().size());
    }

    @Test
    void sourceMapLinksAddressesAndLines() {
        Program p = Assembler.assembleOrThrow(BYTE, "; header\nstart: LD r0, #1\n\nloop: JMP loop\nv: .byte 1, 2");
        assertEquals(2, p.lineAt(0));
        assertEquals(2, p.lineAt(1));
        assertEquals(4, p.lineAt(2));
        assertEquals(5, p.lineAt(5));
        assertEquals(-1, p.lineAt(9));
        assertEquals(2, p.addressOf(4));
        assertEquals(3, p.sourceMap().size());
        assertTrue(p.sourceMap().get(0).instruction());
        assertFalse(p.sourceMap().get(2).instruction());
    }

    @Test
    void disassemblerProducesReassemblableText() {
        Program p = Assembler.assembleOrThrow(BYTE, "LD r1, [r2 + 3]\nST [0x40], r3\nCALL 0x10\nNOP");
        Disassembler d = new Disassembler(BYTE);
        List<Disassembler.Line> lines = d.disassemble(p.image(), 0, 7);
        assertEquals(List.of("LD r1, [r2 + 3]", "ST [0x40], r3", "CALL 0x10", "NOP"), lines.stream().map(Disassembler.Line::text).toList());
        Program w = Assembler.assembleOrThrow(WORD, "LW r1, -2(r3)\nLI r2, 0xBEEF\nloop: BNE r1, r2, loop");
        List<Disassembler.Line> wl = new Disassembler(WORD).disassemble(w.image(), 0, 8);
        assertEquals(List.of("LW r1, -2(r3)", "LI r2, 0xbeef", "BNE r1, r2, 0x6"), wl.stream().map(Disassembler.Line::text).toList());
        long[] junk = new long[256];
        junk[0] = 0x0F; // op 0 sub 15 is unassigned in Byte-8
        Disassembler.Line bad = d.line(junk, 0);
        assertFalse(bad.legal());
        assertEquals(".byte 0xf", bad.text());
    }
}
