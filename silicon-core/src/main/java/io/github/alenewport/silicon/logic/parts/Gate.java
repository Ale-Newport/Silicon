package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;

/** Bitwise n-input gate: AND, OR, XOR and their inversions. */
public final class Gate extends Component {
    public enum Op { AND, OR, XOR, NAND, NOR, XNOR }

    private final Op op;

    public Gate(Op op, int inputs, int width) {
        super(repeat(inputs, width), new int[]{width});
        if (inputs < 2) throw new IllegalArgumentException("a gate needs at least 2 inputs");
        this.op = op;
    }

    public Gate(Op op) { this(op, 2, 1); }

    static int[] repeat(int n, int w) {
        int[] a = new int[n];
        java.util.Arrays.fill(a, w);
        return a;
    }

    public Op op() { return op; }

    /** Pure function used by both the event engine and the compiled engine. */
    public static Value apply(Op op, Value[] in) {
        Value r = in[0];
        for (int i = 1; i < in.length; i++) {
            r = switch (op) {
                case AND, NAND -> r.and(in[i]);
                case OR, NOR -> r.or(in[i]);
                case XOR, XNOR -> r.xor(in[i]);
            };
        }
        if (in.length == 1) r = r.zToX();
        return switch (op) {
            case NAND, NOR, XNOR -> r.not();
            default -> r;
        };
    }

    @Override
    protected void evaluate(Simulator sim) {
        Value[] in = new Value[inputCount()];
        for (int i = 0; i < in.length; i++) in[i] = in(i);
        out(sim, 0, apply(op, in));
    }

    @Override
    public String typeName() { return op.name(); }
}
