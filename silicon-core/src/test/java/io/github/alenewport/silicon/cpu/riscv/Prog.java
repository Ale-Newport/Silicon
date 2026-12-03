package io.github.alenewport.silicon.cpu.riscv;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/** Test helper: a list of {@link Asm}-encoded instructions with labels for branch and jump offsets. */
public final class Prog {
    private final List<IntUnaryOperator> code = new ArrayList<>(); // receives the instruction's own offset
    private final Map<String, Integer> labels = new HashMap<>();

    public Prog emit(int... insns) {
        for (int i : insns) code.add(at -> i);
        return this;
    }

    public Prog label(String name) {
        if (labels.put(name, 4 * code.size()) != null) throw new IllegalArgumentException("duplicate label " + name);
        return this;
    }

    /** An instruction encoded from the byte offset to {@code label}, e.g. {@code to("loop", o -> Asm.bne(1, 2, o))}. */
    public Prog to(String label, IntUnaryOperator encode) {
        code.add(at -> {
            Integer target = labels.get(label);
            if (target == null) throw new IllegalArgumentException("unknown label " + label);
            return encode.applyAsInt(target - at);
        });
        return this;
    }

    /** Loads a 32-bit constant (lui + addi). */
    public Prog li(int rd, int value) {
        int hi = (value + 0x800) >>> 12, lo = value - (hi << 12);
        return emit(Asm.lui(rd, hi & 0xFFFFF), Asm.addi(rd, rd, lo));
    }

    /** Byte offset of a label from the start of the program. */
    public int offset(String label) { return labels.get(label); }

    public int[] words() {
        int[] w = new int[code.size()];
        for (int i = 0; i < w.length; i++) w[i] = code.get(i).applyAsInt(4 * i);
        return w;
    }

    public byte[] bytes() {
        ByteBuffer b = ByteBuffer.allocate(4 * code.size()).order(ByteOrder.LITTLE_ENDIAN);
        for (int w : words()) b.putInt(w);
        return b.array();
    }
}
