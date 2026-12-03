package io.github.alenewport.silicon.hdl;

import io.github.alenewport.silicon.hdl.Ast.ModuleDecl;
import io.github.alenewport.silicon.logic.Component;
import io.github.alenewport.silicon.logic.Net;
import io.github.alenewport.silicon.logic.Simulator;
import io.github.alenewport.silicon.logic.Value;
import io.github.alenewport.silicon.logic.parts.Input;
import io.github.alenewport.silicon.schematic.PartLibrary;
import io.github.alenewport.silicon.schematic.PartType;
import io.github.alenewport.silicon.schematic.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Makes Verilog modules usable as black-box parts in schematics. */
public final class HdlParts {
    /** Part type ids are this prefix followed by the module name. */
    public static final String PREFIX = "HDL:";
    static final int BOX_WIDTH = 6;
    private static final HdlRunner.Limits LIMITS = new HdlRunner.Limits(Long.MAX_VALUE, Long.MAX_VALUE, 1000, 10_000, 1_000_000);

    private HdlParts() { }

    /**
     * Registers module {@code moduleName} of {@code moduleSource} (which may define other modules
     * it instantiates) as part type {@code "HDL:" + moduleName}, with input ports as pins down the
     * left edge and output ports down the right, in port-list order. The module is checked now;
     * each placed part simulates its own copy of the module in a private simulator kept in step
     * with the circuit's time. Inout ports are not supported.
     *
     * @throws HdlException if the source does not parse or elaborate
     */
    public static PartType register(PartLibrary lib, String moduleSource, String moduleName) {
        String file = moduleName + ".v";
        Map<String, ModuleDecl> modules = Parser.parse(file, moduleSource);
        HdlElaborator.elaborate(file, modules, moduleName, LIMITS);
        ModuleDecl m = modules.get(moduleName);
        List<String> ins = new ArrayList<>(), outs = new ArrayList<>();
        List<Integer> inW = new ArrayList<>(), outW = new ArrayList<>();
        for (Var v : ModuleInfo.build(file, m, Map.of()).ports) {
            if (v.dir.equals("inout")) throw new HdlException(file, v.pos.line(), v.pos.col(), "inout port '" + v.name + "' cannot be a schematic pin");
            (v.dir.equals("input") ? ins : outs).add(v.name);
            (v.dir.equals("input") ? inW : outW).add(v.width());
        }
        List<PartType.Pin> pins = PartType.leftRight(BOX_WIDTH, ins, inW, outs, outW);
        Point size = new Point(BOX_WIDTH, Math.max(ins.size(), outs.size()) + 1);
        PartType t = new PartType(PREFIX + moduleName, moduleName, "HDL", "Verilog module " + moduleName + ".",
                List.of(PartLibrary.LABEL), p -> pins,
                p -> new BlackBox(HdlElaborator.elaborate(file, modules, moduleName, LIMITS), ins, outs, moduleName),
                p -> size);
        lib.register(t);
        return t;
    }

    /** One placed module: drives its private simulator to the circuit's current time on every change. */
    static final class BlackBox extends Component {
        private final HdlDesign design;
        private final Simulator inner;
        private final Input[] ins;
        private final Net[] outs;
        private final String module;
        private long timerAt = -1;

        BlackBox(HdlDesign d, List<String> inNames, List<String> outNames, String module) {
            super(widths(d, inNames, true), widths(d, outNames, false));
            withDelay(0);
            this.design = d;
            this.module = module;
            this.ins = inNames.stream().map(n -> d.inputs().get(n)).toArray(Input[]::new);
            this.outs = outNames.stream().map(n -> d.outputs().get(n)).toArray(Net[]::new);
            this.inner = new Simulator(d.netlist());
        }

        private static int[] widths(HdlDesign d, List<String> names, boolean in) {
            return names.stream().mapToInt(n -> in ? d.inputs().get(n).outputWidth(0) : d.outputs().get(n).width()).toArray();
        }

        @Override
        public boolean isSequential() { return design.stateful; }

        @Override
        protected void init(Simulator sim) {
            inner.reset();
            timerAt = -1;
            sync(sim);
        }

        @Override
        protected void evaluate(Simulator sim) { sync(sim); }

        @Override
        protected void onTimer(Simulator sim) { sync(sim); }

        private void sync(Simulator sim) {
            long t = sim.now();
            inner.runUntil(t);
            for (int i = 0; i < ins.length; i++) {
                Value v = in(i);
                if (!ins[i].value().equals(v)) ins[i].set(inner, v);
            }
            inner.runUntil(t);
            for (int o = 0; o < outs.length; o++) out(sim, o, outs[o].value());
            long next = inner.nextEventTime();
            if (next > t && (timerAt <= t || next < timerAt)) {
                sim.scheduleTimer(this, next - t);
                timerAt = next;
            }
        }

        @Override
        protected Object saveState() { return new Object[]{inner.snapshot(), timerAt}; }

        @Override
        protected void restoreState(Object s) {
            Object[] a = (Object[]) s;
            inner.restore((Simulator.Snapshot) a[0]);
            timerAt = (Long) a[1];
        }

        @Override
        public String typeName() { return module; }
    }
}
