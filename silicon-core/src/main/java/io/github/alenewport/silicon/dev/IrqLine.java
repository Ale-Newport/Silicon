package io.github.alenewport.silicon.dev;

/**
 * A level-sensitive interrupt wire from a device to an interrupt controller. Devices call
 * {@link #set} whenever their interrupt condition changes; calling it with an unchanged level is
 * harmless.
 */
@FunctionalInterface
public interface IrqLine {
    /** A line connected to nothing. */
    IrqLine NONE = level -> { };

    void set(boolean level);
}
