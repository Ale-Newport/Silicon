package io.github.alenewport.silicon.isa;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.isa.IsaSpec.Field;
import io.github.alenewport.silicon.isa.IsaSpec.FieldKind;
import io.github.alenewport.silicon.isa.IsaSpec.Instruction;
import java.util.List;
import java.util.Random;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;

/** Disassemble-then-assemble must reproduce the original bits, for every bundled ISA. */
class RoundTripTest {
    private static final List<IsaSpec> SPECS = IsaLoader.BUNDLED.stream().map(IsaLoader::bundled).toList();
    private static final List<Disassembler> DIS = SPECS.stream().map(Disassembler::new).toList();

    private static void assertReassembles(IsaSpec spec, Disassembler dis, long[] mem, long addr) {
        Disassembler.Line line = dis.line(mem, addr);
        assertTrue(line.legal(), "decodes");
        Program p = Assembler.assembleOrThrow(spec, ".org " + addr + "\n" + line.text());
        long[] img = p.image();
        for (int k = 0; k < line.cells(); k++)
            assertEquals(mem[(int) addr + k], img[(int) addr + k], () -> spec.id() + " '" + line.text() + "' at " + addr);
    }

    /** Encodes a random instance of a random instruction and checks the round trip. */
    @Property(tries = 1500)
    void randomInstructionsRoundTrip(@ForAll @IntRange(max = 2) int which, @ForAll long seed) {
        IsaSpec spec = SPECS.get(which);
        Random r = new Random(seed);
        Instruction ins = spec.instructions().get(r.nextInt(spec.instructions().size()));
        long word = ins.match();
        for (Field f : ins.format().fields()) {
            if (ins.fixed().containsKey(f.name())) continue;
            long v = f.kind() == FieldKind.REGISTER ? r.nextInt(spec.registerFile().count()) : r.nextLong() & IsaSpec.mask(f.width());
            word |= v << f.lo();
        }
        int cells = ins.format().length() / spec.cellBits();
        long[] mem = new long[(int) spec.memoryCells()];
        long addr = r.nextLong(spec.memoryCells() - cells + 1);
        long stream = spec.toStream(word, ins.format().length());
        for (int k = 0; k < cells; k++) mem[(int) addr + k] = (stream >>> (k * spec.cellBits())) & IsaSpec.mask(spec.cellBits());
        Disassembler.Line line = DIS.get(which).line(mem, addr);
        assertEquals(ins.mnemonic(), line.text().split(" ")[0]);
        assertReassembles(spec, DIS.get(which), mem, addr);
    }

    /** Random memory contents: whatever decodes must reassemble to the same cells. */
    @Property(tries = 1500)
    void randomBitsThatDecodeRoundTrip(@ForAll @IntRange(max = 2) int which, @ForAll long seed) {
        IsaSpec spec = SPECS.get(which);
        Random r = new Random(seed);
        long[] mem = new long[(int) spec.memoryCells()];
        long addr = r.nextLong(spec.memoryCells());
        for (int k = 0; k < 4 && addr + k < mem.length; k++) mem[(int) addr + k] = r.nextLong() & IsaSpec.mask(spec.cellBits());
        if (DIS.get(which).line(mem, addr).legal()) assertReassembles(spec, DIS.get(which), mem, addr);
    }
}
