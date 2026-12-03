package io.github.alenewport.silicon.logic;

/** Raised when a simulation cannot proceed: non-convergent loops, exhausted budgets, bad wiring. */
public class SimulationException extends RuntimeException {
    public SimulationException(String message) { super(message); }
}
