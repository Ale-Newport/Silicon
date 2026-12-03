package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Value;

/**
 * A declared signal of one module instance: a net ({@code wire}, ports) or a variable ({@code reg},
 * {@code integer}). Elaboration attaches the simulator net and, for variables, the driver that
 * holds the variable's value.
 */
final class Var {
    final String name;
    final Ast.Pos pos;
    /** input, output, inout or null. */
    final String dir;
    final boolean reg;
    final boolean signed;
    final int msb;
    final int lsb;
    /** Initial value of a variable (X unless an initializer was given). */
    Value init;

    String path;
    Net net;
    RegDriver driver;

    Var(String name, Ast.Pos pos, String dir, boolean reg, boolean signed, int msb, int lsb) {
        this.name = name;
        this.pos = pos;
        this.dir = dir;
        this.reg = reg;
        this.signed = signed;
        this.msb = msb;
        this.lsb = lsb;
    }

    int width() { return Math.abs(msb - lsb) + 1; }

    /** Storage position of bit {@code index}, or -1 if it lies outside the declared range. */
    int position(long index) {
        if (msb >= lsb) return index >= lsb && index <= msb ? (int) (index - lsb) : -1;
        return index >= msb && index <= lsb ? (int) (lsb - index) : -1;
    }

    /** Current value: a variable's procedural value, otherwise the resolved net value. */
    Value read() { return driver != null ? driver.current() : net.value(); }
}
