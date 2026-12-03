package io.github.alenewport.silicon.isa.circuit;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.util.Arrays;

/**
 * Combinational read-only memory with one-bit pins: inputs are address bits (LSB first), outputs
 * are data bits (LSB first). Any unknown address bit makes every output X. Addresses past the
 * contents read as 0.
 */
public final class Rom extends Component {
    private final long[] contents;

    public Rom(int addressBits, int dataBits, long[] contents) {
        super(ones(addressBits), ones(dataBits));
        if (addressBits < 1 || addressBits > 24) throw new IllegalArgumentException("addressBits must be 1..24");
        this.contents = contents.clone();
    }

    private static int[] ones(int n) {
        int[] a = new int[n];
        Arrays.fill(a, 1);
        return a;
    }

    @Override
    protected void evaluate(Simulator sim) {
        int addr = 0;
        boolean known = true;
        for (int i = 0; i < inputCount(); i++) {
            Value b = in(i);
            if (!b.isFullyKnown()) known = false;
            else if (b.isOne()) addr |= 1 << i;
        }
        long word = known && addr < contents.length ? contents[addr] : 0;
        for (int i = 0; i < outputCount(); i++) out(sim, i, known ? Value.of(((word >>> i) & 1) == 1) : Value.X);
    }

    @Override
    public String typeName() { return "ROM"; }
}
