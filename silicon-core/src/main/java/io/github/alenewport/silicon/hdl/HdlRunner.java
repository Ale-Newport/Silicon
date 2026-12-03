package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.util.List;
import java.util.Map;

/**
 * Runs a Verilog testbench on the Silicon event simulator with bounded time, events and output.
 * Nothing touches the host: printed lines are returned in the {@link Result}.
 */
public final class HdlRunner {
    private HdlRunner() { }

    /**
     * Resource bounds. {@code maxTime}: last simulated time processed; {@code maxEvents}: total
     * simulator events; {@code maxOutputLines}: captured lines; {@code maxDeltaCycles}: delta
     * cycles per time step; {@code maxStatementsPerActivation}: statements a process may execute
     * without waiting (catches loops with no delay).
     */
    public record Limits(long maxTime, long maxEvents, int maxOutputLines, int maxDeltaCycles, int maxStatementsPerActivation) {
        public static final Limits DEFAULT = new Limits(1_000_000, 5_000_000, 10_000, 10_000, 1_000_000);

        public Limits {
            if (maxTime < 0 || maxEvents < 1 || maxOutputLines < 1 || maxDeltaCycles < 1 || maxStatementsPerActivation < 1)
                throw new IllegalArgumentException("limits must be positive");
        }
    }

    /** Why a run ended. */
    public enum Stop { FINISH, IDLE, TIME_LIMIT, EVENT_LIMIT, OUTPUT_LIMIT, ERROR }

    /**
     * Outcome of a run: printed lines, every signal's final value by hierarchical name, why and
     * when it stopped ({@code message} explains limits and errors), and the design and simulator
     * for waveform viewing. {@code simulator} is null only if the run failed at time 0 setup.
     */
    public record Result(List<String> output, Map<String, Value> values, Stop stop, String message, long time,
                         HdlDesign design, Simulator simulator) {
        public Netlist netlist() { return design.netlist(); }
    }

    public static Result run(String source, String topModule, Limits limits) {
        return run("<source>", source, topModule, limits);
    }

    /**
     * Parses, elaborates and simulates {@code topModule}. Syntax and elaboration errors throw
     * {@link HdlException}; run-time problems end the run with {@link Stop#ERROR}.
     */
    public static Result run(String file, String source, String topModule, Limits limits) {
        HdlDesign d = HdlDesign.elaborate(file, source, topModule, limits);
        HdlContext ctx = d.ctx;
        Simulator sim = null;
        Stop stop;
        String message = "";
        try {
            sim = new Simulator(d.netlist());
            sim.setMaxDeltaCycles(limits.maxDeltaCycles());
            while (true) {
                if (ctx.finished) { stop = Stop.FINISH; break; }
                if (ctx.truncated) { stop = Stop.OUTPUT_LIMIT; message = "output exceeded " + limits.maxOutputLines() + " lines"; break; }
                if (sim.isIdle()) { stop = Stop.IDLE; break; }
                if (sim.nextEventTime() > limits.maxTime()) { stop = Stop.TIME_LIMIT; message = "stopped at the time limit " + limits.maxTime(); break; }
                if (sim.eventsProcessed() >= limits.maxEvents()) { stop = Stop.EVENT_LIMIT; message = "stopped after " + sim.eventsProcessed() + " events"; break; }
                sim.step();
                ctx.poll(sim);
            }
            ctx.poll(sim);
        } catch (SimulationException e) {
            stop = Stop.ERROR;
            message = e.getMessage();
        }
        ctx.flush();
        if (ctx.truncated && stop != Stop.ERROR) {
            stop = Stop.OUTPUT_LIMIT;
            message = "output exceeded " + limits.maxOutputLines() + " lines";
        }
        return new Result(List.copyOf(ctx.lines), d.values(), stop, message, sim == null ? 0 : sim.now(), d, sim);
    }
}
