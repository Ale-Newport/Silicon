package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Clock;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.schematic.Elaboration;
import io.github.alenewport.silicon.schematic.Elaboration.Diagnostic;
import io.github.alenewport.silicon.schematic.Elaborator;
import io.github.alenewport.silicon.schematic.Part;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Point;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import io.github.alenewport.silicon.schematic.Schematic;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs the simulation on one dedicated worker thread. Every {@link Simulator} call happens there;
 * the UI sends commands and reads the latest immutable {@link Frame}, published through a volatile
 * field after each batch of work.
 */
final class SimEngine implements AutoCloseable {
    static final long TICK_MS = 16;
    private static final long BUDGET_NANOS = 12_000_000;

    /**
     * What the UI may read. {@code values} is indexed by net id. The elaboration's maps and nets are
     * only read for identity and ids, never for their mutable values.
     */
    record Frame(long version, String root, Elaboration elab, Value[] values, long time, double eventsPerSecond,
                 boolean running, long speed, String error, List<Problem> diagnostics) {
        Value value(Net n) {
            return n == null || values == null || n.id() >= values.length ? null : values[n.id()];
        }

        boolean hasClock() {
            return elab != null && elab.components().values().stream().anyMatch(c -> c instanceof Clock);
        }
    }

    /** A diagnostic located at a part ({@code partId} may be null) on sheet instance {@code path}. */
    record Problem(boolean error, String path, String partId, String message) { }

    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "silicon-sim");
        t.setDaemon(true);
        return t;
    });
    private final Recorder recorder = new Recorder();
    private volatile Frame frame = new Frame(-1, null, null, null, 0, 0, false, 1, null, List.of());

    // Worker-thread state.
    private Project project;
    private String root;
    private long version = -1;
    private Elaboration elab;
    private Simulator sim;
    private final Map<String, Value> inputStates = new HashMap<>();
    private boolean running;
    private long speed = 1;
    private String error;
    private List<Problem> diagnostics = List.of();
    private long rateEvents, rateNanos;
    private double rate;

    SimEngine() {
        worker.scheduleAtFixedRate(this::tick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
    }

    Frame frame() { return frame; }
    Recorder recorder() { return recorder; }

    /** Elaborates {@code json} with {@code root} as the top sheet, keeping input states by part path. */
    void load(String json, String root, long version) { submit(() -> doLoad(json, root, version)); }

    void setRunning(boolean on) { submit(() -> running = on && sim != null && error == null); }

    void setSpeed(long unitsPerFrame) { submit(() -> speed = Math.max(1, unitsPerFrame)); }

    /** Processes the next pending time step. */
    void step() { submit(() -> { if (sim != null && error == null) sim.step(); }); }

    /** Advances by one period of the fastest clock (or one time unit when there is none). */
    void stepClock() {
        submit(() -> {
            if (sim == null || error != null) return;
            long period = 0;
            for (Component c : elab.components().values())
                if (c instanceof Clock k) period = period == 0 ? 2L * k.halfPeriod() : Math.min(period, 2L * k.halfPeriod());
            sim.run(Math.max(1, period));
        });
    }

    void reset() {
        submit(() -> {
            if (sim == null) return;
            error = null;
            sim.reset();
            sim.runUntil(0);
            recorder.restart(sim.now());
        });
    }

    /** Flips a 1-bit input, or counts a multi-bit one up. */
    void toggle(String id) {
        submit(() -> {
            Input in = elab == null ? null : elab.inputs().get(id);
            if (in == null) return;
            Value v = in.value();
            int w = v.width();
            setInputNow(id, in, Value.of(w, v.isFullyKnown() ? v.val() + 1 : 0));
        });
    }

    void setInput(String id, Value v) {
        submit(() -> {
            Input in = elab == null ? null : elab.inputs().get(id);
            if (in != null && in.outputWidth(0) == v.width()) setInputNow(id, in, v);
        });
    }

    private void setInputNow(String id, Input in, Value v) {
        inputStates.put(root + ":" + id, v);
        in.set(sim, v);
        sim.runUntil(sim.now());
    }

    /** Starts recording the wire or pin at {@code at} on sheet instance {@code path}. */
    void watch(String label, String path, Point at) {
        submit(() -> recorder.add(new Recorder.Watch(label, path, at), resolve(path, at), sim == null ? 0 : sim.now()));
    }

    void unwatch(int index) { submit(() -> recorder.remove(index)); }

    void unwatchAll() { submit(recorder::removeAll); }

    /** Waits until every command sent so far has run (for tests and scripted demos). */
    void sync() {
        try {
            worker.submit(() -> { }).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("simulation thread is not responding", e);
        }
    }

    @Override
    public void close() { worker.shutdownNow(); }

    private void submit(Runnable r) {
        worker.execute(() -> {
            try {
                r.run();
            } catch (SimulationException e) {
                fail(e.getMessage());
            } catch (RuntimeException e) {
                fail("internal simulator error: " + e);
            }
            publish();
        });
    }

    private void fail(String message) {
        error = message;
        running = false;
    }

    private void doLoad(String json, String newRoot, long newVersion) {
        version = newVersion;
        root = newRoot;
        error = null;
        elab = null;
        sim = null;
        diagnostics = List.of();
        try {
            project = ProjectIO.fromJson(json);
            if (project.circuit(root) == null) root = project.mainCircuit();
            elab = Elaborator.elaborate(project, root, PartLibrary.standard());
            sim = new Simulator(elab.netlist());
            sim.addListener(recorder::record);
            for (Map.Entry<String, Input> e : elab.inputs().entrySet()) {
                Value v = inputStates.get(root + ":" + e.getKey());
                if (v != null && v.width() == e.getValue().outputWidth(0)) e.getValue().set(sim, v);
            }
            recorder.rebind(w -> resolve(w.path(), w.at()), 0);
            sim.runUntil(0);
            diagnostics = collectDiagnostics(elab);
        } catch (IllegalArgumentException e) {
            fail(e.getMessage());
            elab = null;
            sim = null;
        }
    }

    /** Elaboration problems (errors), undriven inputs (warnings) and driver conflicts (errors). */
    private List<Problem> collectDiagnostics(Elaboration e) {
        List<Problem> out = new ArrayList<>();
        for (Diagnostic d : e.diagnostics()) out.add(new Problem(true, d.path(), d.partId(), d.message()));
        for (Map.Entry<String, Component> en : e.components().entrySet()) {
            Component c = en.getValue();
            String id = en.getKey();
            int slash = id.lastIndexOf('/');
            String path = id.substring(0, slash + 1), partId = id.substring(slash + 1);
            for (int i = 0; i < c.inputCount(); i++) {
                Net n = c.input(i);
                if (n == null || n.drivers().isEmpty()) out.add(new Problem(false, path, partId, "input " + pinName(path, partId, i) + " is not driven (reads Z)"));
            }
        }
        for (Net n : e.netlist().nets())
            if (n.hasConflict()) out.add(new Problem(true, "", null, "net " + n.name() + " has conflicting drivers"));
        return List.copyOf(out);
    }

    private String pinName(String path, String partId, int index) {
        Schematic s = sheetAt(project, root, path);
        Part p = s == null ? null : s.part(partId);
        PartType t = p == null ? null : project.typeOf(p, PartLibrary.standard());
        return t != null && index < t.pins(p).size() ? t.pins(p).get(index).name() : String.valueOf(index + 1);
    }

    /** The net at a wire point or pin of sheet instance {@code path}, or null. */
    private Net resolve(String path, Point at) {
        if (elab == null) return null;
        Schematic s = sheetAt(project, root, path);
        if (s == null) return null;
        for (int i = 0; i < s.wires().size(); i++) if (s.wires().get(i).contains(at)) return elab.wireNet(path, i);
        for (Part p : s.parts()) {
            PartType t = project.typeOf(p, PartLibrary.standard());
            if (t == null) continue;
            List<PartType.Pin> pins = t.pins(p);
            for (int j = 0; j < pins.size(); j++) {
                if (!p.pinPosition(pins.get(j).offset()).equals(at)) continue;
                Net n = pinNet(elab.component(path + p.id()), j);
                if (n != null) return n;
            }
        }
        return null;
    }

    /** Net on pin {@code index} (inputs first, then outputs) of a component. */
    static Net pinNet(Component c, int index) {
        if (c == null) return null;
        if (index < c.inputCount()) return c.input(index);
        return index - c.inputCount() < c.outputCount() ? c.output(index - c.inputCount()) : null;
    }

    /** Follows an instance path such as {@code "h1/u2/"} from the root sheet. */
    static Schematic sheetAt(Project p, String root, String path) {
        Schematic s = p.circuit(root);
        for (String id : path.split("/")) {
            if (id.isEmpty() || s == null) continue;
            Part sub = s.part(id);
            if (sub == null || !PartLibrary.SUB.equals(sub.type())) return null;
            s = p.circuit(PartLibrary.CIRCUIT.value(sub));
        }
        return s;
    }

    private void tick() {
        try {
            if (running && sim != null) {
                long target = sim.now() + speed, deadline = System.nanoTime() + BUDGET_NANOS;
                long chunk = Math.max(1, speed / 8);
                while (sim.now() < target && System.nanoTime() < deadline) sim.runUntil(Math.min(target, sim.now() + chunk));
                publish();
            } else if (rate != 0) {
                rate = 0;
                publish();
            }
        } catch (SimulationException e) {
            fail(e.getMessage());
            publish();
        } catch (RuntimeException e) {
            fail("internal simulator error: " + e);
            publish();
        }
    }

    private void publish() {
        long now = System.nanoTime();
        if (sim != null && now - rateNanos > 500_000_000L) {
            rate = rateNanos == 0 || !running ? 0 : (sim.eventsProcessed() - rateEvents) * 1e9 / (now - rateNanos);
            rateEvents = sim.eventsProcessed();
            rateNanos = now;
        }
        Value[] values = null;
        if (sim != null) {
            List<Net> nets = sim.netlist().nets();
            values = new Value[nets.size()];
            for (int i = 0; i < values.length; i++) values[i] = nets.get(i).value();
        }
        frame = new Frame(version, root, elab, values, sim == null ? 0 : sim.now(), rate, running, speed, error, diagnostics);
    }
}
