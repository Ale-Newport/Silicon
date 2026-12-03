package io.github.alenewport.silicon.cpu.riscv;

/** CSR addresses and status/interrupt bit masks implemented by {@link RiscvCpu}. */
public final class Csr {
    private Csr() { }

    // Unprivileged counters (read-only; the *H halves exist on RV32 only).
    public static final int CYCLE = 0xC00, TIME = 0xC01, INSTRET = 0xC02;
    public static final int CYCLEH = 0xC80, TIMEH = 0xC81, INSTRETH = 0xC82;

    // Supervisor.
    public static final int SSTATUS = 0x100, SIE = 0x104, STVEC = 0x105, SCOUNTEREN = 0x106, SENVCFG = 0x10A;
    public static final int SSCRATCH = 0x140, SEPC = 0x141, SCAUSE = 0x142, STVAL = 0x143, SIP = 0x144, SATP = 0x180;

    // Machine.
    public static final int MVENDORID = 0xF11, MARCHID = 0xF12, MIMPID = 0xF13, MHARTID = 0xF14, MCONFIGPTR = 0xF15;
    public static final int MSTATUS = 0x300, MISA = 0x301, MEDELEG = 0x302, MIDELEG = 0x303, MIE = 0x304, MTVEC = 0x305;
    public static final int MCOUNTEREN = 0x306, MENVCFG = 0x30A, MSTATUSH = 0x310, MENVCFGH = 0x31A, MCOUNTINHIBIT = 0x320;
    public static final int MSCRATCH = 0x340, MEPC = 0x341, MCAUSE = 0x342, MTVAL = 0x343, MIP = 0x344;
    public static final int PMPCFG0 = 0x3A0, PMPADDR0 = 0x3B0;
    public static final int MCYCLE = 0xB00, MINSTRET = 0xB02, MCYCLEH = 0xB80, MINSTRETH = 0xB82;

    // mstatus fields.
    public static final long SIE_BIT = 1L << 1, MIE_BIT = 1L << 3, SPIE = 1L << 5, MPIE = 1L << 7, SPP = 1L << 8;
    public static final int MPP_SHIFT = 11;
    public static final long MPP = 3L << MPP_SHIFT, MPRV = 1L << 17, SUM = 1L << 18, MXR = 1L << 19;
    public static final long TVM = 1L << 20, TW = 1L << 21, TSR = 1L << 22;
    public static final long UXL = 3L << 32, SXL = 3L << 34;

    // mip/mie bits (also the interrupt cause numbers as bit indices).
    public static final long SSIP = 1L << 1, MSIP = 1L << 3, STIP = 1L << 5, MTIP = 1L << 7, SEIP = 1L << 9, MEIP = 1L << 11;

    /** Privilege levels as encoded in mstatus.MPP. */
    public static final int PRV_U = 0, PRV_S = 1, PRV_M = 3;
}
