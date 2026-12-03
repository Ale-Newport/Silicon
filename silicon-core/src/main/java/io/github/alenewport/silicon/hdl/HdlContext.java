package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** State shared by the processes of one design: captured output, $monitor, $strobe and $finish. */
final class HdlContext {
    private static final int MAX_LINE = 100_000;

    final HdlRunner.Limits limits;
    final List<String> lines = new ArrayList<>();
    private final StringBuilder partial = new StringBuilder();
    boolean finished;
    boolean truncated;
    private List<Display.Arg> monitor;
    private String monitorScope;
    private Value[] monitorLast;
    private final List<Object[]> strobes = new ArrayList<>();

    HdlContext(HdlRunner.Limits limits) { this.limits = limits; }

    void print(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n') {
                line(partial.toString());
                partial.setLength(0);
            } else if (partial.length() < MAX_LINE) partial.append(c);
        }
    }

    private void line(String s) {
        if (lines.size() >= limits.maxOutputLines()) truncated = true;
        else lines.add(s);
    }

    void flush() {
        if (!partial.isEmpty()) line(partial.toString());
        partial.setLength(0);
    }

    void monitor(List<Display.Arg> args, String scope) {
        monitor = args;
        monitorScope = scope;
        monitorLast = null;
    }

    void strobe(List<Display.Arg> args, String scope) { strobes.add(new Object[]{args, scope}); }

    /** End of a time step: prints pending $strobe output and $monitor output if a value changed. */
    @SuppressWarnings("unchecked")
    void poll(Simulator sim) {
        for (Object[] s : strobes) print(Display.format((List<Display.Arg>) s[0], sim, (String) s[1]) + "\n");
        strobes.clear();
        if (monitor == null || finished) return;
        List<Value> now = new ArrayList<>();
        for (Display.Arg a : monitor) if (a.ev() != null && !a.isTime()) now.add(a.ev().eval(sim));
        Value[] cur = now.toArray(new Value[0]);
        if (monitorLast != null && Arrays.equals(cur, monitorLast)) return;
        monitorLast = cur;
        print(Display.format(monitor, sim, monitorScope) + "\n");
    }
}
