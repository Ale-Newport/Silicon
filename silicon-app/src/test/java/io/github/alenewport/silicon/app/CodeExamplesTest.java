package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.hdl.HdlTranslator;
import io.github.alenewport.silicon.schematic.Elaborator;
import io.github.alenewport.silicon.schematic.Project;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Every bundled code example builds and runs to the end with the output its description promises. */
class CodeExamplesTest {
    /** Console input for examples that read it. */
    private static final Map<String, String> INPUT = Map.of("upper.sc", "hello\nsilicon 2026\n\n");

    @Test
    void everyCodeExampleBuildsAndRuns() throws Exception {
        List<Examples.CodeExample> all = Examples.code();
        assertTrue(all.size() >= 6);
        for (Examples.CodeExample ex : all) {
            SourceLang lang = SourceLang.ofFile(ex.file());
            assertNotNull(lang, ex.file());
            assertFalse(ex.title().isBlank() || ex.description().isBlank(), ex.file());
            String target = lang == SourceLang.ISA_ASM ? SourceLang.isaOf(null, ex.file()) : null;
            Toolchain.Build b = Toolchain.build(new Toolchain.SourceFile(ex.file(), lang, ex.text(), target));
            assertTrue(b.ok(), ex.file() + ": " + b.diagnostics());
            String out;
            if (lang == SourceLang.VERILOG) {
                ProgramEngine.HdlRun run = ProgramEngine.simulate((Toolchain.VerilogProgram) b.program());
                assertFalse(run.error(), ex.file() + ": " + run.summary() + " " + run.output());
                assertTrue(run.waves().size() > 1, ex.file() + " records waveforms");
                out = String.join("\n", run.output());
            } else {
                Target t = Target.load(b.program());
                assertEquals(Target.Stop.HALTED, Target.runToEnd(t, INPUT.get(ex.file()), 10_000_000), ex.file() + " " + t.fault());
                out = t.takeOutput() + "\nexit " + t.exitCode()
                        + (lang == SourceLang.ISA_ASM ? " r0=" + t.registers().stream().filter(r -> r.name().equals("r0")).findFirst().orElseThrow().value() : "");
            }
            String expected = switch (ex.file()) {
                case "hello.s" -> "Hello, RISC-V!";
                case "factorial.s" -> "exit 5040";
                case "primes.sc" -> "2 3 5 7 11 13 17 19 23 29 31 37 41 43 47 53 59 61 67 71 73 79 83 89 97 \n\nexit 25";
                case "upper.sc" -> "HELLO!\nSILICON 2026!\nBye.\n\nexit 2";
                case "full-adder.v" -> "1 1  1  |   1   1";
                case "counter.v" -> "q=15";
                case "byte8-multiply.asm" -> "r0=42";
                default -> fail("no expectation for " + ex.file());
            };
            assertTrue(out.contains(expected), ex.file() + " printed:\n" + out);
        }
    }

    @Test
    void theVerilogFullAdderOpensAsASchematic() throws Exception {
        String text = Examples.code().stream().filter(e -> e.file().equals("full-adder.v")).findFirst().orElseThrow().text();
        Project p = HdlTranslator.translate("full-adder.v", text, "full_adder");
        assertEquals(List.of(), Elaborator.elaborate(p).diagnostics());
        assertTrue(Challenges.check((Challenges.CircuitChallenge) Challenges.byId("full-adder"), p).passed(), "it solves the full adder challenge");
    }
}
