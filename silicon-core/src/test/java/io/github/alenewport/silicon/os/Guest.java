package io.github.alenewport.silicon.os;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.cpu.riscv.RiscvComputer;
import io.github.alenewport.silicon.cpu.riscv.RiscvMachine;

/** Test driver for a booted SiliconOS: types into the UART and waits for console output, with step budgets. */
final class Guest {
    static final String PROMPT = "\n$ ";
    static final long BOOT_BUDGET = 3_000_000;
    final RiscvComputer computer;
    private final StringBuilder out = new StringBuilder();
    private int mark;
    long steps;

    Guest() { this(SiliconOs.newComputer()); }

    Guest(RiscvComputer computer) {
        this.computer = computer;
        computer.machine().uart().setTransmitListener(b -> out.append((char) b));
    }

    /** Boots to the first shell prompt and returns the boot log. */
    static Guest booted() {
        Guest g = new Guest();
        g.until(PROMPT, BOOT_BUDGET);
        return g;
    }

    RiscvMachine.StopReason run(long n) {
        steps += n;
        return computer.run(n);
    }

    /** Runs until the output after the last mark contains {@code text}; returns that output and moves the mark past it. */
    String until(String text, long maxSteps) {
        long budget = maxSteps;
        while (true) {
            int at = out.indexOf(text, mark);
            if (at >= 0) {
                String s = out.substring(mark, at + text.length());
                mark = at + text.length();
                return s;
            }
            assertTrue(budget > 0, () -> "no \"" + text + "\" within " + maxSteps + " steps; output:\n" + out.substring(mark));
            assertFalse(computer.cpu().isHalted(), () -> "machine halted; output:\n" + out.substring(mark));
            run(20_000);
            budget -= 20_000;
        }
    }

    /** Feeds bytes to the UART receiver, running the machine while its FIFO is full. */
    void type(String s) {
        for (char ch : s.toCharArray()) {
            int tries = 0;
            while (!computer.machine().uart().receive(ch)) {
                assertTrue(++tries < 1000, "the guest does not drain the UART");
                run(2_000);
            }
        }
    }

    /** Types a command line and returns its output (without the echoed line and the next "$ " prompt). */
    String command(String line, long maxSteps) {
        type(line + "\n");
        until(line + "\n", maxSteps);
        String s = until("$ ", maxSteps);
        return s.substring(0, s.length() - 2);
    }

    String command(String line) { return command(line, 3_000_000); }

    String output() { return out.toString(); }
}
