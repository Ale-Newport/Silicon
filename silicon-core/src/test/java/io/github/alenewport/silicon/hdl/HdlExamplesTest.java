package io.github.alenewport.silicon.hdl;

import static org.junit.jupiter.api.Assertions.*;

import io.github.alenewport.silicon.hdl.HdlRunner.Result;
import io.github.alenewport.silicon.hdl.HdlRunner.Stop;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Runs every bundled example's self-checking testbench and compares its output with a golden file. */
class HdlExamplesTest {
    static final List<String> EXAMPLES = List.of("half_adder", "full_adder", "ripple_adder4", "alu8", "mux", "decoder",
            "dff_reset", "counter4", "shift_register", "traffic_light", "register_file");

    static String resource(String path) {
        try (InputStream in = HdlExamplesTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing resource " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    static String example(String name) { return resource("/silicon/hdl/" + name + ".v"); }

    @ParameterizedTest
    @ValueSource(strings = {"half_adder", "full_adder", "ripple_adder4", "alu8", "mux", "decoder",
            "dff_reset", "counter4", "shift_register", "traffic_light", "register_file"})
    void exampleMatchesGoldenOutput(String name) {
        Result r = HdlRunner.run(name + ".v", example(name), "tb_" + name, HdlRunner.Limits.DEFAULT);
        String actual = String.join("\n", r.output()) + "\n";
        assertEquals(Stop.FINISH, r.stop(), r.message() + "\n" + actual);
        assertTrue(r.output().getLast().startsWith("PASS"), actual);
        assertEquals(resource("/silicon/hdl/golden/" + name + ".txt"), actual, "golden output of " + name);
    }
}
