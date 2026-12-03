package io.github.alenewport.silicon.asm.riscv;

import java.util.ArrayList;
import java.util.List;

/**
 * Expansion of the {@code li} pseudo-instruction into base-ISA instructions. The strategy builds the
 * constant from its most significant part down (lui/addi(w), then slli + addi steps), then tries a
 * few shorter alternatives: shifting out trailing zeros, rounding the low 13 bits, shifting in
 * leading zeros with srli, and inverting with xori. On these inputs it produces the same sequences
 * as the LLVM assembler, which the golden tests check.
 */
final class Li {
    private Li() { }

    /** One instruction; the first reads x0 (or is lui), later ones read and write rd. */
    record Step(String op, long imm) { }

    static List<Step> sequence(long v, boolean rv64) {
        List<Step> best = core(v, rv64);
        if ((v & 0xFFF) != 0 && (v & 1) == 0 && best.size() >= 2) {
            int tz = Long.numberOfTrailingZeros(v);
            long shifted = v >> tz;
            List<Step> alt = core(shifted, rv64);
            if (alt.size() + 1 < best.size() || Isa.fitsSigned(shifted, 6)) {
                alt.add(new Step("slli", tz));
                best = alt;
            }
        }
        if (best.size() <= 2) return best;
        // Only 64-bit constants get here.
        if ((v & 0xFFF) != 0 && (v & 0x1800) == 0x1000) {
            long imm12 = -(0x800 - (v & 0xFFF));
            List<Step> alt = core(v - imm12, rv64);
            if (alt.size() + 1 < best.size()) {
                alt.add(new Step("addi", imm12));
                best = alt;
            }
        }
        if (v > 0 && best.size() > 2) best = withSrli(v, best);
        if (v < 0 && best.size() > 3) {
            List<Step> alt = withSrli(~v, new ArrayList<>());
            if (!alt.isEmpty() && alt.size() + 1 < best.size()) {
                alt.add(new Step("xori", -1));
                best = alt;
            }
        }
        return best;
    }

    /** Builds positive {@code v} shifted left to bit 63 and then shifted back with srli, if shorter. */
    private static List<Step> withSrli(long v, List<Step> best) {
        int lz = Long.numberOfLeadingZeros(v);
        long low = (1L << lz) - 1;
        for (long shifted : new long[] {v << lz | low, v << lz & ~low}) {
            List<Step> alt = core(shifted, true);
            if (alt.size() + 1 < best.size() || best.isEmpty() && shifted != 0) {
                alt.add(new Step("srli", lz));
                best = alt;
            }
        }
        return best;
    }

    private static List<Step> core(long v, boolean rv64) {
        List<Step> out = new ArrayList<>();
        core(v, rv64, out);
        return out;
    }

    private static void core(long v, boolean rv64, List<Step> out) {
        if (v == (int) v) {
            int hi = Isa.hi20(v), lo = Isa.lo12(v);
            if (hi != 0) out.add(new Step("lui", hi));
            // On RV64 addiw is only needed when lui's sign-extended result plus lo leaves the int32 range.
            long sum = (long) (hi << 12) + lo;
            if (lo != 0 || hi == 0) out.add(new Step(rv64 && sum != (int) sum ? "addiw" : "addi", lo));
            return;
        }
        long lo = Isa.lo12(v);
        v -= lo;
        int shift = 0;
        if (v != (int) v) {
            shift = Long.numberOfTrailingZeros(v);
            v >>= shift;
            if (shift > 12 && !Isa.fitsSigned(v, 12) && v << 12 == (int) (v << 12)) {
                shift -= 12;
                v <<= 12;
            }
        }
        core(v, rv64, out);
        if (shift != 0) out.add(new Step("slli", shift));
        if (lo != 0) out.add(new Step("addi", lo));
    }
}
