package io.github.alenewport.silicon.cpu.riscv;

import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.MemoryAccessException;

/**
 * Sv32 (RV32) / Sv39 (RV64) translation with a direct-mapped TLB of 4 KiB entries. A superpage is
 * cached piecewise as the 4 KiB pages actually touched; each entry remembers its leaf level so
 * {@code sfence.vma addr} drops every piece of the superpage. Permissions are re-checked on every
 * hit, so privilege, SUM and MXR changes need no flush. A and D are set by the walker.
 */
final class Mmu {
    static final int FETCH = 0, LOAD = 1, STORE = 2;

    private static final int V = 1, R = 2, W = 4, X = 8, U = 16, A = 64, D = 128;

    private final Bus bus;
    private final boolean rv32;
    private final int levels, pteSize, vpnBits;
    private final int indexMask;
    private final long[] tagVpn;   // va >>> 12, or -1 when invalid
    private final long[] physPage; // physical address of the 4 KiB page
    private final byte[] pteFlags;
    private final byte[] leafLevel;
    private boolean enabled;
    private long rootPage;
    long hits, misses;

    Mmu(Bus bus, boolean rv32, int tlbEntries) {
        if (tlbEntries <= 0 || Integer.bitCount(tlbEntries) != 1) throw new IllegalArgumentException("TLB entries must be a power of two");
        this.bus = bus;
        this.rv32 = rv32;
        levels = rv32 ? 2 : 3;
        pteSize = rv32 ? 4 : 8;
        vpnBits = rv32 ? 10 : 9;
        indexMask = tlbEntries - 1;
        tagVpn = new long[tlbEntries];
        physPage = new long[tlbEntries];
        pteFlags = new byte[tlbEntries];
        leafLevel = new byte[tlbEntries];
        flush();
    }

    int tlbEntries() { return tagVpn.length; }

    boolean enabled() { return enabled; }

    void setRoot(boolean enabled, long rootPpn) {
        this.enabled = enabled;
        this.rootPage = rootPpn << 12;
        flush(); // no ASIDs, so a new root invalidates everything (more conservative than the spec requires)
    }

    void flush() { java.util.Arrays.fill(tagVpn, -1L); }

    /** TLB contents, mode and counters; kept (not flushed) by snapshots so replay sees the same hits and stale entries. */
    record Saved(long[] tagVpn, long[] physPage, byte[] pteFlags, byte[] leafLevel, boolean enabled, long rootPage, long hits, long misses) { }

    Saved save() { return new Saved(tagVpn.clone(), physPage.clone(), pteFlags.clone(), leafLevel.clone(), enabled, rootPage, hits, misses); }

    void restore(Saved s) {
        if (s.tagVpn.length != tagVpn.length) throw new IllegalArgumentException("state is for a TLB of another size");
        System.arraycopy(s.tagVpn, 0, tagVpn, 0, tagVpn.length);
        System.arraycopy(s.physPage, 0, physPage, 0, physPage.length);
        System.arraycopy(s.pteFlags, 0, pteFlags, 0, pteFlags.length);
        System.arraycopy(s.leafLevel, 0, leafLevel, 0, leafLevel.length);
        enabled = s.enabled;
        rootPage = s.rootPage;
        hits = s.hits;
        misses = s.misses;
    }

    void flush(long va) {
        long vpn = va >>> 12;
        for (int i = 0; i < tagVpn.length; i++) {
            int shift = leafLevel[i] * vpnBits;
            if (tagVpn[i] != -1 && tagVpn[i] >>> shift == vpn >>> shift) tagVpn[i] = -1;
        }
    }

    /** Translates {@code va} for an access by effective privilege {@code priv} (U or S). */
    long translate(long va, int access, int priv, boolean sum, boolean mxr) {
        if (!rv32 && (va << 25 >> 25) != va) throw pageFault(access, va); // Sv39 addresses are sign-extended from bit 38
        long vpn = va >>> 12;
        int i = (int) vpn & indexMask;
        if (tagVpn[i] == vpn && (access != STORE || (pteFlags[i] & D) != 0)) {
            hits++;
            if (!allowed(pteFlags[i], access, priv, sum, mxr)) throw pageFault(access, va);
            return physPage[i] | (va & 0xFFF);
        }
        misses++;
        return walk(va, access, priv, sum, mxr);
    }

    private long walk(long va, int access, int priv, boolean sum, boolean mxr) {
        long table = rootPage;
        for (int level = levels - 1; level >= 0; level--) {
            long pteAddr = table + ((va >>> (12 + level * vpnBits)) & ((1L << vpnBits) - 1)) * pteSize;
            long pte = readPte(pteAddr, access, va);
            boolean reservedBits = !rv32 && (pte >>> 54) != 0; // Svpbmt/Svnapot are not implemented
            if ((pte & V) == 0 || (pte & (R | W)) == W || reservedBits) throw pageFault(access, va);
            long ppn = rv32 ? pte >>> 10 : (pte >>> 10) & ((1L << 44) - 1);
            if ((pte & (R | X)) == 0) {
                table = ppn << 12;
                continue;
            }
            if (!allowed((int) pte, access, priv, sum, mxr)) throw pageFault(access, va);
            long low = (1L << (level * vpnBits)) - 1;
            if ((ppn & low) != 0) throw pageFault(access, va); // misaligned superpage
            long updated = pte | A | (access == STORE ? D : 0);
            if (updated != pte) writePte(pteAddr, updated, access, va);
            long page = ((ppn & ~low) | ((va >>> 12) & low)) << 12;
            int i = (int) (va >>> 12) & indexMask;
            tagVpn[i] = va >>> 12;
            physPage[i] = page;
            pteFlags[i] = (byte) updated;
            leafLevel[i] = (byte) level;
            return page | (va & 0xFFF);
        }
        throw pageFault(access, va); // pointer PTE at the last level
    }

    private static boolean allowed(int flags, int access, int priv, boolean sum, boolean mxr) {
        boolean ok = switch (access) {
            case FETCH -> (flags & X) != 0;
            case LOAD -> (flags & R) != 0 || (mxr && (flags & X) != 0);
            default -> (flags & W) != 0;
        };
        if ((flags & U) != 0) return ok && (priv == Csr.PRV_U || (sum && access != FETCH));
        return ok && priv != Csr.PRV_U;
    }

    private long readPte(long addr, int access, long va) {
        try {
            return bus.load(addr, pteSize);
        } catch (MemoryAccessException e) {
            throw accessFault(access, va);
        }
    }

    private void writePte(long addr, long pte, int access, long va) {
        try {
            bus.store(addr, pteSize, pte);
        } catch (MemoryAccessException e) {
            throw accessFault(access, va);
        }
    }

    static Trap pageFault(int access, long va) {
        return new Trap(access == FETCH ? Cause.INSTRUCTION_PAGE_FAULT : access == LOAD ? Cause.LOAD_PAGE_FAULT : Cause.STORE_PAGE_FAULT, va);
    }

    static Trap accessFault(int access, long va) {
        return new Trap(access == FETCH ? Cause.INSTRUCTION_ACCESS_FAULT : access == LOAD ? Cause.LOAD_ACCESS_FAULT : Cause.STORE_ACCESS_FAULT, va);
    }
}
