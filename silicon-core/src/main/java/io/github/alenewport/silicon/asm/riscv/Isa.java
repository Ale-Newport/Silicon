package io.github.alenewport.silicon.asm.riscv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * RISC-V instruction table (RV32I/RV64I, M, A, Zicsr, Zifencei and the privileged instructions),
 * register and CSR names, and immediate field helpers shared by the assembler, disassembler and
 * linker. Encodings follow the RISC-V Unprivileged and Privileged ISA specifications.
 */
public final class Isa {
    private Isa() { }

    /** Operand syntax and field layout. */
    public enum Fmt {
        /** rd, rs1, rs2 */ R,
        /** rd, rs1, imm12 */ I,
        /** rd, rs1, shamt (5 bits on RV32, 6 on RV64) */ SHIFT,
        /** rd, rs1, shamt5 (RV64 word shifts) */ SHIFTW,
        /** rd, imm(rs1) */ LOAD,
        /** rs2, imm(rs1) */ STORE,
        /** rs1, rs2, target */ BRANCH,
        /** rd, imm20 */ U,
        /** rd, target */ JAL,
        /** rd, imm(rs1) */ JALR,
        /** rd, rs2, (rs1) with .aq/.rl */ AMO,
        /** rd, (rs1) with .aq/.rl */ LR,
        /** rd, csr, rs1 */ CSR,
        /** rd, csr, uimm5 */ CSRI,
        /** pred, succ */ FENCE,
        /** no operands, exact encoding */ NONE,
        /** rs1, rs2 */ SFENCE
    }

    public record Op(String name, Fmt fmt, int match, int mask, boolean rv64Only) { }

    static final List<Op> OPS = new ArrayList<>();
    static final Map<String, Op> BY_NAME = new HashMap<>();

    private static void add(String name, Fmt fmt, int match, boolean rv64) {
        int mask = switch (fmt) {
            case R, SHIFTW -> 0xFE00707F;
            case SHIFT -> 0xFC00707F;
            case I, LOAD, STORE, BRANCH, JALR, CSR, CSRI, FENCE -> 0x707F;
            case U, JAL -> 0x7F;
            case AMO -> 0xF800707F;
            case LR -> 0xF9F0707F;
            case NONE -> 0xFFFFFFFF;
            case SFENCE -> 0xFE007FFF;
        };
        Op op = new Op(name, fmt, match, mask, rv64);
        // Exact encodings first so that, e.g., fence.tso wins over the generic fence when decoding.
        if (fmt == Fmt.NONE) OPS.addFirst(op); else OPS.add(op);
        BY_NAME.put(name, op);
    }

    private static void op(String name, Fmt fmt, int opcode, int f3, int f7, boolean rv64) {
        add(name, fmt, opcode | f3 << 12 | f7 << 25, rv64);
    }

    private static void amo(String name, int funct5, boolean rv64) {
        add(name, name.startsWith("lr.") ? Fmt.LR : Fmt.AMO, 0x2F | (rv64 ? 3 : 2) << 12 | funct5 << 27, rv64);
    }

    static {
        add("lui", Fmt.U, 0x37, false);
        add("auipc", Fmt.U, 0x17, false);
        add("jal", Fmt.JAL, 0x6F, false);
        op("jalr", Fmt.JALR, 0x67, 0, 0, false);
        String[] branches = {"beq", "bne", null, null, "blt", "bge", "bltu", "bgeu"};
        for (int f3 = 0; f3 < 8; f3++) if (branches[f3] != null) op(branches[f3], Fmt.BRANCH, 0x63, f3, 0, false);
        String[] loads = {"lb", "lh", "lw", "ld", "lbu", "lhu", "lwu"};
        for (int f3 = 0; f3 < loads.length; f3++) op(loads[f3], Fmt.LOAD, 0x03, f3, 0, f3 == 3 || f3 == 6);
        String[] stores = {"sb", "sh", "sw", "sd"};
        for (int f3 = 0; f3 < stores.length; f3++) op(stores[f3], Fmt.STORE, 0x23, f3, 0, f3 == 3);
        String[] imm = {"addi", null, "slti", "sltiu", "xori", null, "ori", "andi"};
        for (int f3 = 0; f3 < 8; f3++) if (imm[f3] != null) op(imm[f3], Fmt.I, 0x13, f3, 0, false);
        op("slli", Fmt.SHIFT, 0x13, 1, 0, false);
        op("srli", Fmt.SHIFT, 0x13, 5, 0, false);
        op("srai", Fmt.SHIFT, 0x13, 5, 0x20, false);
        String[] alu = {"add", "sll", "slt", "sltu", "xor", "srl", "or", "and"};
        for (int f3 = 0; f3 < 8; f3++) op(alu[f3], Fmt.R, 0x33, f3, 0, false);
        op("sub", Fmt.R, 0x33, 0, 0x20, false);
        op("sra", Fmt.R, 0x33, 5, 0x20, false);
        op("fence", Fmt.FENCE, 0x0F, 0, 0, false);
        add("fence.tso", Fmt.NONE, 0x8330000F, false);
        add("fence.i", Fmt.NONE, 0x0000100F, false);
        add("ecall", Fmt.NONE, 0x00000073, false);
        add("ebreak", Fmt.NONE, 0x00100073, false);
        // RV64I word operations
        op("addiw", Fmt.I, 0x1B, 0, 0, true);
        op("slliw", Fmt.SHIFTW, 0x1B, 1, 0, true);
        op("srliw", Fmt.SHIFTW, 0x1B, 5, 0, true);
        op("sraiw", Fmt.SHIFTW, 0x1B, 5, 0x20, true);
        op("addw", Fmt.R, 0x3B, 0, 0, true);
        op("subw", Fmt.R, 0x3B, 0, 0x20, true);
        op("sllw", Fmt.R, 0x3B, 1, 0, true);
        op("srlw", Fmt.R, 0x3B, 5, 0, true);
        op("sraw", Fmt.R, 0x3B, 5, 0x20, true);
        // M
        String[] m = {"mul", "mulh", "mulhsu", "mulhu", "div", "divu", "rem", "remu"};
        for (int f3 = 0; f3 < 8; f3++) op(m[f3], Fmt.R, 0x33, f3, 1, false);
        String[] mw = {"mulw", null, null, null, "divw", "divuw", "remw", "remuw"};
        for (int f3 = 0; f3 < 8; f3++) if (mw[f3] != null) op(mw[f3], Fmt.R, 0x3B, f3, 1, true);
        // A
        String[] amos = {"lr", "sc", "amoswap", "amoadd", "amoxor", "amoand", "amoor", "amomin", "amomax", "amominu", "amomaxu"};
        int[] funct5 = {0x02, 0x03, 0x01, 0x00, 0x04, 0x0C, 0x08, 0x10, 0x14, 0x18, 0x1C};
        for (int i = 0; i < amos.length; i++) {
            amo(amos[i] + ".w", funct5[i], false);
            amo(amos[i] + ".d", funct5[i], true);
        }
        // Zicsr
        String[] csr = {null, "csrrw", "csrrs", "csrrc", null, "csrrwi", "csrrsi", "csrrci"};
        for (int f3 = 1; f3 < 8; f3++) if (csr[f3] != null) op(csr[f3], f3 < 4 ? Fmt.CSR : Fmt.CSRI, 0x73, f3, 0, false);
        // Privileged
        add("mret", Fmt.NONE, 0x30200073, false);
        add("sret", Fmt.NONE, 0x10200073, false);
        add("wfi", Fmt.NONE, 0x10500073, false);
        op("sfence.vma", Fmt.SFENCE, 0x73, 0, 0x09, false);
    }

    /** All instructions, for tests and tools. */
    public static List<Op> ops() { return Collections.unmodifiableList(OPS); }

    public static Op op(String name) { return BY_NAME.get(name); }

    // ---- registers ----

    static final String[] ABI = {"zero", "ra", "sp", "gp", "tp", "t0", "t1", "t2", "s0", "s1", "a0", "a1", "a2", "a3", "a4", "a5",
            "a6", "a7", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9", "s10", "s11", "t3", "t4", "t5", "t6"};
    private static final Map<String, Integer> REGS = new HashMap<>();

    static {
        for (int i = 0; i < 32; i++) {
            REGS.put("x" + i, i);
            REGS.put(ABI[i], i);
        }
        REGS.put("fp", 8);
    }

    /** Register number for an ABI ({@code a0}) or numeric ({@code x10}) name, or -1. */
    public static int register(String name) { return REGS.getOrDefault(name, -1); }

    public static String registerName(int r) { return ABI[r]; }

    // ---- CSRs ----

    private static final Map<String, Integer> CSRS = new LinkedHashMap<>();
    private static final Map<Integer, String> CSR_NAMES = new HashMap<>();

    private static void csr(String name, int number) {
        CSRS.put(name, number);
        CSR_NAMES.putIfAbsent(number, name);
    }

    static {
        csr("fflags", 0x001); csr("frm", 0x002); csr("fcsr", 0x003);
        csr("cycle", 0xC00); csr("time", 0xC01); csr("instret", 0xC02);
        csr("cycleh", 0xC80); csr("timeh", 0xC81); csr("instreth", 0xC82);
        for (int i = 3; i < 32; i++) {
            csr("hpmcounter" + i, 0xC00 + i);
            csr("hpmcounter" + i + "h", 0xC80 + i);
        }
        csr("sstatus", 0x100); csr("sie", 0x104); csr("stvec", 0x105); csr("scounteren", 0x106);
        csr("senvcfg", 0x10A); csr("sscratch", 0x140); csr("sepc", 0x141); csr("scause", 0x142);
        csr("stval", 0x143); csr("sip", 0x144); csr("satp", 0x180);
        csr("mvendorid", 0xF11); csr("marchid", 0xF12); csr("mimpid", 0xF13); csr("mhartid", 0xF14);
        csr("mconfigptr", 0xF15);
        csr("mstatus", 0x300); csr("misa", 0x301); csr("medeleg", 0x302); csr("mideleg", 0x303);
        csr("mie", 0x304); csr("mtvec", 0x305); csr("mcounteren", 0x306); csr("menvcfg", 0x30A);
        csr("mstatush", 0x310); csr("menvcfgh", 0x31A); csr("mcountinhibit", 0x320);
        csr("mscratch", 0x340); csr("mepc", 0x341); csr("mcause", 0x342); csr("mtval", 0x343);
        csr("mip", 0x344); csr("mtinst", 0x34A); csr("mtval2", 0x34B);
        for (int i = 0; i < 16; i++) csr("pmpcfg" + i, 0x3A0 + i);
        for (int i = 0; i < 64; i++) csr("pmpaddr" + i, 0x3B0 + i);
        csr("mseccfg", 0x747); csr("mseccfgh", 0x757);
        csr("mnscratch", 0x740); csr("mnepc", 0x741); csr("mncause", 0x742); csr("mnstatus", 0x744);
        csr("mcycle", 0xB00); csr("minstret", 0xB02); csr("mcycleh", 0xB80); csr("minstreth", 0xB82);
        for (int i = 3; i < 32; i++) {
            csr("mhpmcounter" + i, 0xB00 + i);
            csr("mhpmcounter" + i + "h", 0xB80 + i);
            csr("mhpmevent" + i, 0x320 + i);
        }
        csr("tselect", 0x7A0); csr("tdata1", 0x7A1); csr("tdata2", 0x7A2); csr("tdata3", 0x7A3);
        csr("mcontext", 0x7A8);
        csr("dcsr", 0x7B0); csr("dpc", 0x7B1); csr("dscratch0", 0x7B2); csr("dscratch1", 0x7B3);
    }

    /** CSR number for a standard name, or -1. */
    public static int csr(String name) { return CSRS.getOrDefault(name, -1); }

    /** Standard name of a CSR number, or null. */
    public static String csrName(int number) { return CSR_NAMES.get(number); }

    // ---- fields ----

    static int rd(int w) { return w >>> 7 & 31; }
    static int rs1(int w) { return w >>> 15 & 31; }
    static int rs2(int w) { return w >>> 20 & 31; }

    public static int immI(int w) { return w >> 20; }
    public static int immS(int w) { return w >> 25 << 5 | w >>> 7 & 0x1F; }
    public static int immB(int w) { return w >> 31 << 12 | (w >>> 7 & 1) << 11 | (w >>> 25 & 0x3F) << 5 | (w >>> 8 & 0xF) << 1; }
    public static int immU(int w) { return w >>> 12; }
    public static int immJ(int w) { return w >> 31 << 20 | (w >>> 12 & 0xFF) << 12 | (w >>> 20 & 1) << 11 | (w >>> 21 & 0x3FF) << 1; }

    public static int withImmI(int w, int imm) { return w & 0x000FFFFF | (imm & 0xFFF) << 20; }
    public static int withImmS(int w, int imm) { return w & 0x01FFF07F | (imm >> 5 & 0x7F) << 25 | (imm & 0x1F) << 7; }
    public static int withImmB(int w, int imm) {
        return w & 0x01FFF07F | (imm >> 12 & 1) << 31 | (imm >> 5 & 0x3F) << 25 | (imm >> 1 & 0xF) << 8 | (imm >> 11 & 1) << 7;
    }
    public static int withImmU(int w, int imm20) { return w & 0xFFF | imm20 << 12; }
    public static int withImmJ(int w, int imm) {
        return w & 0xFFF | (imm >> 20 & 1) << 31 | (imm >> 1 & 0x3FF) << 21 | (imm >> 11 & 1) << 20 | (imm >> 12 & 0xFF) << 12;
    }

    /** Upper 20 bits for an auipc/lui + 12-bit signed pair that adds up to {@code v}. */
    public static int hi20(long v) { return (int) ((v + 0x800) >> 12) & 0xFFFFF; }

    /** Sign-extended low 12 bits complementing {@link #hi20}. */
    public static int lo12(long v) { return (int) (v << 52 >> 52); }

    static boolean fitsSigned(long v, int bits) { return v >= -(1L << bits - 1) && v < 1L << bits - 1; }
}
