package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/** Base for library components whose behaviour is a {@link CycleModel}. */
public abstract class Part extends Component implements CycleModel {
    protected Part(int[] inWidths, int[] outWidths) {
        super(inWidths, outWidths);
    }

    /** True when input pin {@code i} is wired to a net. */
    protected final boolean connected(int i) { return input(i) != null; }

    @Override
    protected void init(Simulator sim) {
        resetState();
        emit(sim, readInputs());
    }

    @Override
    protected final void evaluate(Simulator sim) {
        Value[] in = readInputs();
        observe(in);
        emit(sim, in);
    }

    private Value[] readInputs() {
        Value[] in = new Value[inputCount()];
        for (int i = 0; i < in.length; i++) in[i] = in(i);
        return in;
    }

    private void emit(Simulator sim, Value[] in) {
        Value[] out = new Value[outputCount()];
        compute(in, out);
        for (int i = 0; i < out.length; i++) out(sim, i, out[i]);
    }

    static int[] widths(int count, int width) {
        int[] a = new int[count];
        java.util.Arrays.fill(a, width);
        return a;
    }

    static int[] append(int[] a, int... more) {
        int[] r = java.util.Arrays.copyOf(a, a.length + more.length);
        System.arraycopy(more, 0, r, a.length, more.length);
        return r;
    }

    static int checkSelectBits(int selBits) {
        if (selBits < 1 || selBits > 8) throw new IllegalArgumentException("select width must be 1..8: " + selBits);
        return selBits;
    }

    /** Bits needed to hold an index below {@code n} (at least 1). */
    static int indexBits(int n) {
        return Math.max(1, 32 - Integer.numberOfLeadingZeros(n - 1));
    }
}
