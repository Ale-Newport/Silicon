package io.github.alenewport.silicon.perf;

import com.google.gson.GsonBuilder;
import io.github.alenewport.silicon.mem.cache.Cache;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Performance counters of one timing-model run, for the performance lab and the CLI. Maps keep
 * insertion order. {@code memory} is null when the model ran without a cache hierarchy.
 */
public record PerfReport(String model, long cycles, long instructions, double ipc, double cpi,
                         Map<String, Long> instructionMix, Map<String, Long> stallCycles, Branch branch,
                         List<CacheLevel> caches, Memory memory, Map<String, Double> fuUtilization, Energy energy) {

    /** Conditional-branch direction statistics plus all control redirects (mispredicted branches and jumps). */
    public record Branch(String predictor, long conditional, long mispredicted, double accuracy, long redirects) { }

    public record CacheLevel(String name, long accesses, long hits, long misses, double hitRate, long evictions, long writebacks) {
        public static CacheLevel of(String name, Cache.Stats s) {
            return new CacheLevel(name, s.accesses(), s.hits(), s.misses(), s.hitRate(), s.evictions(), s.writebacks());
        }
    }

    /** Demand accesses into the hierarchy, their summed latency, and main-memory line transfers. */
    public record Memory(long accesses, long totalLatency, double averageLatency, long mainMemoryReads, long mainMemoryWrites) { }

    public record Energy(double totalPicojoules, Map<String, Double> componentsPicojoules) {
        public Energy {
            componentsPicojoules = Collections.unmodifiableMap(new LinkedHashMap<>(componentsPicojoules));
        }
    }

    public PerfReport {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(energy, "energy");
        instructionMix = Collections.unmodifiableMap(new LinkedHashMap<>(instructionMix));
        stallCycles = Collections.unmodifiableMap(new LinkedHashMap<>(stallCycles));
        fuUtilization = Collections.unmodifiableMap(new LinkedHashMap<>(fuUtilization));
        caches = List.copyOf(caches);
    }

    /** Builds a report, deriving IPC and CPI (0 when undefined). */
    public static PerfReport of(String model, long cycles, long instructions, Map<String, Long> instructionMix,
                                Map<String, Long> stallCycles, Branch branch, List<CacheLevel> caches, Memory memory,
                                Map<String, Double> fuUtilization, Energy energy) {
        double ipc = cycles == 0 ? 0 : (double) instructions / cycles, cpi = instructions == 0 ? 0 : (double) cycles / instructions;
        return new PerfReport(model, cycles, instructions, ipc, cpi, instructionMix, stallCycles, branch, caches, memory, fuUtilization, energy);
    }

    public long totalStallCycles() { return stallCycles.values().stream().mapToLong(Long::longValue).sum(); }

    public String toJson() { return new GsonBuilder().setPrettyPrinting().create().toJson(this); }

    /** Two columns, {@code metric,value}, one row per counter with dotted metric names. */
    public String toCsv() {
        StringBuilder sb = new StringBuilder("metric,value\n");
        row(sb, "model", model);
        row(sb, "cycles", cycles);
        row(sb, "instructions", instructions);
        row(sb, "ipc", ipc);
        row(sb, "cpi", cpi);
        instructionMix.forEach((k, v) -> row(sb, "mix." + k, v));
        stallCycles.forEach((k, v) -> row(sb, "stall." + k, v));
        row(sb, "branch.predictor", branch.predictor());
        row(sb, "branch.conditional", branch.conditional());
        row(sb, "branch.mispredicted", branch.mispredicted());
        row(sb, "branch.accuracy", branch.accuracy());
        row(sb, "branch.redirects", branch.redirects());
        for (CacheLevel c : caches) {
            String p = "cache." + c.name() + ".";
            row(sb, p + "accesses", c.accesses());
            row(sb, p + "hits", c.hits());
            row(sb, p + "misses", c.misses());
            row(sb, p + "hitRate", c.hitRate());
            row(sb, p + "evictions", c.evictions());
            row(sb, p + "writebacks", c.writebacks());
        }
        if (memory != null) {
            row(sb, "memory.accesses", memory.accesses());
            row(sb, "memory.totalLatency", memory.totalLatency());
            row(sb, "memory.averageLatency", memory.averageLatency());
            row(sb, "memory.mainMemoryReads", memory.mainMemoryReads());
            row(sb, "memory.mainMemoryWrites", memory.mainMemoryWrites());
        }
        fuUtilization.forEach((k, v) -> row(sb, "fu." + k, v));
        row(sb, "energy.totalPicojoules", energy.totalPicojoules());
        energy.componentsPicojoules().forEach((k, v) -> row(sb, "energy." + k, v));
        return sb.toString();
    }

    private static void row(StringBuilder sb, String metric, Object value) {
        String v = value instanceof Double d ? String.format(Locale.ROOT, "%.6g", d) : String.valueOf(value);
        sb.append(csv(metric)).append(',').append(csv(v)).append('\n');
    }

    private static String csv(String s) {
        return s.contains(",") || s.contains("\"") || s.contains("\n") ? '"' + s.replace("\"", "\"\"") + '"' : s;
    }
}
