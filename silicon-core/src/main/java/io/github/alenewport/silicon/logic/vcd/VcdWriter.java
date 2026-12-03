package io.github.alenewport.silicon.logic.vcd;

import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.io.IOException;
import java.io.Writer;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Streams watched nets of a running simulation as an IEEE 1364 Value Change Dump, viewable in
 * GTKWave and similar tools. Attach before running; call {@link #close()} when done.
 */
public final class VcdWriter implements Simulator.Listener, AutoCloseable {
    private final Writer out;
    private final Simulator sim;
    private final Map<Net, String> ids = new IdentityHashMap<>();
    private long lastTime = -1;
    private IOException error;

    public VcdWriter(Writer out, Simulator sim, List<Net> nets, String timescale) throws IOException {
        this.out = out;
        this.sim = sim;
        out.write("$version Silicon $end\n$timescale " + timescale + " $end\n$scope module top $end\n");
        for (int i = 0; i < nets.size(); i++) {
            Net n = nets.get(i);
            String id = identifier(i);
            ids.put(n, id);
            out.write("$var wire " + n.width() + " " + id + " " + n.name().replaceAll("[^A-Za-z0-9_\\[\\]]", "_") + " $end\n");
        }
        out.write("$upscope $end\n$enddefinitions $end\n#" + sim.now() + "\n$dumpvars\n");
        for (Net n : nets) write(n, n.value());
        out.write("$end\n");
        lastTime = sim.now();
        sim.addListener(this);
    }

    /** Short printable identifier codes as used by VCD ('!' .. '~'). */
    static String identifier(int i) {
        StringBuilder sb = new StringBuilder();
        do {
            sb.append((char) ('!' + i % 94));
            i /= 94;
        } while (i-- > 0);
        return sb.toString();
    }

    @Override
    public void changed(long time, Net net, Value v) {
        String id = ids.get(net);
        if (id == null || error != null) return;
        try {
            if (time != lastTime) {
                out.write("#" + time + "\n");
                lastTime = time;
            }
            write(net, v);
        } catch (IOException e) {
            error = e;
        }
    }

    private void write(Net n, Value v) throws IOException {
        String bits = v.toBinaryString().toLowerCase();
        out.write(n.width() == 1 ? bits + ids.get(n) + "\n" : "b" + bits + " " + ids.get(n) + "\n");
    }

    @Override
    public void close() throws IOException {
        sim.removeListener(this);
        out.write("#" + sim.now() + "\n");
        out.flush();
        if (error != null) throw error;
    }
}
