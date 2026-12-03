package io.github.alenewport.silicon.mem.coherence;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Cores with private write-back L1 caches kept coherent by MESI (or MSI) snooping on one atomic
 * bus. Every access completes, bus transaction included, before the next one starts, so any
 * interleaving of per-core operations executes sequentially consistently. Unlike the tag-only
 * timing caches this model carries data (64-bit words) so tests can check that every read returns
 * the most recent write.
 *
 * <p>Transactions: BusRd on a read miss, BusRdX on a write miss, BusUpgr on a write hit to a
 * Shared line. A Modified owner answers BusRd/BusRdX with a Flush that supplies the line
 * cache-to-cache and also updates memory. Clean copies never supply data (memory does). Evicting a
 * Modified line writes it back; Exclusive and Shared lines are dropped silently. Replacement is LRU.
 */
public final class SnoopingSystem {
    public enum Protocol { MSI, MESI }

    public enum State { MODIFIED, EXCLUSIVE, SHARED, INVALID }

    public enum BusTransaction { NONE, BUS_RD, BUS_RDX, BUS_UPGR }

    /** {@code hits} counts accesses that found the line valid, including Shared write hits that needed BusUpgr. */
    public record Stats(long reads, long writes, long hits, long busRd, long busRdX, long busUpgr, long flushes,
                        long invalidations, long cacheToCache, long memoryReads, long writebacks) {
        public long busTransactions() { return busRd + busRdX + busUpgr; }
    }

    public record LineView(int core, int set, int way, State state, long address, List<Long> words) { }

    private static final class Line {
        long addr = -1, lastUse;
        State state = State.INVALID;
        long[] data;
    }

    private final Protocol protocol;
    private final int cores, sets, ways, lineBytes;
    private final Line[][] caches;
    private final Map<Long, long[]> memory = new HashMap<>();
    private BusTransaction last = BusTransaction.NONE;
    private long clock, reads, writes, hits, busRd, busRdX, busUpgr, flushes, invalidations, cacheToCache, memoryReads, writebacks;

    public SnoopingSystem(Protocol protocol, int cores, int sets, int ways, int lineBytes) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        if (cores < 1) throw new IllegalArgumentException("need at least one core");
        if (sets < 1 || Integer.bitCount(sets) != 1) throw new IllegalArgumentException("sets must be a positive power of two, got " + sets);
        if (ways < 1) throw new IllegalArgumentException("ways must be positive");
        if (lineBytes < 8 || Integer.bitCount(lineBytes) != 1) throw new IllegalArgumentException("line size must be a power of two >= 8, got " + lineBytes);
        this.cores = cores;
        this.sets = sets;
        this.ways = ways;
        this.lineBytes = lineBytes;
        caches = new Line[cores][sets * ways];
        for (Line[] c : caches) for (int i = 0; i < c.length; i++) c[i] = new Line();
    }

    public Protocol protocol() { return protocol; }
    public int cores() { return cores; }

    /** Loads the 64-bit word at the 8-byte aligned address {@code addr}. */
    public long read(int core, long addr) {
        check(core, addr);
        reads++;
        long la = lineOf(addr);
        Line l = find(core, la);
        if (l != null) {
            hits++;
            last = BusTransaction.NONE;
        } else {
            busRd++;
            last = BusTransaction.BUS_RD;
            boolean shared = false, supplied = false;
            for (int c = 0; c < cores; c++) {
                Line o = c == core ? null : find(c, la);
                if (o == null) continue;
                shared = true;
                if (o.state == State.MODIFIED) {
                    flush(o);
                    supplied = true;
                }
                o.state = State.SHARED;
            }
            if (!supplied) memoryReads++;
            l = fill(core, la, shared || protocol == Protocol.MSI ? State.SHARED : State.EXCLUSIVE);
        }
        l.lastUse = ++clock;
        return l.data[word(addr)];
    }

    /** Stores a 64-bit word at the 8-byte aligned address {@code addr}. */
    public void write(int core, long addr, long value) {
        check(core, addr);
        writes++;
        long la = lineOf(addr);
        Line l = find(core, la);
        last = BusTransaction.NONE;
        if (l != null) {
            hits++;
            if (l.state == State.SHARED) {
                busUpgr++;
                last = BusTransaction.BUS_UPGR;
                invalidateOthers(core, la);
            }
        } else {
            busRdX++;
            last = BusTransaction.BUS_RDX;
            if (!invalidateOthers(core, la)) memoryReads++;
            l = fill(core, la, State.MODIFIED);
        }
        l.state = State.MODIFIED; // E -> M is silent
        l.data[word(addr)] = value;
        l.lastUse = ++clock;
    }

    /** Bus transaction issued by the most recent access ({@code NONE} for a hit that needed no bus). */
    public BusTransaction lastTransaction() { return last; }

    public State state(int core, long addr) {
        check(core, addr);
        Line l = find(core, lineOf(addr));
        return l == null ? State.INVALID : l.state;
    }

    /** The word as currently held by main memory (possibly stale while a cache holds it Modified). */
    public long memoryWord(long addr) {
        check(0, addr);
        long[] d = memory.get(lineOf(addr));
        return d == null ? 0 : d[word(addr)];
    }

    public Stats stats() {
        return new Stats(reads, writes, hits, busRd, busRdX, busUpgr, flushes, invalidations, cacheToCache, memoryReads, writebacks);
    }

    /** Every way of one core's cache, for state viewers. */
    public List<LineView> lines(int core) {
        check(core, 0);
        List<LineView> out = new ArrayList<>();
        for (int i = 0; i < sets * ways; i++) {
            Line l = caches[core][i];
            boolean v = l.state != State.INVALID;
            out.add(new LineView(core, i / ways, i % ways, l.state, v ? l.addr : -1,
                    v ? Arrays.stream(l.data).boxed().toList() : List.of()));
        }
        return out;
    }

    /**
     * Checks single-writer/multiple-reader (at most one M or E copy, and then no other valid copy),
     * that MSI never uses E, and that every clean copy equals memory.
     *
     * @throws IllegalStateException on the first violation
     */
    public void checkInvariants() {
        Map<Long, List<Line>> copies = new HashMap<>();
        for (Line[] c : caches) for (Line l : c) if (l.state != State.INVALID) copies.computeIfAbsent(l.addr, k -> new ArrayList<>()).add(l);
        for (var e : copies.entrySet()) {
            long owners = e.getValue().stream().filter(l -> l.state == State.MODIFIED || l.state == State.EXCLUSIVE).count();
            if (owners > 1 || owners == 1 && e.getValue().size() > 1)
                throw new IllegalStateException("SWMR violated for line 0x" + Long.toHexString(e.getKey()));
            for (Line l : e.getValue()) {
                if (protocol == Protocol.MSI && l.state == State.EXCLUSIVE) throw new IllegalStateException("E state under MSI");
                if (l.state != State.MODIFIED && !Arrays.equals(l.data, memoryLine(e.getKey())))
                    throw new IllegalStateException("clean copy of line 0x" + Long.toHexString(e.getKey()) + " differs from memory");
            }
        }
    }

    public void reset() {
        for (Line[] c : caches) for (Line l : c) { l.state = State.INVALID; l.addr = -1; l.data = null; }
        memory.clear();
        last = BusTransaction.NONE;
        clock = reads = writes = hits = busRd = busRdX = busUpgr = flushes = invalidations = cacheToCache = memoryReads = writebacks = 0;
    }

    /** Invalidates every other copy, flushing a Modified one; returns true if a cache supplied the line. */
    private boolean invalidateOthers(int core, long la) {
        boolean supplied = false;
        for (int c = 0; c < cores; c++) {
            Line o = c == core ? null : find(c, la);
            if (o == null) continue;
            if (o.state == State.MODIFIED) {
                flush(o);
                supplied = true;
            }
            o.state = State.INVALID;
            invalidations++;
        }
        return supplied;
    }

    private void flush(Line o) {
        memory.put(o.addr, o.data.clone());
        flushes++;
        cacheToCache++;
    }

    private Line fill(int core, long la, State state) {
        Line[] c = caches[core];
        int base = setOf(la) * ways, v = base;
        for (int i = base; i < base + ways; i++) {
            if (c[i].state == State.INVALID) { v = i; break; }
            if (c[i].lastUse < c[v].lastUse) v = i;
        }
        Line l = c[v];
        if (l.state == State.MODIFIED) {
            memory.put(l.addr, l.data.clone());
            writebacks++;
        }
        l.addr = la;
        l.state = state;
        l.data = memoryLine(la).clone();
        return l;
    }

    private Line find(int core, long la) {
        Line[] c = caches[core];
        int base = setOf(la) * ways;
        for (int i = base; i < base + ways; i++) if (c[i].state != State.INVALID && c[i].addr == la) return c[i];
        return null;
    }

    private long[] memoryLine(long la) { return memory.getOrDefault(la, new long[lineBytes / 8]); }
    private long lineOf(long addr) { return addr & -(long) lineBytes; }
    private int setOf(long la) { return (int) ((la / lineBytes) & (sets - 1)); }
    private int word(long addr) { return (int) ((addr & (lineBytes - 1)) >>> 3); }

    private void check(int core, long addr) {
        if (core < 0 || core >= cores) throw new IndexOutOfBoundsException("core " + core + " of " + cores);
        if (addr < 0 || (addr & 7) != 0) throw new IllegalArgumentException("address must be non-negative and 8-byte aligned: 0x" + Long.toHexString(addr));
    }
}
