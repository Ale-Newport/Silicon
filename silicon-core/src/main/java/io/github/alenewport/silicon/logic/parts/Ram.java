package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;
import java.util.Arrays;

/**
 * Circuit-level RAM with synchronous write and asynchronous read. Inputs: {@code addr, din, we,
 * clk}. Output: {@code dout = mem[addr]} (all X while the address is not fully known).
 *
 * <p>On a rising edge with {@code we} = 1, {@code din} is stored at {@code addr}. Uncertain writes
 * (unknown {@code we}, address bits or clock) merge {@code din} into every cell they might have
 * written, so the affected bits become X. Contents survive a simulator reset, like a loaded image;
 * call {@link #clear()} to zero them.
 */
public final class Ram extends Part {
    public static final int MAX_ADDRESS_BITS = 20;

    private final int dataBits;
    private final Value[] mem;
    private Value lastClk = Value.Z;

    public Ram(int addressBits, int dataBits) {
        super(new int[]{checkAddressBits(addressBits), dataBits, 1, 1}, new int[]{dataBits});
        this.dataBits = dataBits;
        this.mem = new Value[1 << addressBits];
        clear();
    }

    static int checkAddressBits(int bits) {
        if (bits < 1 || bits > MAX_ADDRESS_BITS) throw new IllegalArgumentException("address width must be 1.." + MAX_ADDRESS_BITS + ": " + bits);
        return bits;
    }

    @Override
    public boolean isSequential() { return true; }

    public int size() { return mem.length; }

    public void clear() { Arrays.fill(mem, Value.of(dataBits, 0)); }

    public Value read(int address) { return mem[address]; }

    /** Stores {@code words} starting at {@code start} (each truncated to the data width). */
    public void load(int start, long... words) {
        if (start < 0 || start + words.length > mem.length) throw new IllegalArgumentException("load past end of " + mem.length + "-word RAM");
        for (int i = 0; i < words.length; i++) mem[start + i] = Value.of(dataBits, words[i]);
    }

    @Override
    public void observe(Value[] in) {
        Value clk = in[3], prev = lastClk;
        lastClk = clk;
        int edge = Values.risingEdge(prev, clk);
        if (edge == 0) return;
        Value we = edge > 0 ? in[2].zToX() : in[2].zToX().and(Value.X);
        if (we.isZero()) return;
        Value addr = in[0], data = in[1].zToX();
        if (addr.isFullyKnown() && we.isOne()) {
            mem[(int) addr.val()] = data;
            return;
        }
        for (int i = 0; i < mem.length; i++) if (Values.candidate(addr, i)) mem[i] = Values.merge(mem[i], data);
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        out[0] = in[0].isFullyKnown() ? mem[(int) in[0].val()] : Value.allX(dataBits);
    }

    @Override
    public void resetState() { lastClk = Value.Z; }

    @Override
    protected Object saveState() { return new Object[]{lastClk, mem.clone()}; }

    @Override
    protected void restoreState(Object s) {
        Object[] a = (Object[]) s;
        lastClk = (Value) a[0];
        Value[] saved = (Value[]) a[1];
        System.arraycopy(saved, 0, mem, 0, mem.length);
    }

    @Override
    public String typeName() { return "RAM"; }
}
