package io.github.alenewport.silicon.isa;

import io.github.alenewport.silicon.isa.IsaSpec.Field;
import io.github.alenewport.silicon.isa.IsaSpec.FieldKind;
import io.github.alenewport.silicon.isa.IsaSpec.Instruction;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds the instruction at an address of a cell array. Candidates are pre-filtered by a table
 * indexed with the first bits of the cell stream (when the shortest instruction is at most 16
 * bits), so decoding costs a lookup plus one or two mask compares.
 */
final class Decoder {
    private final IsaSpec spec;
    private final Instruction[] all;
    private final Instruction[][] table;
    private final int tableBits, maxCells;

    Decoder(IsaSpec spec) {
        this.spec = spec;
        this.all = spec.instructions.toArray(new Instruction[0]);
        int min = 64, max = 0;
        for (Instruction i : all) {
            min = Math.min(min, i.format.length());
            max = Math.max(max, i.format.length());
        }
        this.maxCells = max / spec.cellBits;
        this.tableBits = min <= 16 ? min : 0;
        if (tableBits == 0) {
            table = null;
            return;
        }
        table = new Instruction[1 << tableBits][];
        long tm = IsaSpec.mask(tableBits);
        long[] sm = new long[all.length], sv = new long[all.length];
        for (int k = 0; k < all.length; k++) {
            sm[k] = spec.toStream(all[k].mask, all[k].format.length()) & tm;
            sv[k] = spec.toStream(all[k].match, all[k].format.length()) & tm;
        }
        List<Instruction> l = new ArrayList<>();
        for (int v = 0; v < table.length; v++) {
            l.clear();
            for (int k = 0; k < all.length; k++) if ((v & sm[k]) == sv[k]) l.add(all[k]);
            table[v] = l.toArray(new Instruction[0]);
        }
    }

    /** Result of a successful decode. */
    record Decoded(Instruction ins, long word, int cells) { }

    /** Decodes at {@code addr}; returns null for an illegal or truncated instruction. */
    Decoded decode(long[] mem, long addr) {
        if (addr < 0 || addr >= mem.length) return null;
        int avail = (int) Math.min(maxCells, mem.length - addr);
        int cb = spec.cellBits;
        long cm = IsaSpec.mask(cb), stream = 0;
        for (int k = 0; k < avail; k++) stream |= (mem[(int) addr + k] & cm) << (k * cb);
        Instruction[] cands = table == null ? all : table[(int) (stream & IsaSpec.mask(tableBits))];
        for (Instruction i : cands) {
            int len = i.format.length(), cells = len / cb;
            if (cells > avail) continue;
            long word = spec.fromStream(stream & IsaSpec.mask(len), len);
            if ((word & i.mask) != i.match || !registersValid(i, word)) continue;
            return new Decoded(i, word, cells);
        }
        return null;
    }

    private boolean registersValid(Instruction i, long word) {
        if (spec.registerFile == null) return true;
        for (Field f : i.format.fields())
            if (f.kind() == FieldKind.REGISTER && f.extract(word) >= spec.registerFile.count()) return false;
        return true;
    }

    /** Operand value of field {@code f} as the semantics see it (pcrel fields become targets). */
    static long fieldValue(IsaSpec spec, Field f, long word, long nextPc) {
        long raw = f.extract(word);
        if (f.kind() != FieldKind.PCREL) return raw;
        return (nextPc + Rtl.sx(raw, f.width()) * f.scale()) & IsaSpec.mask(spec.addressWidth);
    }
}
