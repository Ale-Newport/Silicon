package io.github.alenewport.silicon.isa;

import io.github.alenewport.silicon.isa.IsaSpec.Field;
import io.github.alenewport.silicon.isa.IsaSpec.Instruction;
import io.github.alenewport.silicon.isa.Lexer.Tok;
import java.util.ArrayList;
import java.util.List;

/** Turns memory back into assembly text accepted by {@link Assembler}. */
public final class Disassembler {
    /** One decoded line; illegal cells become {@code .byte} lines with {@code legal == false}. */
    public record Line(long address, int cells, long word, String text, boolean legal) { }

    private final IsaSpec spec;
    private final Decoder decoder;

    public Disassembler(IsaSpec spec) {
        this.spec = spec;
        this.decoder = new Decoder(spec);
    }

    /** Disassembles cells {@code [from, to)} of {@code memory}. */
    public List<Line> disassemble(long[] memory, long from, long to) {
        List<Line> out = new ArrayList<>();
        long a = Math.max(0, from);
        long end = Math.min(to, memory.length);
        while (a < end) {
            Line l = line(memory, a);
            out.add(l);
            a += l.cells;
        }
        return out;
    }

    /** Disassembles the single instruction at {@code addr}. */
    public Line line(long[] memory, long addr) {
        Decoder.Decoded d = decoder.decode(memory, addr);
        if (d == null) return new Line(addr, 1, memory[(int) addr], ".byte " + hex(memory[(int) addr]), false);
        return new Line(addr, d.cells(), d.word(), format(d.ins(), d.word(), addr), true);
    }

    /** Formats instruction {@code ins} with encoding {@code word} located at {@code addr}. */
    public String format(Instruction ins, long word, long addr) {
        if (ins.syntax.isEmpty()) return ins.mnemonic;
        long next = (addr + ins.cells(spec.cellBits)) & IsaSpec.mask(spec.addressWidth);
        StringBuilder sb = new StringBuilder(ins.mnemonic).append(' ');
        int copied = 0;
        String syn = ins.syntax;
        for (Tok t : ins.syntaxTokens) {
            Field f = t.kind() == Lexer.Kind.IDENT ? ins.format.field(t.text()) : null;
            if (f == null) continue;
            sb.append(syn, copied, t.off());
            long v = Decoder.fieldValue(spec, f, word, next);
            sb.append(switch (f.kind()) {
                case REGISTER -> spec.registerFile.names().get((int) v);
                case SIMM -> Long.toString(Rtl.sx(v, f.width()));
                case PCREL -> hex(v);
                default -> v < 10 ? Long.toString(v) : hex(v);
            });
            copied = t.end();
        }
        sb.append(syn, copied, syn.length());
        return sb.toString();
    }

    private static String hex(long v) { return "0x" + Long.toHexString(v); }
}
