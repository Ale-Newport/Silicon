package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Read-only memory. Input: {@code addr}. Output: {@code data}. Words past the end of the given
 * contents read 0; an address with unknown bits reads all X.
 */
public final class Rom extends Part {
    private final int dataBits;
    private final long[] words;

    public Rom(int addressBits, int dataBits, long... contents) {
        super(new int[]{Ram.checkAddressBits(addressBits)}, new int[]{dataBits});
        if (contents.length > 1 << addressBits)
            throw new IllegalArgumentException(contents.length + " words do not fit a " + addressBits + "-bit address space");
        this.dataBits = dataBits;
        this.words = new long[contents.length];   // only the given words: the rest read 0
        for (int i = 0; i < contents.length; i++) words[i] = contents[i] & Value.mask(dataBits);
    }

    public long read(int address) { return address < words.length ? words[address] : 0; }

    @Override
    public void compute(Value[] in, Value[] out) {
        out[0] = in[0].isFullyKnown() ? Value.of(dataBits, read((int) in[0].val())) : Value.allX(dataBits);
    }

    @Override
    public String typeName() { return "ROM"; }
}
