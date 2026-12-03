package io.github.alenewport.silicon.logic.analysis;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Driver;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.parts.Nmos;
import io.github.alenewport.silicon.logic.parts.Pmos;
import io.github.alenewport.silicon.logic.parts.PullResistor;
import io.github.alenewport.silicon.logic.parts.TriState;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/** Structural checks on a netlist: fan-out and wiring diagnostics. */
public final class NetReport {
    /** Number of input pins a net drives. */
    public record Fanout(Net net, int pins) { }

    private NetReport() { }

    /** Every net with its fan-out, largest first (ties in net order). */
    public static List<Fanout> fanout(Netlist netlist) {
        List<Fanout> out = new ArrayList<>();
        for (Net n : netlist.nets()) out.add(new Fanout(n, n.fanout().size()));
        out.sort(Comparator.comparingInt(Fanout::pins).reversed());
        return out;
    }

    /**
     * {@link Netlist#diagnostics()} (undriven nets, conflicting drivers right now, unconnected inputs)
     * plus: nets with several drivers that are not all able to release the net (tri-state buffers,
     * transistors, pull resistors), nets connected to nothing, and combinational loops.
     */
    public static List<String> diagnostics(Netlist netlist) {
        List<String> out = new ArrayList<>(netlist.diagnostics());
        for (Net n : netlist.nets()) {
            List<Driver> drivers = n.drivers();
            if (drivers.size() > 1 && !drivers.stream().allMatch(d -> canRelease(d.owner())))
                out.add("net " + n.name() + " has " + drivers.size() + " drivers that cannot all release it: "
                        + drivers.stream().map(d -> d.owner().toString()).collect(Collectors.joining(", ")));
            if (drivers.isEmpty() && n.fanout().isEmpty()) out.add("net " + n.name() + " is not connected to anything");
        }
        for (List<Component> loop : netlist.combinationalCycles())
            out.add("combinational loop: " + loop.stream().map(Component::toString).collect(Collectors.joining(", ")));
        return out;
    }

    private static boolean canRelease(Component c) {
        return c instanceof TriState || c instanceof Nmos || c instanceof Pmos || c instanceof PullResistor;
    }
}
