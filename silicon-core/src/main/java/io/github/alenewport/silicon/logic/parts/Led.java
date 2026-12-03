package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/** One-bit indicator. Input: {@code in}. Lit only when the input is a known 1. */
public final class Led extends Part {
    public Led() { super(new int[]{1}, new int[0]); }

    public boolean isOn() { return input(0) != null && input(0).value().isOne(); }

    @Override
    public void compute(Value[] in, Value[] out) { }

    @Override
    public String typeName() { return "LED"; }
}
