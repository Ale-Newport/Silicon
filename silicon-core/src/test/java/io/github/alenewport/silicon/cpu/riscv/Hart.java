package io.github.alenewport.silicon.cpu.riscv;

import io.github.alenewport.silicon.mem.Bus;
import io.github.alenewport.silicon.mem.Ram;

/** Test fixture: a bare hart with 1 MiB of RAM at 0x8000_0000 and nothing else on the bus. */
final class Hart {
    static final long RAM = 0x8000_0000L;
    final Bus bus = new Bus();
    final Ram ram = new Ram("ram", 1 << 20);
    final RiscvCpu cpu;

    Hart(int xlen) {
        bus.map(RAM, ram);
        cpu = new RiscvCpu(xlen, bus);
        cpu.reset(RAM);
    }

    /** Writes instructions at {@code addr}. */
    Hart code(long addr, int... insts) {
        for (int k = 0; k < insts.length; k++) bus.store(addr + 4L * k, 4, insts[k]);
        return this;
    }

    /** Writes instructions at the reset pc. */
    Hart code(int... insts) { return code(RAM, insts); }

    Hart reg(int i, long v) {
        cpu.setReg(i, v);
        return this;
    }

    Hart run(int steps) {
        for (int k = 0; k < steps; k++) cpu.step();
        return this;
    }

    long x(int i) { return cpu.reg(i); }

    long csr(int addr) { return cpu.readCsr(addr); }

    Hart csr(int addr, long v) {
        cpu.writeCsr(addr, v);
        return this;
    }

    /** Drops from M-mode to {@code priv} at {@code target} by executing an MRET placed high in RAM. */
    Hart enter(int priv, long target) {
        long trampoline = RAM + 0xF_F000;
        code(trampoline, Asm.MRET);
        csr(Csr.MSTATUS, (csr(Csr.MSTATUS) & ~Csr.MPP) | (long) priv << Csr.MPP_SHIFT);
        csr(Csr.MEPC, target);
        cpu.setPc(trampoline);
        cpu.step();
        if (cpu.privilege() != priv || cpu.pc() != target) throw new IllegalStateException("mret did not enter mode " + priv);
        return this;
    }

    /** Runs a single instruction with the given operands in x1 and x2, result in x3. */
    static long exec(int xlen, int inst, long a, long b) {
        return new Hart(xlen).code(inst).reg(1, a).reg(2, b).run(1).x(3);
    }

    /** Value as RV32 shows it (zero-extended 32-bit). */
    static long u32(long v) { return v & 0xFFFF_FFFFL; }
}
