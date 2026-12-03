package io.github.alenewport.silicon.perf.lab;

import io.github.alenewport.silicon.mem.cache.CacheConfig;
import io.github.alenewport.silicon.perf.branch.BranchPredictor;
import java.util.Objects;

/**
 * Everything the performance lab varies: the timing model, branch prediction, the memory system and
 * the guest clock. Immutable; the {@code with} methods return modified copies for sweeps.
 *
 * @param clockHz  guest clock, used only to convert guest cycles to guest seconds
 * @param maxSteps functional-simulation step budget of one run
 */
public record LabConfig(Core core, Branch branch, Memory memory, double clockHz, long maxSteps) {
    public enum Model { IN_ORDER, SUPERSCALAR, OUT_OF_ORDER }

    /**
     * @param forwarding only used by the in-order model
     * @param width      issue width of the superscalar and out-of-order models
     */
    public record Core(Model model, boolean forwarding, int mulLatency, int divLatency, int width) {
        public Core {
            Objects.requireNonNull(model, "model");
            if (mulLatency < 1 || divLatency < 1 || width < 1) throw new IllegalArgumentException("latencies and width must be >= 1");
        }

        public Core withModel(Model m) { return new Core(m, forwarding, mulLatency, divLatency, width); }
        public Core withForwarding(boolean f) { return new Core(model, f, mulLatency, divLatency, width); }
        public Core withMulDivLatency(int mul, int div) { return new Core(model, forwarding, mul, div, width); }
        public Core withWidth(int w) { return new Core(model, forwarding, mulLatency, divLatency, w); }
    }

    /**
     * @param size       table entries for the one- and two-bit predictors, history bits for gshare, unused otherwise
     * @param btbEntries branch target buffer entries, 0 for none
     */
    public record Branch(BranchPredictor.Kind kind, int size, int btbEntries) {
        public Branch {
            Objects.requireNonNull(kind, "kind");
            if (btbEntries < 0) throw new IllegalArgumentException("btbEntries must be >= 0");
        }

        BranchPredictor predictor() {
            return switch (kind) {
                case STATIC_NOT_TAKEN -> BranchPredictor.staticNotTaken();
                case STATIC_BTFN -> BranchPredictor.btfn();
                case ONE_BIT -> BranchPredictor.oneBit(size);
                case TWO_BIT -> BranchPredictor.twoBit(size);
                case GSHARE -> BranchPredictor.gshare(size);
            };
        }
    }

    /**
     * Cache hierarchy and TLB. With {@code l1i} and {@code l1d} null there is no hierarchy (every
     * access takes one cycle); {@code l2} may be null. A TLB with {@code tlbEntries} 0 is absent.
     * Pass the same config for {@code l1i} and {@code l1d} to get two equal split caches.
     *
     * @param memoryLatency main-memory cycles per line access
     */
    public record Memory(CacheConfig l1i, CacheConfig l1d, CacheConfig l2, int memoryLatency, int tlbEntries, int tlbWays, int tlbMissPenalty) {
        public Memory {
            if ((l1i == null) != (l1d == null) || (l1i == null && l2 != null)) throw new IllegalArgumentException("give both L1s (and L2 only with them)");
            if (memoryLatency < 0 || tlbEntries < 0 || tlbMissPenalty < 0) throw new IllegalArgumentException("negative memory parameter");
        }

        public Memory withL1d(CacheConfig c) { return new Memory(l1i, c, l2, memoryLatency, tlbEntries, tlbWays, tlbMissPenalty); }
        public Memory withL1i(CacheConfig c) { return new Memory(c, l1d, l2, memoryLatency, tlbEntries, tlbWays, tlbMissPenalty); }
        public Memory withL2(CacheConfig c) { return new Memory(l1i, l1d, c, memoryLatency, tlbEntries, tlbWays, tlbMissPenalty); }
        public Memory withMemoryLatency(int l) { return new Memory(l1i, l1d, l2, l, tlbEntries, tlbWays, tlbMissPenalty); }
        public Memory withTlb(int entries, int ways, int missPenalty) { return new Memory(l1i, l1d, l2, memoryLatency, entries, ways, missPenalty); }
    }

    /**
     * Classic 5-stage in-order core with forwarding, 3-cycle multiply and 20-cycle divide; 2-bit
     * predictor (512 entries) and 64-entry BTB; 16 KiB 4-way L1s (1 cycle), 256 KiB 8-way L2 (10
     * cycles), 64-byte lines, 100-cycle memory; 32-entry 4-way TLB with a 20-cycle walk; 1 GHz.
     */
    public static final LabConfig DEFAULT = new LabConfig(
            new Core(Model.IN_ORDER, true, 3, 20, 2),
            new Branch(BranchPredictor.Kind.TWO_BIT, 512, 64),
            new Memory(CacheConfig.of("L1I", 16 << 10, 64, 4), CacheConfig.of("L1D", 16 << 10, 64, 4),
                    CacheConfig.of("L2", 256 << 10, 64, 8).withLatency(10), 100, 32, 4, 20),
            1e9, 100_000_000);

    public LabConfig {
        Objects.requireNonNull(core, "core");
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(memory, "memory");
        if (!(clockHz > 0) || Double.isInfinite(clockHz)) throw new IllegalArgumentException("clockHz must be positive");
        if (maxSteps < 1) throw new IllegalArgumentException("maxSteps must be >= 1");
    }

    public LabConfig withCore(Core c) { return new LabConfig(c, branch, memory, clockHz, maxSteps); }
    public LabConfig withBranch(Branch b) { return new LabConfig(core, b, memory, clockHz, maxSteps); }
    public LabConfig withMemory(Memory m) { return new LabConfig(core, branch, m, clockHz, maxSteps); }
    public LabConfig withClockHz(double hz) { return new LabConfig(core, branch, memory, hz, maxSteps); }
    public LabConfig withMaxSteps(long n) { return new LabConfig(core, branch, memory, clockHz, n); }
}
