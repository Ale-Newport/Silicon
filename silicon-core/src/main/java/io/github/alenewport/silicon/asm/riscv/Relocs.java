package io.github.alenewport.silicon.asm.riscv;

/** RISC-V ELF relocation type numbers (RISC-V ELF psABI). */
public final class Relocs {
    private Relocs() { }

    public static final int NONE = 0, R32 = 1, R64 = 2, RELATIVE = 3, COPY = 4, JUMP_SLOT = 5,
            BRANCH = 16, JAL = 17, CALL = 18, CALL_PLT = 19, GOT_HI20 = 20, TLS_GOT_HI20 = 21, TLS_GD_HI20 = 22,
            PCREL_HI20 = 23, PCREL_LO12_I = 24, PCREL_LO12_S = 25, HI20 = 26, LO12_I = 27, LO12_S = 28,
            TPREL_HI20 = 29, TPREL_LO12_I = 30, TPREL_LO12_S = 31, TPREL_ADD = 32,
            ADD8 = 33, ADD16 = 34, ADD32 = 35, ADD64 = 36, SUB8 = 37, SUB16 = 38, SUB32 = 39, SUB64 = 40,
            GOT32_PCREL = 41, ALIGN = 43, RVC_BRANCH = 44, RVC_JUMP = 45, RELAX = 51, SUB6 = 52, SET6 = 53,
            SET8 = 54, SET16 = 55, SET32 = 56, R32_PCREL = 57, IRELATIVE = 58, PLT32 = 59,
            SET_ULEB128 = 60, SUB_ULEB128 = 61;

    /** Name such as {@code R_RISCV_CALL_PLT}, or {@code R_RISCV_<n>} when unknown. */
    public static String name(int type) {
        String n = switch (type) {
            case NONE -> "NONE"; case R32 -> "32"; case R64 -> "64"; case RELATIVE -> "RELATIVE"; case COPY -> "COPY";
            case JUMP_SLOT -> "JUMP_SLOT"; case 6 -> "TLS_DTPMOD32"; case 7 -> "TLS_DTPMOD64"; case 8 -> "TLS_DTPREL32";
            case 9 -> "TLS_DTPREL64"; case 10 -> "TLS_TPREL32"; case 11 -> "TLS_TPREL64"; case 12 -> "TLSDESC";
            case BRANCH -> "BRANCH"; case JAL -> "JAL"; case CALL -> "CALL"; case CALL_PLT -> "CALL_PLT";
            case GOT_HI20 -> "GOT_HI20"; case TLS_GOT_HI20 -> "TLS_GOT_HI20"; case TLS_GD_HI20 -> "TLS_GD_HI20";
            case PCREL_HI20 -> "PCREL_HI20"; case PCREL_LO12_I -> "PCREL_LO12_I"; case PCREL_LO12_S -> "PCREL_LO12_S";
            case HI20 -> "HI20"; case LO12_I -> "LO12_I"; case LO12_S -> "LO12_S"; case TPREL_HI20 -> "TPREL_HI20";
            case TPREL_LO12_I -> "TPREL_LO12_I"; case TPREL_LO12_S -> "TPREL_LO12_S"; case TPREL_ADD -> "TPREL_ADD";
            case ADD8 -> "ADD8"; case ADD16 -> "ADD16"; case ADD32 -> "ADD32"; case ADD64 -> "ADD64";
            case SUB8 -> "SUB8"; case SUB16 -> "SUB16"; case SUB32 -> "SUB32"; case SUB64 -> "SUB64";
            case GOT32_PCREL -> "GOT32_PCREL"; case ALIGN -> "ALIGN"; case RVC_BRANCH -> "RVC_BRANCH";
            case RVC_JUMP -> "RVC_JUMP"; case RELAX -> "RELAX"; case SUB6 -> "SUB6"; case SET6 -> "SET6";
            case SET8 -> "SET8"; case SET16 -> "SET16"; case SET32 -> "SET32"; case R32_PCREL -> "32_PCREL";
            case IRELATIVE -> "IRELATIVE"; case PLT32 -> "PLT32"; case SET_ULEB128 -> "SET_ULEB128";
            case SUB_ULEB128 -> "SUB_ULEB128";
            default -> Integer.toString(type);
        };
        return "R_RISCV_" + n;
    }
}
