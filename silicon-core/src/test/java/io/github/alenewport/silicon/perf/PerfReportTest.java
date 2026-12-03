package io.github.alenewport.silicon.perf;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.alenewport.silicon.mem.cache.Cache;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PerfReportTest {
    private static PerfReport sample(PerfReport.Memory memory) {
        return PerfReport.of("in-order, 5-stage", 200, 100, Map.of("ALU", 60L, "LOAD", 40L), Map.of("LOAD_USE", 12L, "CONTROL", 8L),
                new PerfReport.Branch("2-bit (64)", 10, 2, 0.8, 3),
                List.of(PerfReport.CacheLevel.of("L1D", new Cache.Stats(30, 10, 25, 9, 6, 2, 1))),
                memory, Map.of("ALU", 0.3), new PerfReport.Energy(1234.5, Map.of("core", 1000.0, "L1D", 234.5)));
    }

    @Test
    void derivesRatesAndExportsJson() {
        PerfReport r = sample(new PerfReport.Memory(40, 160, 4.0, 6, 1));
        assertEquals(0.5, r.ipc());
        assertEquals(2.0, r.cpi());
        assertEquals(20, r.totalStallCycles());
        JsonObject j = JsonParser.parseString(r.toJson()).getAsJsonObject();
        assertEquals(200, j.get("cycles").getAsLong());
        assertEquals(0.5, j.get("ipc").getAsDouble());
        assertEquals(12, j.getAsJsonObject("stallCycles").get("LOAD_USE").getAsLong());
        assertEquals(6, j.getAsJsonArray("caches").get(0).getAsJsonObject().get("misses").getAsLong());
        assertEquals(0.85, j.getAsJsonArray("caches").get(0).getAsJsonObject().get("hitRate").getAsDouble(), 1e-12);
        assertEquals(1234.5, j.getAsJsonObject("energy").get("totalPicojoules").getAsDouble());
        assertEquals(4.0, j.getAsJsonObject("memory").get("averageLatency").getAsDouble());
    }

    @Test
    void exportsCsvWithQuotingAndWithoutMemory() {
        String csv = sample(null).toCsv();
        assertTrue(csv.startsWith("metric,value\nmodel,\"in-order, 5-stage\"\ncycles,200\n"), csv);
        assertTrue(csv.contains("\nipc,0.500000\n"));
        assertTrue(csv.contains("\nstall.CONTROL,8\n"));
        assertTrue(csv.contains("\ncache.L1D.writebacks,1\n"));
        assertTrue(csv.contains("\nbranch.redirects,3\n"));
        assertTrue(csv.contains("\nenergy.L1D,234.500\n"));
        assertFalse(csv.contains("memory."));
        for (String line : csv.split("\n")) assertTrue(line.matches("[^,]+,.*"), line);
    }

    @Test
    void emptyRunHasZeroRatesAndValidatesRequiredParts() {
        PerfReport r = PerfReport.of("x", 0, 0, Map.of(), Map.of(), new PerfReport.Branch("none", 0, 0, 1, 0), List.of(), null, Map.of(),
                new PerfReport.Energy(0, Map.of()));
        assertEquals(0, r.ipc());
        assertEquals(0, r.cpi());
        assertThrows(NullPointerException.class, () -> PerfReport.of("x", 0, 0, Map.of(), Map.of(), null, List.of(), null, Map.of(),
                new PerfReport.Energy(0, Map.of())));
    }
}
