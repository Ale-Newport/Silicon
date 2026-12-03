package io.github.alenewport.silicon.cli;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.SimulationException;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.logic.parts.Probe;
import io.github.alenewport.silicon.logic.vcd.VcdWriter;
import io.github.alenewport.silicon.schematic.Elaboration;
import io.github.alenewport.silicon.schematic.Elaborator;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.Project;
import io.github.alenewport.silicon.schematic.ProjectIO;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code silicon sim}: elaborate a project circuit, drive its inputs and report its outputs. */
@Command(name = "sim", mixinStandardHelpOptions = true,
        description = "Simulate a circuit from a .silicon project and print its outputs.")
final class SimCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "Project file (.silicon).")
    Path project;

    @Option(names = "--circuit", description = "Circuit to simulate (default: the project's main circuit).")
    String circuit;

    @Option(names = "--set", description = "Drive an input: NAME=VALUE (part id or label; decimal, 0x or 0b).")
    Map<String, String> inputs = new LinkedHashMap<>();

    @Option(names = "--time", defaultValue = "1000", description = "Simulated time units to run (default: ${DEFAULT-VALUE}).")
    long time;

    @Option(names = "--vcd", description = "Write a VCD waveform of every net to this file.")
    Path vcd;

    @Override
    public Integer call() throws Exception {
        PrintWriter out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
        Project p = ProjectIO.load(project);
        String top = circuit == null ? p.mainCircuit() : circuit;
        if (top == null || p.circuit(top) == null) {
            System.err.println("error: no circuit " + (top == null ? "in project" : "named '" + top + "'"));
            return 2;
        }
        Elaboration e = Elaborator.elaborate(p, top, PartLibrary.standard());
        e.diagnostics().forEach(d -> System.err.println("warning: " + d));
        Simulator sim = new Simulator(e.netlist());
        for (Map.Entry<String, String> in : inputs.entrySet()) {
            Input target = findInput(p, top, e, in.getKey());
            if (target == null) {
                System.err.println("error: no input named '" + in.getKey() + "'");
                return 2;
            }
            try {
                target.set(sim, PartLibrary.parseLong(in.getValue()));
            } catch (IllegalArgumentException ex) {
                throw new SiliconCli.Failure("--set " + in.getKey() + "=" + in.getValue() + ": " + ex.getMessage(), 2);
            }
        }
        VcdWriter w = null;
        Writer file = null;
        if (vcd != null) {
            file = Files.newBufferedWriter(vcd, StandardCharsets.UTF_8);
            w = new VcdWriter(file, sim, new ArrayList<>(e.netlist().nets()), "1ns");
        }
        try {
            sim.runUntil(time);
        } catch (SimulationException ex) {
            System.err.println("simulation error: " + ex.getMessage());
            return 1;
        } finally {
            if (w != null) w.close();
            if (file != null) file.close();
        }
        out.printf("t=%d, %d events%n", sim.now(), sim.eventsProcessed());
        for (Map.Entry<String, Component> c : e.components().entrySet())
            if (c.getValue() instanceof Probe probe) out.printf("%-24s %s%n", label(p, top, c.getKey()), probe.value());
        List<String> problems = e.netlist().diagnostics().stream().filter(s -> s.contains("conflicting")).toList();
        problems.forEach(s -> System.err.println("warning: " + s));
        return 0;
    }

    private static Input findInput(Project p, String top, Elaboration e, String name) {
        Input byId = e.inputs().get(name);
        if (byId != null) return byId;
        for (var part : p.circuit(top).parts())
            if (name.equals(PartLibrary.LABEL.value(part))) return e.inputs().get(part.id());
        return null;
    }

    private static String label(Project p, String top, String id) {
        var part = p.circuit(top).part(id);
        String l = part == null ? "" : PartLibrary.LABEL.value(part);
        return l.isEmpty() ? id : l + " (" + id + ")";
    }
}
