package io.github.alenewport.silicon.isa;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A validated instruction-set description, produced by {@link IsaLoader}. Immutable once loaded.
 *
 * <p>Instruction bits: a format of {@code length} bits occupies {@code length / cellBits}
 * consecutive memory cells. The instruction word is assembled from those cells in the ISA's
 * endianness (little: the first cell holds the least significant bits). Field bit ranges index
 * that word. Bits not covered by any field must be zero.
 */
public final class IsaSpec {
    public enum Endian { LITTLE, BIG }

    public enum Role { NONE, PC, SP, FLAGS }

    /** How a field's bits are interpreted by the assembler, disassembler and semantics. */
    public enum FieldKind {
        /** Fixed by each instruction (any field may be fixed; this kind documents intent). */
        OPCODE,
        /** Index into the register file; written as a register name. */
        REGISTER,
        /** Unsigned immediate, 0 .. 2^w-1. */
        UIMM,
        /** Signed two's-complement immediate, -2^(w-1) .. 2^(w-1)-1; sign-extended in semantics. */
        SIMM,
        /** Immediate accepting -2^(w-1) .. 2^w-1 in assembly, stored as w bits, unsigned in semantics. */
        IMM,
        /** Signed offset: target = next instruction address + offset * scale; semantics see the target. */
        PCREL
    }

    /** A named special register. {@code flags} maps flag names to bit positions (role FLAGS only). */
    public record Register(String name, int width, Role role, Map<String, Integer> flags) { }

    /** The general-purpose register file; {@code names.get(i)} is register {@code i}. */
    public record RegisterFile(String name, int count, int width, List<String> names) { }

    /** A bit field [lo, lo+width) of an instruction word. */
    public record Field(String name, int lo, int width, FieldKind kind, int scale) {
        public int hi() { return lo + width - 1; }

        public long mask() { return IsaSpec.mask(width) << lo; }

        public long extract(long word) { return (word >>> lo) & IsaSpec.mask(width); }
    }

    public record Format(String name, int length, List<Field> fields) {
        public Field field(String name) {
            for (Field f : fields) if (f.name.equals(name)) return f;
            return null;
        }

        public int indexOf(String name) {
            for (int i = 0; i < fields.size(); i++) if (fields.get(i).name.equals(name)) return i;
            return -1;
        }
    }

    /** One instruction: fixed field values, assembler syntax, compiled semantics. */
    public static final class Instruction {
        final String mnemonic;
        final Format format;
        final Map<String, Long> fixed;
        final String syntax;
        final List<Lexer.Tok> syntaxTokens;
        final int cycles;
        final boolean microcoded;
        final String description;
        final long mask, match;
        final int line;
        Rtl.Ex[] ops;
        int temps;

        Instruction(String mnemonic, Format format, Map<String, Long> fixed, String syntax, List<Lexer.Tok> syntaxTokens,
                    int cycles, boolean microcoded, String description, int line) {
            this.mnemonic = mnemonic;
            this.format = format;
            this.fixed = Collections.unmodifiableMap(fixed);
            this.syntax = syntax;
            this.syntaxTokens = syntaxTokens;
            this.cycles = cycles;
            this.microcoded = microcoded;
            this.description = description;
            this.line = line;
            long m = IsaSpec.mask(format.length), v = 0;
            for (Field f : format.fields) {
                if (fixed.containsKey(f.name)) v |= fixed.get(f.name) << f.lo;
                else m &= ~f.mask();
            }
            this.mask = m;
            this.match = v;
        }

        public String mnemonic() { return mnemonic; }
        public Format format() { return format; }
        public Map<String, Long> fixed() { return fixed; }
        /** Operand template, e.g. {@code rd, [rs + imm]}; field names are placeholders. */
        public String syntax() { return syntax; }
        /** Cycle cost: the schema's {@code cycles}, or the number of micro-ops when microcoded. */
        public int cycles() { return microcoded ? ops.length : cycles; }
        public boolean microcoded() { return microcoded; }
        public String description() { return description; }
        /** Bits that are fixed (opcode fields and uncovered bits) and their required values. */
        public long mask() { return mask; }
        public long match() { return match; }
        /** Length in memory cells. */
        int cells(int cellBits) { return format.length / cellBits; }

        @Override
        public String toString() { return syntax.isEmpty() ? mnemonic : mnemonic + " " + syntax; }
    }

    final String name, id, description;
    final int wordSize, dataWidth, addressWidth, cellBits;
    final long memoryCells;
    final Endian endian;
    final List<Register> registers;
    final RegisterFile registerFile;
    final List<Format> formats;
    final List<Instruction> instructions;
    final int pcSlot, spSlot;

    IsaSpec(String name, String id, String description, int wordSize, int dataWidth, int addressWidth, Endian endian,
            long memoryCells, int cellBits, List<Register> registers, RegisterFile registerFile, List<Format> formats,
            List<Instruction> instructions) {
        this.name = name;
        this.id = id;
        this.description = description;
        this.wordSize = wordSize;
        this.dataWidth = dataWidth;
        this.addressWidth = addressWidth;
        this.endian = endian;
        this.memoryCells = memoryCells;
        this.cellBits = cellBits;
        this.registers = List.copyOf(registers);
        this.registerFile = registerFile;
        this.formats = List.copyOf(formats);
        this.instructions = Collections.unmodifiableList(instructions);
        int pc = -1, sp = -1;
        for (int i = 0; i < registers.size(); i++) {
            if (registers.get(i).role == Role.PC) pc = i;
            if (registers.get(i).role == Role.SP) sp = i;
        }
        this.pcSlot = pc;
        this.spSlot = sp;
    }

    public String name() { return name; }
    public String id() { return id; }
    public String description() { return description; }
    public int wordSize() { return wordSize; }
    public int dataWidth() { return dataWidth; }
    public int addressWidth() { return addressWidth; }
    public Endian endian() { return endian; }
    public long memoryCells() { return memoryCells; }
    public int cellBits() { return cellBits; }
    public List<Register> registers() { return registers; }
    /** The register file, or null if the ISA has none. */
    public RegisterFile registerFile() { return registerFile; }
    public List<Format> formats() { return formats; }
    public List<Instruction> instructions() { return instructions; }
    public Register pc() { return registers.get(pcSlot); }

    /** Number of register slots: special registers then register-file entries. */
    int slotCount() { return registers.size() + (registerFile == null ? 0 : registerFile.count); }

    /** Register-file entry {@code i} slot. */
    int fileSlot(int i) { return registers.size() + i; }

    int specialSlot(String name) {
        for (int i = 0; i < registers.size(); i++) if (registers.get(i).name.equals(name)) return i;
        return -1;
    }

    /** Register-file index of a register name (case-insensitive), or -1. */
    public int registerIndex(String name) {
        if (registerFile == null) return -1;
        for (int i = 0; i < registerFile.count; i++) if (registerFile.names.get(i).equalsIgnoreCase(name)) return i;
        return -1;
    }

    static long mask(int width) { return width >= 64 ? -1L : (1L << width) - 1; }

    /** Converts an instruction word of {@code bits} to cell-stream order (first cell lowest). */
    long toStream(long word, int bits) {
        if (endian == Endian.LITTLE) return word;
        int n = bits / cellBits;
        long cm = mask(cellBits), out = 0;
        for (int k = 0; k < n; k++) out |= ((word >>> ((n - 1 - k) * cellBits)) & cm) << (k * cellBits);
        return out;
    }

    /** Inverse of {@link #toStream}: the transform swaps cell order, so it is its own inverse. */
    long fromStream(long stream, int bits) { return toStream(stream, bits); }
}
