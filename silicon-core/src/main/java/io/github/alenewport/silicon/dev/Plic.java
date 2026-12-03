package io.github.alenewport.silicon.dev;

import io.github.alenewport.silicon.machine.Stateful;
import io.github.alenewport.silicon.mem.Device;

/**
 * A simplified RISC-V platform-level interrupt controller (PLIC) with sources 1..31, priorities
 * 0..7 and any number of contexts (a context is one privilege mode of one hart: context 0 = hart 0
 * M-mode, context 1 = hart 0 S-mode, and so on). The register layout follows the RISC-V PLIC
 * specification so standard guest drivers work; see {@code docs/devices.md}.
 *
 * <p>All sources are level-triggered: a source is pending while its line is high and it is not
 * claimed. Claiming returns the highest-priority pending source enabled for the context whose
 * priority exceeds the context threshold (ties: lowest id) and marks it in flight until the guest
 * writes the same id back to the complete register.
 *
 * <p>Thread-safe: host input devices may raise lines from a UI thread.
 */
public final class Plic implements Device, Stateful {
    public static final int MAX_SOURCE = 31;
    public static final int MAX_PRIORITY = 7;
    public static final int MAX_CONTEXTS = 15872;
    public static final int PENDING = 0x1000;
    public static final int ENABLE_BASE = 0x2000;
    public static final int ENABLE_STRIDE = 0x80;
    public static final int CONTEXT_BASE = 0x200000;
    public static final int CONTEXT_STRIDE = 0x1000;

    private final String name;
    private final int contexts;
    private final int[] priority = new int[MAX_SOURCE + 1];
    private final int[] enable;
    private final int[] threshold;
    private int level;
    private int inFlight;
    private volatile int version; // bumped by every change that can affect interruptPending

    public Plic(String name, int contexts) {
        if (contexts < 1 || contexts > MAX_CONTEXTS) throw new IllegalArgumentException("contexts must be 1.." + MAX_CONTEXTS);
        this.name = name;
        this.contexts = contexts;
        this.enable = new int[contexts];
        this.threshold = new int[contexts];
    }

    /** A PLIC for one hart with M-mode (context 0) and S-mode (context 1). */
    public Plic(String name) { this(name, 2); }

    @Override public String name() { return name; }
    @Override public long size() { return CONTEXT_BASE + (long) contexts * CONTEXT_STRIDE; }
    public int contexts() { return contexts; }

    /** Changes whenever the PLIC state changes, so a caller can skip re-sampling {@link #interruptPending}. */
    public int version() { return version; }

    /** The wire for {@code source}, to hand to a device. */
    public IrqLine line(int source) {
        checkSource(source);
        return high -> setLevel(source, high);
    }

    public synchronized void setLevel(int source, boolean high) {
        checkSource(source);
        int old = level;
        if (high) level |= 1 << source;
        else level &= ~(1 << source);
        if (level != old) version++;
    }

    /** Sources currently pending (bit n = source n). */
    public synchronized int pending() { return level & ~inFlight; }

    /** True if {@code context} has a claimable interrupt; the CPU samples this into MEIP/SEIP. */
    public synchronized boolean interruptPending(int context) { return best(context) != 0; }

    private int best(int context) {
        int cand = pending() & enable[context];
        int best = 0, bestPrio = threshold[context];
        for (int s = 1; s <= MAX_SOURCE; s++)
            if ((cand >>> s & 1) != 0 && priority[s] > bestPrio) {
                best = s;
                bestPrio = priority[s];
            }
        return best;
    }

    /** Claims the best interrupt for {@code context}; 0 if none. Same as a guest read of the claim register. */
    public synchronized int claim(int context) {
        int s = best(context);
        if (s != 0) {
            inFlight |= 1 << s;
            version++;
        }
        return s;
    }

    /** Signals completion of {@code source}; ids that are not in flight are ignored. */
    public synchronized void complete(int source) {
        if (source >= 1 && source <= MAX_SOURCE) inFlight &= ~(1 << source);
        version++;
    }

    @Override
    public synchronized long read(long offset, int size) {
        int o = Mmio.reg(this, offset, size, false);
        if (o < PENDING) return o >= 0 && o >>> 2 <= MAX_SOURCE ? priority[o >>> 2] : 0;
        if (o == PENDING) return pending() & 0xFFFFFFFFL;
        if (o < CONTEXT_BASE) {
            int c = (o - ENABLE_BASE) / ENABLE_STRIDE;
            return o >= ENABLE_BASE && (o - ENABLE_BASE) % ENABLE_STRIDE == 0 && c < contexts ? enable[c] & 0xFFFFFFFFL : 0;
        }
        int c = (o - CONTEXT_BASE) / CONTEXT_STRIDE, r = (o - CONTEXT_BASE) % CONTEXT_STRIDE;
        if (r == 0) return threshold[c];
        if (r == 4) return claim(c);
        return 0;
    }

    @Override
    public synchronized void write(long offset, int size, long value) {
        int o = Mmio.reg(this, offset, size, true), v = (int) value;
        version++;
        if (o < PENDING) {
            int s = o >>> 2;
            if (s >= 1 && s <= MAX_SOURCE) priority[s] = v & MAX_PRIORITY;
        } else if (o >= ENABLE_BASE && o < CONTEXT_BASE) {
            int c = (o - ENABLE_BASE) / ENABLE_STRIDE;
            if ((o - ENABLE_BASE) % ENABLE_STRIDE == 0 && c < contexts) enable[c] = v & ~1;
        } else if (o >= CONTEXT_BASE) {
            int c = (o - CONTEXT_BASE) / CONTEXT_STRIDE, r = (o - CONTEXT_BASE) % CONTEXT_STRIDE;
            if (r == 0) threshold[c] = v & MAX_PRIORITY;
            else if (r == 4) complete(v);
        }
    }

    /** Clears configuration and claims; line levels are left to the devices, which lower them on their own reset. */
    @Override
    public synchronized void reset() {
        java.util.Arrays.fill(priority, 0);
        java.util.Arrays.fill(enable, 0);
        java.util.Arrays.fill(threshold, 0);
        inFlight = 0;
        version++;
    }

    private record PlicState(int[] priority, int[] enable, int[] threshold, int level, int inFlight) implements Stateful.State {
        @Override public long bytesExcluding(State a, State b) { return 64 + 4L * (priority.length + enable.length + threshold.length); }
    }

    /** Configuration, claims in flight and the line levels last driven by the devices. */
    @Override
    public synchronized State saveState(State previous) {
        return new PlicState(priority.clone(), enable.clone(), threshold.clone(), level, inFlight);
    }

    @Override
    public synchronized void restoreState(State state) {
        PlicState s = Stateful.cast(state, PlicState.class);
        if (s.enable.length != contexts) throw new IllegalArgumentException("state is for a PLIC with " + s.enable.length + " contexts");
        System.arraycopy(s.priority, 0, priority, 0, priority.length);
        System.arraycopy(s.enable, 0, enable, 0, contexts);
        System.arraycopy(s.threshold, 0, threshold, 0, contexts);
        level = s.level;
        inFlight = s.inFlight;
        version++;
    }

    private static void checkSource(int s) {
        if (s < 1 || s > MAX_SOURCE) throw new IllegalArgumentException("interrupt source must be 1.." + MAX_SOURCE);
    }
}
