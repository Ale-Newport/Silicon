package io.github.alenewport.silicon.logic.parts;

import io.github.alenewport.silicon.logic.Value;

/**
 * Behaviour of a component expressed without the event simulator, so that both the event-driven
 * {@link io.github.alenewport.silicon.logic.Simulator} and the compiled cycle engine run the same
 * code. Values passed in are the resolved input nets (Z for an unconnected pin).
 *
 * <p>Combinational parts only implement {@link #compute}. Sequential parts keep state that
 * {@link #observe} updates (clock edges, asynchronous controls, transparent latches); their outputs
 * are a function of that state and, for parts such as an asynchronous-read RAM, of the inputs.
 */
public interface CycleModel {
    /** Writes every output from the inputs and the current state. Must not change state. */
    void compute(Value[] in, Value[] out);

    /** Updates state from the inputs. Called before {@link #compute} each time inputs change. */
    default void observe(Value[] in) { }

    /** Returns the state to its power-on value. */
    default void resetState() { }
}
