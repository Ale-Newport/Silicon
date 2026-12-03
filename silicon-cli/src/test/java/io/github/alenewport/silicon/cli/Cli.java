package io.github.alenewport.silicon.cli;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/** Test helper: runs the {@code silicon} command line with captured stdin, stdout and stderr. */
final class Cli {
    private Cli() { }

    record Result(int code, String out, String err) {
        /** Asserts success and returns stdout. */
        String ok() {
            assertEquals(0, code, err);
            return out;
        }

        /** Asserts that the command failed with {@code expected}, one line per error and no stack trace. */
        Result fails(int expected, String errContains) {
            assertEquals(expected, code, "exit code; stderr: " + err);
            assertTrue(err.contains(errContains), err);
            assertFalse(err.contains("\tat "), "no stack trace: " + err);
            return this;
        }
    }

    /** A SiliconC program using the runtime libraries. */
    static final String HELLO_SC = """
            int square(int x) { return x * x; }
            int main() {
                puts("Hello from SiliconC!");
                for (int i = 1; i <= 3; i++) fmt_printf(putchar, "%d^2 = %d\\n", i, square(i));
                return 0;
            }
            """;

    static Result run(String... args) { return runWithInput("", args); }

    static Result runWithInput(String input, String... args) {
        PrintStream oldOut = System.out, oldErr = System.err;
        InputStream oldIn = System.in;
        ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
        try {
            System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int code = SiliconCli.commandLine().execute(args);
            System.out.flush();
            return new Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setIn(oldIn);
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
    }

    /** A RV32 assembly program that prints {@code text} through the UART and exits with {@code code}. */
    static String helloAsm(String text, int code) {
        return """
                    .text
                    .globl _start
                _start:
                    la a0, msg
                    li t0, 0x10000000
                1:  lbu t1, 0(a0)
                    beqz t1, 2f
                    sb t1, 0(t0)
                    addi a0, a0, 1
                    j 1b
                2:  li t0, 0x00100000
                    li t1, %d
                    sw t1, 0(t0)
                3:  j 3b
                    .section .rodata
                msg: .asciz "%s"
                """.formatted(code == 0 ? 0x5555 : 0x3333 | code << 16, text);
    }
}
