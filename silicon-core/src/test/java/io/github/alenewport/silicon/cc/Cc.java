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

    static Ir.Module ir(String... srcs) { return ir(SiliconC.Options.O0, srcs); }

    static Ir.Module ir(SiliconC.Options o, String... srcs) {
        SiliconC.Result r = SiliconC.compile(sources(srcs), o);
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

    /** Runs {@code main} at -O0 and -O1, checks both agree, and returns the result. */
    static int main(String... srcs) {
        Outcome a = run(ir(SiliconC.Options.O0, srcs), "main");
        Outcome b = run(ir(SiliconC.Options.O1, srcs), "main");
        assertEquals(a.value(), b.value(), "-O0 and -O1 disagree");
        assertEquals(a.out(), b.out(), "-O0 and -O1 output differs");
        return a.value();
    }
}
