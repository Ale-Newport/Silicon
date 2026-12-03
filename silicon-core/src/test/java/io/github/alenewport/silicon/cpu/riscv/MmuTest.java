package io.github.alenewport.silicon.cpu.riscv;

import static io.github.alenewport.silicon.cpu.riscv.Asm.*;
import static io.github.alenewport.silicon.cpu.riscv.Csr.*;
import static io.github.alenewport.silicon.cpu.riscv.Hart.RAM;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MmuTest {
    static final int V = 1, R = 2, W = 4, X = 8, U = 16, A = 64, D = 128;
    static final long CODE = RAM + 0x1000, DATA_VA = 0x1000_0000L, DATA_PA = RAM + 0x4_0000, ROOT = RAM + 0x8_0000;

    /** Builds page tables in the hart's RAM. */
    static final class Tables {
        final Hart h;
        final boolean sv32;
        final int levels, pteSize, vpnBits;
        long next = ROOT + 0x1000;

        Tables(Hart h) {
            this.h = h;
            sv32 = h.cpu.xlen() == 32;
            levels = sv32 ? 2 : 3;
            pteSize = sv32 ? 4 : 8;
            vpnBits = sv32 ? 10 : 9;
        }

        long pteAddr(long va, int level) {
            long table = ROOT;
            for (int lvl = levels - 1; lvl > level; lvl--) {
                long addr = slot(table, va, lvl);
                long pte = h.bus.load(addr, pteSize);
                if ((pte & V) == 0) {
                    pte = (next >>> 12) << 10 | V;
                    next += 0x1000;
                    h.bus.store(addr, pteSize, pte);
                }
                table = (pte >>> 10 & ((1L << 44) - 1)) << 12;
            }
            return slot(table, va, level);
        }

        private long slot(long table, long va, int level) {
            return table + ((va >>> (12 + level * vpnBits)) & ((1L << vpnBits) - 1)) * pteSize;
        }

        Tables map(long va, long pa, int flags, int level) {
            h.bus.store(pteAddr(va, level), pteSize, (pa >>> 12) << 10 | flags);
            return this;
        }

        Tables map(long va, long pa, int flags) { return map(va, pa, flags, 0); }

        long pte(long va, int level) { return h.bus.load(pteAddr(va, level), pteSize); }

        long satp() { return sv32 ? 1L << 31 | ROOT >>> 12 : 8L << 60 | ROOT >>> 12; }
    }

    /** Hart with paging on and RAM identity-mapped (superpage) with {@code codeFlags}; data page mapped RW. */
    private static Tables paged(int xlen, int codeFlags) {
        Hart h = new Hart(xlen).csr(MTVEC, RAM + 0x400).csr(STVEC, RAM + 0x800);
        Tables t = new Tables(h);
        t.map(RAM, RAM, V | codeFlags, t.levels - 1);
        t.map(DATA_VA, DATA_PA, V | R | W);
        h.csr(SATP, t.satp());
        h.bus.store(DATA_PA, 8, 0x1122_3344_5566_7788L);
        return t;
    }

    @ParameterizedTest
    @ValueSource(ints = {32, 64})
    void translatesAndSetsAccessedAndDirty(int xlen) {
        Tables t = paged(xlen, R | X);
        Hart h = t.h.reg(1, DATA_VA).reg(2, 0x55).code(CODE, lw(3, 1, 4), sw(2, 1, 8)).enter(PRV_S, CODE).run(1);
        assertEquals(CODE + 4, h.cpu.pc());
        assertEquals(0x1122_3344L, h.x(3));
        assertEquals(A, t.pte(DATA_VA, 0) & (A | D));
        assertEquals(A, t.pte(RAM, t.levels - 1) & (A | D)); // fetch sets A on the code superpage
        h.run(1);
        assertEquals(0x55, h.bus.load(DATA_PA + 8, 4));
        assertEquals(A | D, t.pte(DATA_VA, 0) & (A | D)); // store re-walks to set D despite the TLB hit
    }

    @Test
    void machineModeIgnoresSatpUnlessMprv() {
        Tables t = paged(64, R | X);
        Hart h = t.h.reg(1, DATA_PA).code(ld(3, 1, 0)).run(1);
        assertEquals(0x1122_3344_5566_7788L, h.x(3));
        h = paged(64, R | X).h.reg(1, DATA_VA).csr(MSTATUS, MPRV | (long) PRV_S << MPP_SHIFT).code(ld(3, 1, 0)).run(1);
        assertEquals(0x1122_3344_5566_7788L, h.x(3));
        assertEquals(PRV_M, h.cpu.privilege());
    }

    @Test
    void sv39Superpages() {
        Tables t = paged(64, R | X);
        t.map(0x4000_0000L, RAM, V | R | W, 1);             // 2 MiB megapage
        t.map(0xFFFF_FFC0_0000_0000L, RAM, V | R, 2); // 1 GiB gigapage in the negative (sign-extended) half
        Hart h = t.h.reg(1, 0x4000_0000L + 0x4_0000).reg(2, 0xFFFF_FFC0_0004_0008L)
                .code(CODE, ld(3, 1, 0), lw(4, 2, -8)).enter(PRV_S, CODE).run(2);
        assertEquals(0x1122_3344_5566_7788L, h.x(3));
        assertEquals(0x5566_7788L, h.x(4));
    }

    @Test
    void sv32Megapage() {
        Tables t = paged(32, R | X);
        t.map(0x0040_0000L, RAM, V | R, 1); // 4 MiB megapage
        Hart h = t.h.reg(1, 0x0044_0000L).code(CODE, lw(3, 1, 0)).enter(PRV_S, CODE).run(1);
        assertEquals(0x5566_7788L, h.x(3));
    }

    @Test
    void misalignedSuperpageFaults() {
        Tables t = paged(64, R | X);
        t.map(0x4000_0000L, RAM + 0x1000, V | R, 1);
        Hart h = t.h.reg(1, 0x4000_0000L).code(CODE, ld(3, 1, 0)).enter(PRV_S, CODE).run(1);
        assertEquals(Cause.LOAD_PAGE_FAULT, h.csr(MCAUSE));
        assertEquals(0x4000_0000L, h.csr(MTVAL));
    }

    private static void assertFault(Tables t, int priv, int inst, long mstatusBits, int cause, long tval) {
        Hart h = t.h.reg(1, DATA_VA).csr(MSTATUS, mstatusBits).code(CODE, inst).enter(priv, CODE).run(1);
        assertEquals(cause, h.csr(MCAUSE), "0x" + Integer.toHexString(inst));
        assertEquals(tval, h.csr(MTVAL));
        assertEquals(CODE, h.csr(MEPC));
    }

    @Test
    void permissionFaults() {
        // no R
        Tables t = paged(64, R | X);
        t.map(DATA_VA, DATA_PA, V | X);
        assertFault(t, PRV_S, ld(3, 1, 0), 0, Cause.LOAD_PAGE_FAULT, DATA_VA);
        // MXR makes X pages readable
        t = paged(64, R | X);
        t.map(DATA_VA, DATA_PA, V | X);
        Hart h = t.h.reg(1, DATA_VA).csr(MSTATUS, MXR).code(CODE, ld(3, 1, 0)).enter(PRV_S, CODE).run(1);
        assertEquals(0x1122_3344_5566_7788L, h.x(3));
        // no W
        t = paged(32, R | X);
        t.map(DATA_VA, DATA_PA, V | R);
        assertFault(t, PRV_S, sw(0, 1, 0), 0, Cause.STORE_PAGE_FAULT, DATA_VA);
        // AMOs need W too
        t = paged(64, R | X);
        t.map(DATA_VA, DATA_PA, V | R);
        assertFault(t, PRV_S, amo(0, 3, 3, 1, 2), 0, Cause.STORE_PAGE_FAULT, DATA_VA);
        // no X
        t = paged(64, R);
        assertFault(t, PRV_S, 0, 0, Cause.INSTRUCTION_PAGE_FAULT, CODE);
        // W without R is reserved
        t = paged(64, R | X);
        t.map(DATA_VA, DATA_PA, V | W);
        assertFault(t, PRV_S, sd(0, 1, 0), 0, Cause.STORE_PAGE_FAULT, DATA_VA);
        // invalid
        t = paged(32, R | X);
        t.map(DATA_VA, DATA_PA, R | W);
        assertFault(t, PRV_S, lw(3, 1, 0), 0, Cause.LOAD_PAGE_FAULT, DATA_VA);
        // RV64 reserved high PTE bits
        t = paged(64, R | X);
        t.h.bus.store(t.pteAddr(DATA_VA, 0), 8, 1L << 61 | (DATA_PA >>> 12) << 10 | V | R);
        assertFault(t, PRV_S, ld(3, 1, 0), 0, Cause.LOAD_PAGE_FAULT, DATA_VA);
    }

    @Test
    void userBitRules() {
        // U-mode needs U pages
        Tables t = paged(64, R | X | U);
        assertFault(t, PRV_U, ld(3, 1, 0), 0, Cause.LOAD_PAGE_FAULT, DATA_VA);
        t = paged(64, R | X | U);
        t.map(DATA_VA, DATA_PA, V | R | U);
        Hart h = t.h.reg(1, DATA_VA).code(CODE, ld(3, 1, 0)).enter(PRV_U, CODE).run(1);
        assertEquals(0x1122_3344_5566_7788L, h.x(3));
        // S-mode on a U page needs SUM for data and can never execute it
        t = paged(64, R | X);
        t.map(DATA_VA, DATA_PA, V | R | U);
        assertFault(t, PRV_S, ld(3, 1, 0), 0, Cause.LOAD_PAGE_FAULT, DATA_VA);
        t = paged(64, R | X);
        t.map(DATA_VA, DATA_PA, V | R | U);
        h = t.h.reg(1, DATA_VA).csr(MSTATUS, SUM).code(CODE, ld(3, 1, 0)).enter(PRV_S, CODE).run(1);
        assertEquals(0x1122_3344_5566_7788L, h.x(3));
        t = paged(64, R | X | U);
        assertFault(t, PRV_S, 0, SUM, Cause.INSTRUCTION_PAGE_FAULT, CODE);
    }

    @Test
    void nonCanonicalSv39AddressFaults() {
        Tables t = paged(64, R | X);
        t.h.reg(1, 0x40_0000_0000L); // bit 38 set but bits 63..39 clear
        Hart h = t.h.code(CODE, ld(3, 1, 0)).enter(PRV_S, CODE).run(1);
        assertEquals(Cause.LOAD_PAGE_FAULT, h.csr(MCAUSE));
        assertEquals(0x40_0000_0000L, h.csr(MTVAL));
    }

    @Test
    void walkThatLeavesMemoryIsAnAccessFault() {
        Tables t = paged(64, R | X);
        t.h.bus.store(t.pteAddr(DATA_VA, 1), 8, (0x1000L >>> 12) << 10 | V); // next level outside RAM
        assertFault(t, PRV_S, ld(3, 1, 0), 0, Cause.LOAD_ACCESS_FAULT, DATA_VA);
    }

    @Test
    void pageFaultCanBeDelegated() {
        Tables t = paged(32, R | X);
        t.map(DATA_VA, DATA_PA, 0);
        Hart h = t.h.reg(1, DATA_VA).csr(MEDELEG, 1L << Cause.STORE_PAGE_FAULT).code(CODE, sw(0, 1, 0)).enter(PRV_S, CODE).run(1);
        assertEquals(PRV_S, h.cpu.privilege());
        assertEquals(Cause.STORE_PAGE_FAULT, h.csr(SCAUSE));
        assertEquals(DATA_VA, h.csr(STVAL));
        assertEquals(RAM + 0x800, h.cpu.pc());
    }

    @Test
    void tlbCachesUntilSfenceVma() {
        Tables t = paged(64, R | X);
        Hart h = t.h.reg(1, DATA_VA).code(CODE, ld(3, 1, 0), ld(4, 1, 0), ld(5, 1, 0), sfenceVma(1, 0), ld(6, 1, 0)).enter(PRV_S, CODE);
        h.bus.store(DATA_PA + 0x1000, 8, 42);
        h.run(1);
        long misses = h.cpu.tlbMisses();
        t.map(DATA_VA, DATA_PA + 0x1000, V | R | W | A); // remap without telling the TLB
        h.run(2);
        assertEquals(0x1122_3344_5566_7788L, h.x(4)); // stale but architecturally allowed
        assertEquals(misses, h.cpu.tlbMisses());
        assertTrue(h.cpu.tlbHits() >= 2);
        h.run(2);
        assertEquals(42, h.x(6));
        assertEquals(misses + 1, h.cpu.tlbMisses());
        assertEquals(RiscvCpu.DEFAULT_TLB_ENTRIES, h.cpu.tlbEntries());
    }

    @Test
    void sfenceWithAddressDropsWholeSuperpage() {
        Tables t = paged(64, R | X);
        t.map(0x4000_0000L, RAM, V | R, 1);
        Hart h = t.h.reg(1, 0x4000_0000L + 0x4_0000).reg(2, 0x4000_0000L).code(CODE, ld(3, 1, 0), sfenceVma(2, 0), ld(4, 1, 0))
                .enter(PRV_S, CODE);
        h.run(1);
        t.map(0x4000_0000L, RAM, R, 1); // revoke (V=0)
        h.run(2);
        assertEquals(Cause.LOAD_PAGE_FAULT, h.csr(MCAUSE)); // the cached 4 KiB piece at +0x40000 was flushed too
    }

    @Test
    void satpWriteFlushesTlb() {
        Tables t = paged(64, R | X);
        Hart h = t.h.reg(1, DATA_VA).code(CODE, ld(3, 1, 0)).enter(PRV_S, CODE).run(1);
        assertTrue(h.cpu.tlbMisses() > 0);
        long misses = h.cpu.tlbMisses();
        h.csr(SATP, t.satp());
        h.cpu.setPc(CODE);
        h.run(1);
        assertEquals(misses + 2, h.cpu.tlbMisses()); // code and data walked again
    }

    @Test
    void tlbSizeMustBePowerOfTwo() {
        assertThrows(IllegalArgumentException.class, () -> new RiscvCpu(64, new Hart(64).bus, 3));
        assertEquals(8, new RiscvCpu(64, new Hart(64).bus, 8).tlbEntries());
    }
}
