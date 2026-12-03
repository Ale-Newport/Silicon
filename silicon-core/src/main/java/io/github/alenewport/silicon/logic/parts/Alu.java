package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * n-bit arithmetic logic unit. Inputs: {@code a, b, op} (4 bits, the {@link Op} ordinal).
 * Outputs: {@code result, zero, negative, carry, overflow}.
 *
 * <p>{@code carry} is the unsigned carry out for ADD and the unsigned borrow ({@code a < b}) for SUB;
 * {@code overflow} is signed overflow for ADD and SUB. Both are 0 for the other operations. Shifts
 * use the low {@link Shifter#amountBits(int)} bits of {@code b} with {@link Shifter} semantics.
 * Bitwise operations keep known bits known; arithmetic, comparisons and an unknown op are
 * pessimistic. Op codes 13..15 are undefined and produce X.
 */
public final class Alu extends Part {
    public enum Op { ADD, SUB, AND, OR, XOR, NOR, NOT, SLT, SLTU, SHL, SHR, SRA, PASS }

    private static final Op[] OPS = Op.values();
    private final int width;

    public Alu(int width) {
        super(new int[]{width, width, 4}, new int[]{width, 1, 1, 1, 1});
        this.width = width;
    }

    @Override
    public void compute(Value[] in, Value[] out) {
        Value a = in[0].zToX(), b = in[1].zToX(), opv = in[2];
        Value xs = Value.allX(width);
        if (!opv.isFullyKnown() || opv.val() >= OPS.length) {
            out[0] = xs;
            out[1] = out[2] = out[3] = out[4] = Value.X;
            return;
        }
        Op op = OPS[(int) opv.val()];
        boolean known = a.isFullyKnown() && b.isFullyKnown();
        Value carry = Value.ZERO, overflow = Value.ZERO, r;
        switch (op) {
            case ADD, SUB -> {
                if (!known) {
                    r = xs;
                    carry = overflow = Value.X;
                } else {
                    long x = a.val(), y = b.val();
                    long s = op == Op.ADD ? x + y : x - y;
                    r = Value.of(width, s);
                    carry = Value.of((op == Op.ADD ? Arith.carry(x, y, s, width) : Arith.borrow(x, y, s, width)) == 1);
                    overflow = Value.of((op == Op.ADD ? Arith.addOverflow(x, y, s, width) : Arith.subOverflow(x, y, s, width)) == 1);
                }
            }
            case AND -> r = a.and(b);
            case OR -> r = a.or(b);
            case XOR -> r = a.xor(b);
            case NOR -> r = a.or(b).not();
            case NOT -> r = a.not();
            case SLT -> r = !known ? xs : Value.of(width,
                    Arith.signExtend(a.val(), width) < Arith.signExtend(b.val(), width) ? 1 : 0);
            case SLTU -> r = !known ? xs : Value.of(width, Long.compareUnsigned(a.val(), b.val()) < 0 ? 1 : 0);
            case SHL, SHR, SRA -> {
                Value amount = b.slice(0, Shifter.amountBits(width));
                r = amount.isFullyKnown() ? Arith.shift(a, amount.val(), Shifter.Kind.valueOf(op.name())) : xs;
            }
            case PASS -> r = a;
            default -> throw new AssertionError(op);
        }
        out[0] = r;
        out[1] = r.reduceOr().not();
        out[2] = r.bit(width - 1);
        out[3] = carry;
        out[4] = overflow;
    }

    @Override
    public String typeName() { return "ALU"; }
}
