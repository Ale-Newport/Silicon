package io.github.alenewport.silicon.app;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.logic.Value;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The program worker: build, run in slices, pause, step, breakpoints, console input, testbenches. */
class ProgramEngineTest {
    private final ProgramEngine engine = new ProgramEngine(Runnable::run);

    @AfterEach
    void close() { engine.close(); }

    private ProgramEngine.Snapshot waitFor(ProgramEngine.State s) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            engine.sync();
            if (engine.snapshot().state() == s) return engine.snapshot();
            Thread.sleep(10);
        }
        fail("never reached " + s + "; now " + engine.snapshot().state() + ": " + engine.snapshot().message());
        return null;
    }

    private static Toolchain.SourceFile sc(String text) { return new Toolchain.SourceFile("main.sc", SourceLang.SILICONC, text, null); }

    @Test
    void runsAProgramAndCollectsConsoleOutput() throws Exception {
        AtomicReference<Toolchain.Build> built = new AtomicReference<>();
        engine.start(sc("""
                extern int putchar(int c);
                int main() { char* s = "hello\\n"; while (*s) putchar(*s++); return 7; }
                """), true, built::set, r -> fail("not Verilog"));
        ProgramEngine.Snapshot s = waitFor(ProgramEngine.State.HALTED);
        assertTrue(built.get().ok());
        assertEquals("main.sc on RV32IM", s.title());
        String out = engine.takeConsole();
        assertTrue(out.contains("hello\n") && out.contains("exit code 7"), out);
        assertEquals("", engine.takeConsole(), "taking the console clears it");
    }

    @Test
    void eachRunStartsTheNewProgram() throws Exception {
        engine.start(sc("int main() { while (1); }"), true, b -> { }, r -> { });
        waitFor(ProgramEngine.State.RUNNING);
        engine.start(sc("int main() { return 3; }"), true, b -> { }, r -> { });
        assertTrue(waitFor(ProgramEngine.State.HALTED).message().startsWith("Finished with exit code 3"));
        engine.start(sc("int main() { return 4; }"), true, b -> { }, r -> { });
        engine.sync();
        assertTrue(waitFor(ProgramEngine.State.HALTED).message().startsWith("Finished with exit code 4"), engine.snapshot().message());
    }

    @Test
    void endlessLoopsStopAtTheBudgetAndCanBePausedAndStepped() throws Exception {
        engine.setBudget(250_000);
        engine.start(sc("int main() { int i = 0; while (1) i++; }"), true, b -> assertTrue(b.ok(), b.diagnostics().toString()), r -> { });
        ProgramEngine.Snapshot s = waitFor(ProgramEngine.State.BUDGET);
        assertTrue(s.instret() >= 250_000 && s.instret() < 260_000, "instret " + s.instret());
        engine.setBudget(ProgramEngine.DEFAULT_BUDGET);
        engine.resume();
        waitFor(ProgramEngine.State.RUNNING);
        engine.pause();
        s = waitFor(ProgramEngine.State.PAUSED);
        long pc = s.pc();
        engine.step();
        engine.sync();
        assertEquals(s.instret() + 1, engine.snapshot().instret());
        assertNotEquals(pc, engine.snapshot().pc());
        assertNotNull(engine.snapshot().source(), "the loop's instructions map to a SiliconC line");
        assertEquals(1, engine.snapshot().source().line());
    }

    @Test
    void breakpointsAndMemoryView() throws Exception {
        engine.start(new Toolchain.SourceFile("bp.s", SourceLang.RISCV_ASM, """
                    .globl main
                main:
                    li a0, 1
                    li a0, 2
                    ret
                    .data
                    .globl value
                value: .word 0x11223344
                """, null), false, b -> { }, r -> { });
        ProgramEngine.Snapshot s = waitFor(ProgramEngine.State.PAUSED);
        long second = s.disassembly().stream().filter(l -> l.source() != null && l.source().line() == 4).findFirst().orElseThrow().address();
        engine.toggleBreakpoint(second);
        engine.resume();
        s = waitFor(ProgramEngine.State.PAUSED);
        assertEquals(second, s.pc());
        assertTrue(s.breakpoints().contains(second));
        assertEquals(new io.github.alenewport.silicon.cc.Pos("bp.s", 4, 1), s.source());
        engine.showMemory(0x8000_0003L);
        engine.sync();
        assertEquals(0x8000_0000L, engine.snapshot().memoryAddress(), "rounded down to a row");
        assertEquals(256, engine.snapshot().memory().length);
        assertEquals(0x37, engine.snapshot().memory()[0] & 0x7F, "the first instruction's opcode byte (lui/li) is in RAM");
        engine.toggleBreakpoint(second);
        engine.resume();
        ProgramEngine.Snapshot end = waitFor(ProgramEngine.State.HALTED);
        assertTrue(end.message().startsWith("Finished with exit code 2"), end.message());
        assertTrue(end.breakpoints().isEmpty());
    }

    @Test
    void breakpointsAtASliceBoundaryStillStop() throws Exception {
        for (int n = 49_998; n <= 50_000; n++) { // one of these reaches the breakpoint after exactly SLICE instructions
            engine.start(new Toolchain.SourceFile("bp.s", SourceLang.RISCV_ASM, """
                        .globl main
                    main:
                        li t0, %d
                    loop:
                        addi t0, t0, -1
                        bnez t0, loop
                    after:
                        li a0, 5
                        ret
                    """.formatted(n), null), false, b -> { }, r -> { });
            ProgramEngine.Snapshot s = waitFor(ProgramEngine.State.PAUSED);
            long after = s.disassembly().stream().filter(l -> "after".equals(l.label())).findFirst().orElseThrow().address();
            engine.toggleBreakpoint(after);
            engine.resume();
            engine.sync();
            s = waitFor(ProgramEngine.State.PAUSED);
            assertEquals(after, s.pc(), "n = " + n + ": " + s.message());
        }
    }

    @Test
    void programsUseTheSiliconCLibrary() throws Exception {
        AtomicReference<Toolchain.Build> built = new AtomicReference<>();
        engine.start(sc("""
                extern int puts(const char* s);
                extern uint strlen(const char* s);
                int main() { puts("hi"); return strlen("four"); }
                """), true, built::set, r -> { });
        engine.sync();
        assertTrue(built.get().ok(), built.get().diagnostics().toString());
        assertTrue(waitFor(ProgramEngine.State.HALTED).message().startsWith("Finished with exit code 4"), engine.snapshot().message());
        assertTrue(engine.takeConsole().contains("hi\n"));
    }

    @Test
    void waitsForConsoleInputThenContinues() throws Exception {
        engine.start(sc("""
                extern int putchar(int c);
                extern int getchar();
                int main() { int c = getchar(); putchar(c - 32); return 0; }
                """), true, b -> { }, r -> { });
        waitFor(ProgramEngine.State.WAITING_INPUT);
        engine.input("q\n");
        waitFor(ProgramEngine.State.HALTED);
        String out = engine.takeConsole();
        assertTrue(out.contains("q\nQ"), out);
    }

    @Test
    void verilogTestbenchesPrintAndRecordWaves() {
        AtomicReference<ProgramEngine.HdlRun> run = new AtomicReference<>();
        engine.start(new Toolchain.SourceFile("t.v", SourceLang.VERILOG, """
                module tb;
                  reg [3:0] n;
                  initial begin
                    n = 0;
                    repeat (5) begin #10 n = n + 1; end
                    $display("n=%0d", n);
                    $finish;
                  end
                endmodule
                """, null), true, b -> assertTrue(b.ok()), run::set);
        engine.sync();
        ProgramEngine.HdlRun r = run.get();
        assertEquals(List.of("n=5"), r.output());
        assertEquals("$finish at time 50", r.summary());
        Recorder.Series n = r.waves().snapshot(0, 100).getFirst();
        assertEquals("n", n.label());
        assertEquals(Value.of(4, 3), n.at(35));
        assertEquals(Value.of(4, 5), n.at(50));
    }
}
