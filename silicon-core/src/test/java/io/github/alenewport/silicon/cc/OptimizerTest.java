package io.github.alenewport.silicon.cc;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cc.ir.Ir;
import io.github.alenewport.silicon.cc.ir.Optimizer;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import org.junit.jupiter.api.Test;

/** Optimizations must preserve semantics; checked differentially with the IR interpreter. */
class OptimizerTest {
    private static final List<Optimizer.Options> SINGLE = List.of(
            new Optimizer.Options(true, false, false, false, false, false, false),
            new Optimizer.Options(false, true, false, false, false, false, false),
            new Optimizer.Options(false, false, true, false, false, false, false),
            new Optimizer.Options(false, false, false, true, false, false, false),
            new Optimizer.Options(false, false, false, false, true, false, false),
            new Optimizer.Options(false, false, false, false, false, true, false),
            new Optimizer.Options(false, false, false, false, false, false, true));

    private static Cc.Outcome run(String src, Optimizer.Options o) {
        return Cc.run(Cc.ir(new SiliconC.Options(o, null), src), "main");
    }

    @Property(tries = 250)
    void randomProgramsAgreeAcrossOptimizationLevels(@ForAll long seed) {
        String src = ProgramGen.generate(seed);
        Cc.Outcome ref = run(src, Optimizer.Options.NONE);
        Cc.Outcome all = run(src, Optimizer.Options.ALL);
        assertEquals(ref.value(), all.value(), () -> "-O1 differs for program:\n" + src);
        Optimizer.Options single = SINGLE.get(Math.floorMod(seed, SINGLE.size()));
        assertEquals(ref.value(), run(src, single).value(), () -> single + " differs for program:\n" + src);
    }

    private static int count(Ir.Module m, String fn) {
        return m.function(fn).blocks.stream().mapToInt(b -> b.insns.size()).sum();
    }

    @Test
    void foldsConstantsAndRemovesDeadCode() {
        String src = "int f() { int x = 6; int y = x * 7; int unused = y + 1; if (x > 100) { y = 0; } return y; }";
        Ir.Module m = Cc.ir(SiliconC.Options.O1, src);
        assertEquals(1, count(m, "f"), m.toString());
        assertEquals("ret 42", m.function("f").blocks.getFirst().terminator().toString());
    }

    @Test
    void eliminatesCommonSubexpressionsAndReducesStrength() {
        String src = "uint f(uint a, uint b) { return (a + b) * (a + b) + a * 8 + b / 4 + b % 16; }";
        Ir.Module m = Cc.ir(SiliconC.Options.O1, src);
        String ir = m.function("f").toString();
        assertEquals(1, ir.split("add %0, %1", -1).length - 1, ir);
        assertTrue(ir.contains("shl") && ir.contains("shr") && ir.contains("and") && !ir.contains("divu") && !ir.contains("remu"), ir);
        assertEquals(16 * 16 + 3 * 8 + 13 / 4 + 13 % 16, Cc.run(m, "f", 3, 13).value());
    }

    @Test
    void keepsVolatileAccesses() {
        String src = """
                int main() {
                    int sink = 0;
                    volatile int* p = (volatile int*)&sink;
                    *p; *p;
                    *p = 1; *p = 2;
                    return 0;
                }
                """;
        Ir.Module m = Cc.ir(SiliconC.Options.O1, src);
        String ir = m.function("main").toString();
        assertEquals(2, ir.split("load4 volatile", -1).length - 1, ir);
        assertEquals(2, ir.split("store4 volatile", -1).length - 1, ir);
    }

    @Test
    void removesUnreachableBlocks() {
        String src = "int f(int x) { while (1) { if (x) return 1; x++; } return 5; }";
        Ir.Module o0 = Cc.ir(SiliconC.Options.O0, src), o1 = Cc.ir(SiliconC.Options.O1, src);
        assertTrue(o1.function("f").blocks.size() < o0.function("f").blocks.size());
        assertEquals(1, Cc.run(o1, "f", 0).value());
    }
}
