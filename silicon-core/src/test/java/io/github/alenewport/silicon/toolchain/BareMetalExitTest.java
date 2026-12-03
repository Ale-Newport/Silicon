package io.github.alenewport.silicon.toolchain;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cc.SiliconC;
import io.github.alenewport.silicon.cc.Source;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine.StopReason;
import org.junit.jupiter.api.Test;

/**
 * Regression: the bare-metal {@code _start} used to store main's raw result to the syscon, which
 * the syscon ignores unless it happens to be a test-finisher command, so {@code return 0} spun
 * forever instead of powering the machine off.
 */
class BareMetalExitTest {
    private static Pipeline.Run exit(String value) {
        return Pipeline.runC(SiliconC.Options.O1, new Source("exit.sc", "int main() { return " + value + "; }"));
    }

    @Test
    void mainResultBecomesTheExitCode() {
        Pipeline.Run zero = exit("0");
        assertEquals(StopReason.HALTED, zero.stop());
        assertEquals(0, zero.exitCode());

        Pipeline.Run seven = exit("7");
        assertEquals(StopReason.HALTED, seven.stop());
        assertEquals(7, seven.exitCode());
        assertEquals(7, seven.a0());

        Pipeline.Run big = exit("0x12345");
        assertEquals(StopReason.HALTED, big.stop());
        assertEquals(0x2345, big.exitCode(), "low 16 bits");
        assertEquals(0x12345, big.a0(), "a0 keeps the full value");

        assertEquals(0xFFFF, exit("-1").exitCode());
    }
}
