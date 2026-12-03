#!/usr/bin/env python3
"""Generate golden RISC-V fixtures for Silicon's differential test (GoldenTest.java).

Builds seeded random straight-line RV32IM / RV64IM programs (register-register, immediate and
load/store instructions, encoded directly here), runs each in the Unicorn engine, and writes the
initial state plus the final registers (and a SHA-256 of the data region) as JSON.

Usage (Unicorn is only needed to regenerate; keep the venv outside the repository):
    python3 -m venv "$TMPDIR/uc" && "$TMPDIR/uc/bin/pip" install unicorn==2.1.4
    "$TMPDIR/uc/bin/python" tools/riscv-diff/gen_golden.py silicon-core/src/test/resources/riscv/golden
"""
import argparse
import hashlib
import json
import os
import random

import unicorn
from unicorn import Uc, UC_ARCH_RISCV, UC_MODE_RISCV32, UC_MODE_RISCV64
from unicorn.riscv_const import UC_RISCV_REG_X0, UC_RISCV_REG_PC

CODE_BASE = 0x8000_0000
DATA_BASE = 0x8001_0000
DATA_SIZE = 0x400        # data window touched by load/store programs
BASE_REG = 31            # holds DATA_PTR in load/store programs and is never written
DATA_PTR = DATA_BASE + DATA_SIZE // 2


# ---- encoders ----

def r_type(f7, rs2, rs1, f3, rd, op):
    return (f7 << 25) | (rs2 << 20) | (rs1 << 15) | (f3 << 12) | (rd << 7) | op


def i_type(imm, rs1, f3, rd, op):
    return ((imm & 0xFFF) << 20) | (rs1 << 15) | (f3 << 12) | (rd << 7) | op


def s_type(imm, rs2, rs1, f3):
    return (((imm >> 5) & 0x7F) << 25) | (rs2 << 20) | (rs1 << 15) | (f3 << 12) | ((imm & 31) << 7) | 0x23


def u_type(imm20, rd, op):
    return ((imm20 & 0xFFFFF) << 12) | (rd << 7) | op


# (funct7, funct3) for OP / OP-32
OP_RR = {
    "add": (0, 0), "sub": (0x20, 0), "sll": (0, 1), "slt": (0, 2), "sltu": (0, 3), "xor": (0, 4),
    "srl": (0, 5), "sra": (0x20, 5), "or": (0, 6), "and": (0, 7),
    "mul": (1, 0), "mulh": (1, 1), "mulhsu": (1, 2), "mulhu": (1, 3),
    "div": (1, 4), "divu": (1, 5), "rem": (1, 6), "remu": (1, 7),
}
OP_RR_W = {
    "addw": (0, 0), "subw": (0x20, 0), "sllw": (0, 1), "srlw": (0, 5), "sraw": (0x20, 5),
    "mulw": (1, 0), "divw": (1, 4), "divuw": (1, 5), "remw": (1, 6), "remuw": (1, 7),
}
OP_IMM = {"addi": 0, "slti": 2, "sltiu": 3, "xori": 4, "ori": 6, "andi": 7}
LOADS32 = {"lb": (0, 1), "lh": (1, 2), "lw": (2, 4), "lbu": (4, 1), "lhu": (5, 2)}
LOADS64 = {"ld": (3, 8), "lwu": (6, 4)}
STORES32 = {"sb": (0, 1), "sh": (1, 2), "sw": (2, 4)}
STORES64 = {"sd": (3, 8)}

INTERESTING = [0, 1, 2, 0x7F, 0x80, 0xFF, 0x7FFF, 0x8000, 0x7FFF_FFFF, 0x8000_0000, 0xFFFF_FFFF,
               0x1_0000_0000, 0x7FFF_FFFF_FFFF_FFFF, 0x8000_0000_0000_0000, 0xFFFF_FFFF_FFFF_FFFF]


class Gen:
    def __init__(self, xlen, rnd):
        self.xlen = xlen
        self.mask = (1 << xlen) - 1
        self.rnd = rnd

    def value(self):
        if self.rnd.random() < 0.4:
            v = self.rnd.choice(INTERESTING)
            if self.rnd.random() < 0.5:
                v = -v
        else:
            v = self.rnd.getrandbits(self.xlen)
        return v & self.mask

    def imm12(self):
        return self.rnd.choice([0, 1, -1, 2047, -2048, self.rnd.randint(-2048, 2047), self.rnd.randint(-16, 16)])

    def reg(self):
        return self.rnd.randint(0, 31)

    def alu(self, rd_max):
        rnd, rd = self.rnd, self.rnd.randint(0, rd_max)
        kinds = ["rr", "imm", "shift", "lui"] + (["rrw", "immw", "shiftw"] if self.xlen == 64 else [])
        kind = rnd.choice(kinds)
        if kind == "rr":
            f7, f3 = OP_RR[rnd.choice(list(OP_RR))]
            return r_type(f7, self.reg(), self.reg(), f3, rd, 0x33)
        if kind == "rrw":
            f7, f3 = OP_RR_W[rnd.choice(list(OP_RR_W))]
            return r_type(f7, self.reg(), self.reg(), f3, rd, 0x3B)
        if kind == "imm":
            return i_type(self.imm12(), self.reg(), OP_IMM[rnd.choice(list(OP_IMM))], rd, 0x13)
        if kind == "immw":
            return i_type(self.imm12(), self.reg(), 0, rd, 0x1B)  # addiw
        if kind == "shift":
            sh = rnd.randint(0, self.xlen - 1)
            f3, hi = rnd.choice([(1, 0), (5, 0), (5, 0x400)])  # slli, srli, srai
            return i_type(hi | sh, self.reg(), f3, rd, 0x13)
        if kind == "shiftw":
            f3, hi = rnd.choice([(1, 0), (5, 0), (5, 0x400)])  # slliw, srliw, sraiw
            return i_type(hi | rnd.randint(0, 31), self.reg(), f3, rd, 0x1B)
        if rnd.random() < 0.5:
            return u_type(rnd.getrandbits(20), rd, 0x37)  # lui
        return u_type(rnd.getrandbits(20), rd, 0x17)      # auipc

    def offset(self, size):
        half = DATA_SIZE // 2
        return self.rnd.randint(-half // size, (half - 1) // size) * size

    def mem(self):
        rnd = self.rnd
        loads = dict(LOADS32, **(LOADS64 if self.xlen == 64 else {}))
        stores = dict(STORES32, **(STORES64 if self.xlen == 64 else {}))
        if rnd.random() < 0.5:
            f3, size = loads[rnd.choice(list(loads))]
            off = self.offset(size)
            return i_type(off, BASE_REG, f3, rnd.randint(0, 30), 0x03)
        f3, size = stores[rnd.choice(list(stores))]
        off = self.offset(size)
        return s_type(off, self.reg(), BASE_REG, f3)


def make_case(xlen, kind, seed, length):
    rnd = random.Random(f"{xlen}-{kind}-{seed}")
    g = Gen(xlen, rnd)
    regs = [0] + [g.value() for _ in range(31)]
    data = bytes(rnd.getrandbits(8) for _ in range(DATA_SIZE)) if kind == "mem" else b""
    if kind == "mem":
        regs[BASE_REG] = DATA_PTR
        code = [g.mem() if rnd.random() < 0.5 else g.alu(30) for _ in range(length)]
    else:
        code = [g.alu(31) for _ in range(length)]

    uc = Uc(UC_ARCH_RISCV, UC_MODE_RISCV32 if xlen == 32 else UC_MODE_RISCV64)
    uc.mem_map(CODE_BASE, 0x1_0000)
    uc.mem_map(DATA_BASE, 0x1000)
    uc.mem_write(CODE_BASE, b"".join(w.to_bytes(4, "little") for w in code))
    if data:
        uc.mem_write(DATA_BASE, data)
    for i in range(1, 32):
        uc.reg_write(UC_RISCV_REG_X0 + i, regs[i])
    end = CODE_BASE + 4 * len(code)
    uc.emu_start(CODE_BASE, end)
    final = [uc.reg_read(UC_RISCV_REG_X0 + i) & g.mask for i in range(32)]
    if uc.reg_read(UC_RISCV_REG_PC) != end:
        raise RuntimeError(f"program did not run to completion: {kind} xlen={xlen} seed={seed}")

    width = xlen // 4
    case = {
        "seed": seed,
        "code": code,
        "initRegs": [f"0x{v:0{width}x}" for v in regs],
        "finalRegs": [f"0x{v:0{width}x}" for v in final],
    }
    if kind == "mem":
        case["dataInit"] = data.hex()
        case["dataSha256"] = hashlib.sha256(bytes(uc.mem_read(DATA_BASE, DATA_SIZE))).hexdigest()
    return case


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("outdir")
    ap.add_argument("--cases", type=int, default=16)
    ap.add_argument("--length", type=int, default=200)
    args = ap.parse_args()
    os.makedirs(args.outdir, exist_ok=True)
    for xlen in (32, 64):
        for kind in ("alu", "mem"):
            doc = {
                "reference": f"unicorn {unicorn.__version__}",
                "generator": "tools/riscv-diff/gen_golden.py",
                "xlen": xlen,
                "kind": kind,
                "codeBase": f"0x{CODE_BASE:x}",
                "dataBase": f"0x{DATA_BASE:x}",
                "dataSize": DATA_SIZE,
                "cases": [make_case(xlen, kind, seed, args.length) for seed in range(args.cases)],
            }
            path = os.path.join(args.outdir, f"rv{xlen}im_{kind}.json")
            with open(path, "w") as f:
                json.dump(doc, f, separators=(",", ":"))
                f.write("\n")
            print(f"wrote {path}")


if __name__ == "__main__":
    main()
