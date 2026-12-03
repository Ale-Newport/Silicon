package io.github.alenewport.silicon.cc;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cc.ir.Ir;
import io.github.alenewport.silicon.cc.ir.IrInterpreter;
import java.util.ArrayList;
import java.util.List;

/** Test helpers: compile SiliconC and run it in the IR interpreter. */
final class Cc {
    private Cc() { }

    record Outcome(int value, String out, long steps) { }

    static List<Source> sources(String... srcs) {
        List<Source> l = new ArrayList<>();
        for (int k = 0; k < srcs.length; k++) l.add(srcs[k].endsWith(".sc") && !srcs[k].contains("\n") ? Source.resource(srcs[k]) : new Source("t" + k + ".sc", srcs[k]));
        return l;
    }

    static Ir.Module ir(String... srcs) {
        SiliconC.Result r = SiliconC.compile(sources(srcs));
        assertTrue(r.ok(), () -> r.diagnostics().toString());
        return r.ir();
    }

    /** Runs {@code main} (or another function) with a {@code putchar} native that records output. */
    static Outcome run(Ir.Module m, String fn, int... args) {
        IrInterpreter vm = new IrInterpreter(m, 1 << 20, 50_000_000);
        StringBuilder out = new StringBuilder();
        vm.defineNative("putchar", (v, a) -> { out.append((char) (a[0] & 0xFF)); return a[0] & 0xFF; });
        int v = vm.call(fn, args);
        return new Outcome(v, out.toString(), vm.steps());
    }

    static int main(String... srcs) { return run(ir(srcs), "main").value(); }
}
