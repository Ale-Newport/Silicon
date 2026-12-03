package io.github.alenewport.silicon.schematic;

import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Netlist;
import io.github.alenewport.silicon.logic.parts.Input;
import java.util.List;
import java.util.Map;

/**
 * Result of turning a schematic hierarchy into a flat netlist, with the maps the editor needs to
 * show live values: for each sheet instance path ("" is the top sheet, "u1/" a subcircuit
 * instance) the net of every wire and the component of every part.
 */
public record Elaboration(Netlist netlist, Map<String, Net[]> wireNets, Map<String, Component> components,
                          Map<String, Input> inputs, List<Diagnostic> diagnostics) {

    /** A problem found while elaborating, located at a part (or null) inside a sheet instance. */
    public record Diagnostic(String path, String partId, Point at, String message) {
        @Override
        public String toString() {
            return path + (partId == null ? "" : partId) + (at == null ? "" : " at " + at.x() + "," + at.y()) + ": " + message;
        }
    }

    /** Component of a part, by its hierarchical id such as {@code "u1/g3"}. */
    public Component component(String path) { return components.get(path); }

    /** Net of wire {@code index} on the sheet instance {@code path}, or null if floating. */
    public Net wireNet(String path, int index) {
        Net[] nets = wireNets.get(path);
        return nets == null ? null : nets[index];
    }
}
