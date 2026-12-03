package io.github.alenewport.silicon.cpu.riscv;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.Ram;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Replays the Unicorn-generated fixtures from {@code tools/riscv-diff/gen_golden.py} and compares
 * every register and the data region against the reference results.
 */
class GoldenTest {
    private static final String[] FILES = {"rv32im_alu", "rv32im_mem", "rv64im_alu", "rv64im_mem"};

    @TestFactory
    Stream<DynamicTest> replayFixtures() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (String file : FILES) {
            JsonObject doc = load("/riscv/golden/" + file + ".json");
            for (JsonElement c : doc.getAsJsonArray("cases")) {
                JsonObject kase = c.getAsJsonObject();
                tests.add(DynamicTest.dynamicTest(file + " seed " + kase.get("seed").getAsInt(), () -> replay(doc, kase)));
            }
        }
        assertEquals(64, tests.size());
        return tests.stream();
    }

    private static JsonObject load(String resource) throws IOException {
        var in = GoldenTest.class.getResourceAsStream(resource);
        assertNotNull(in, resource);
        try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(r).getAsJsonObject();
        }
    }

    private static long hex(JsonElement e) { return Long.parseUnsignedLong(e.getAsString().substring(2), 16); }

    private static void replay(JsonObject doc, JsonObject kase) throws NoSuchAlgorithmException {
        int xlen = doc.get("xlen").getAsInt();
        long codeBase = hex(doc.get("codeBase")), dataBase = hex(doc.get("dataBase"));
        int dataSize = doc.get("dataSize").getAsInt();
        Bus bus = new Bus();
        Ram code = new Ram("code", 0x1_0000), data = new Ram("data", 0x1000);
        bus.map(codeBase, code).map(dataBase, data);
        JsonArray words = kase.getAsJsonArray("code");
        for (int i = 0; i < words.size(); i++) bus.store(codeBase + 4L * i, 4, words.get(i).getAsLong());
        if (kase.has("dataInit")) data.load(0, HexFormat.of().parseHex(kase.get("dataInit").getAsString()));

        RiscvCpu cpu = new RiscvCpu(xlen, bus);
        cpu.reset(codeBase);
        JsonArray init = kase.getAsJsonArray("initRegs");
        for (int i = 1; i < 32; i++) cpu.setReg(i, hex(init.get(i)));
        for (int i = 0; i < words.size(); i++) cpu.step();

        assertEquals(words.size(), cpu.instret(), "a trap was taken (mcause " + cpu.readCsr(Csr.MCAUSE) + ")");
        assertEquals(codeBase + 4L * words.size(), cpu.pc());
        JsonArray expected = kase.getAsJsonArray("finalRegs");
        for (int i = 0; i < 32; i++)
            assertEquals(hex(expected.get(i)), cpu.reg(i), "x" + i);
        if (kase.has("dataSha256")) {
            byte[] window = java.util.Arrays.copyOf(data.data(), dataSize);
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(window));
            assertEquals(kase.get("dataSha256").getAsString(), sha, "data region differs");
        }
    }
}
