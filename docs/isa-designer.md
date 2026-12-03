# ISA designer, toolchain and bundled CPUs

Package `io.github.alenewport.silicon.isa` turns a declarative instruction-set description into a
working toolchain: a validator, an assembler, a disassembler and a simulator (`IsaCpu`, an
implementation of `machine.Cpu`). Three ISAs ship as resources under
`silicon-core/src/main/resources/silicon/isa/`, and `isa.circuit` builds one of them, Nibble-4,
as a real gate-level circuit that is checked instruction by instruction against the schema model.

```java
IsaSpec spec = IsaLoader.bundled("byte8");                  // or IsaLoader.load(jsonText)
Program prog = Assembler.assembleOrThrow(spec, sourceText);  // or Assembler.assemble(...) for diagnostics
IsaCpu cpu = new IsaCpu(spec);
cpu.load(prog);
cpu.reset(prog.entry());
IsaCpu.Stop why = cpu.run(1_000_000);                        // HALTED, FAULT or LIMIT
long r0 = cpu.register("r0");
List<Disassembler.Line> listing = new Disassembler(spec).disassemble(cpu.memory(), 0, 64);
```

## 1. Schema reference

A schema is one JSON object. Parsing is strict: unknown keys, wrong types, out-of-range numbers
and every inconsistency below are reported. `IsaLoader.parse(text)` never throws and returns
`Result(spec, diagnostics)`; `spec` is null when any error exists. `IsaLoader.load(text)` throws
`IsaException` carrying the full list. Every `Diagnostic` has a 1-based line and column in the
JSON text; errors inside semantics strings point at the exact character inside the string.

### Top level

| Key | Type | Required | Meaning |
|---|---|---|---|
| `name` | string | yes | Display name. |
| `id` | string | yes | Lower-case identifier (`[a-z][a-z0-9_-]*`), returned by `Cpu.isa()`. |
| `description` | string | no | Free text. |
| `wordSize` | 4, 8, 16, 32 or 64 | yes | Natural word size; `Cpu.xlen()`; width of `.word` data. |
| `dataWidth` | 1..64 | no (= wordSize) | Informational data-path width. |
| `addressWidth` | 1..64 | yes | Width of addresses; PC and SP must have this width. |
| `endianness` | `"little"` / `"big"` | no (little) | Order of cells in multi-cell instructions, `.word` data and `M2`/`M4`/`M8`. |
| `memory` | object | yes | `{ "cells": 1..1048576, "cellBits": 1..64 }`. Memory is an array of `cells` cells of `cellBits` bits; addresses count cells. `cells` may not exceed 2^addressWidth. |
| `registers` | array | yes | Special registers (below). Exactly one has role `pc`. |
| `registerFile` | object or null | no | General-purpose registers (below). |
| `formats` | array | yes | Instruction formats. |
| `instructions` | array | yes | At least one, at most 4096. |

### Registers

```json
"registers": [
  { "name": "PC", "width": 16, "role": "pc" },
  { "name": "SP", "width": 16, "role": "sp" },
  { "name": "F",  "width": 4,  "role": "flags", "flags": { "C": 0, "Z": 1, "N": 2, "V": 3 } },
  { "name": "A",  "width": 4 }
]
```

* `role` is optional: `pc` (exactly one, width = addressWidth), `sp` (at most one, width =
  addressWidth; required by `push`/`pop`), `flags` (at most one).
* `flags` (only on the flags register) names bits; each flag is a 1-bit name in the semantics.
  Two flags may not share a bit.

```json
"registerFile": { "name": "R", "count": 8, "width": 16, "names": ["r0", "r1", "r2", "r3", "r4", "r5", "r6", "r7"] }
```

`count` is 1..256; `names` is optional (default: lower-case file name + index, e.g. `r0`). Register
names are case-insensitive in assembly.

All names (registers, flags, the register file and its entries, fields) are identifiers and may not
be reserved words of the semantics language: `if else halt let push pop M M2 M4 M8 zext sext carry
borrow vadd vsub slt sle sgt sge sra cat`. Register, flag and file names must be unique; a field may
not share a name with any of them.

### Formats

```json
{ "name": "I", "length": 16, "fields": [
  { "name": "op",  "bits": "15:12", "kind": "opcode" },
  { "name": "rd",  "bits": "11:9",  "kind": "register" },
  { "name": "rs",  "bits": "8:6",   "kind": "register" },
  { "name": "imm", "bits": "5:0",   "kind": "simm" } ] }
```

* `length` (1..64 bits) must be a multiple of `cellBits`; an instruction of this format occupies
  `length / cellBits` consecutive cells. The cells are combined into one instruction word in the
  ISA's endianness (little: the first cell holds the least significant bits) and `bits` ranges
  (`"hi:lo"` or a single bit `"3"`) index that word.
* Fields may not overlap or exceed the length. Bits covered by no field are **reserved and must be
  zero**: they are part of every instruction's fixed pattern.
* Kinds:

| Kind | Assembly operand | Value seen by semantics |
|---|---|---|
| `opcode` | none: every instruction must fix it | the fixed value |
| `register` | a register-file name (`r3`) | the index; encodings with index ≥ count are illegal |
| `uimm` | expression in 0 .. 2^w−1 | unsigned, w bits |
| `simm` | expression in −2^(w−1) .. 2^(w−1)−1 | signed, w bits (sign-extended when widened) |
| `imm` | expression in −2^(w−1) .. 2^w−1 (stored modulo 2^w) | unsigned, w bits |
| `pcrel` | target address expression | absolute target: `next + sext(field) × scale`, addressWidth bits |

`scale` (default 1, only for `pcrel`) multiplies the offset; the assembler rejects targets that are
not a multiple of `scale` away or out of range. Address arithmetic wraps at addressWidth.

### Instructions

```json
{ "mnemonic": "LW", "format": "I", "fixed": { "op": 3 }, "syntax": "rd, imm(rs)",
  "cycles": 2, "semantics": "R[rd] = M2[R[rs] + imm];", "description": "Load word." }
```

| Key | Meaning |
|---|---|
| `mnemonic` | Name used in assembly (case-insensitive). Several instructions may share a mnemonic; that is how addressing modes are expressed. |
| `format` | Format name. |
| `fixed` | Field values that identify the instruction (any field may be fixed, e.g. an unused register field set to 0). Values must fit the field. |
| `syntax` | Operand template. Identifiers that name a format field are placeholders; everything else (`,` `[` `]` `+` `#` `(` `)` keywords) is matched literally. Every non-fixed field must appear exactly once; fixed fields may not appear. Default: no operands. |
| `semantics` | Statements (string, or array of strings joined by newlines) run in one step. |
| `micro` | Instead of `semantics`: array of micro-ops, one string each (see 3). |
| `cycles` | Cost of a `semantics` instruction (1..1000, default 1). Not allowed with `micro`. |
| `description` | Free text. |

Validation also rejects:

* **Ambiguous decode** — two instructions whose fixed bit patterns can both match one bit
  pattern (compared in cell order, so instructions of different lengths are checked too).
* **Unreachable syntax** — two instructions with the same mnemonic and the same operand shape
  (same literals, register placeholders in the same places and expression placeholders in the
  same places); the assembler could never select the second.
* Opcode fields left unfixed, syntax templates with number or string literals, and every
  semantics error (unknown name, width mismatch, non-1-bit condition, bad slice, …).

## 2. Semantics language

Semantics are compiled once, when the schema loads, into a tree of Java closures; the simulator
never re-parses text. Statements run in order.

### Statements

| Form | Meaning |
|---|---|
| `lv = expr;` | Assignment. Fails to compile if `expr` is wider than `lv`; narrower values are zero- or sign-extended by their own signedness. |
| `if (c) stmt` / `if (c) { ... } else if (d) ... else { ... }` | `c` must be 1 bit wide. |
| `let t = expr;` | Temporary with the width and signedness of `expr`; assignable afterwards; scoped to the instruction (shared by all its micro-ops). |
| `halt;` | Stops the CPU after the current instruction (or after the current micro-op). |
| `push(expr);` | `SP = SP − n; Mn[SP] = expr;` with n = cells needed for the value's width. Needs a register with role `sp`. |
| `pop(lv);` | `lv = Mn[SP]; SP = SP + n;`. |

Comments: `// ...` to the end of the line.

Assignable things (`lv`): special registers (`PC`, `SP`, `A`, the flags register), flags (`Z`),
`R[expr]`, register-file entries by name (`r7`), memory `M[addr]`, `M2[addr]`, `M4[addr]`,
`M8[addr]` (1, 2, 4, 8 cells in the ISA's endianness), and temporaries. Instruction fields are
read-only.

### Expressions

Every expression has a width (1..64) and a signedness. Values are kept masked to their width.

| Precedence (low → high) | Operators |
|---|---|
| 1 | `c ? a : b` (c 1 bit; result width = max) |
| 2 | `\|\|` (1-bit operands) |
| 3 | `&&` (1-bit operands) |
| 4 | `== != < <= > >=` (unsigned, 1-bit result, not chainable) |
| 5 | `\|` |
| 6 | `^` |
| 7 | `&` |
| 8 | `<< >>` (logical; result width = left operand; shifting by ≥ width gives 0) |
| 9 | `+ -` |
| 10 | `* / %` (unsigned; `x / 0` = all ones, `x % 0` = x) |
| 11 | unary `-  ~  !` (`!x` is `x == 0`) |
| 12 | postfix slice `x[hi:lo]`, bit `x[i]` (constant bounds; result unsigned) |

Note that bitwise operators bind tighter than comparisons (unlike C): `A & 1 == 0` means
`(A & 1) == 0`.

Binary arithmetic and bitwise results have the width of the wider operand and wrap at it, so carry
must be computed explicitly. Each operand is first extended to that width by its own signedness.
The result is signed only if both operands are.

Literals: decimal, `0x`, `0b`, `0o`, `_` separators. A literal takes its minimal width (`0xF0` is
8 bits, `1` is 1 bit); a negative constant is signed (`-1` is a 1-bit signed value, so `R + -1`
decrements a register of any width). Constant sub-expressions are folded with full 64-bit precision.

Names: instruction fields, special registers, flags, register-file entries, temporaries,
`R[expr]`, `M[addr]` … `M8[addr]`. Inside semantics, `PC` already holds the address of the next
sequential instruction; assigning `PC` branches. Memory addresses must be at most addressWidth
bits; constant addresses are checked against the memory size.

Functions:

| Function | Result |
|---|---|
| `zext(x, w)`, `sext(x, w)` | Zero- / sign-extend to constant width w ≥ width(x). |
| `carry(a, b[, cin])` | Carry out of `a + b + cin` at width max(a, b). |
| `borrow(a, b[, bin])` | Borrow out of `a − b − bin` (1 when a < b + bin, unsigned). |
| `vadd(a, b[, cin])`, `vsub(a, b[, bin])` | Signed overflow of the sum / difference. |
| `slt sle sgt sge (a, b)` | Signed comparisons (1 bit). |
| `sra(x, n)` | Arithmetic shift right at width(x). |
| `cat(hi, lo)` | Concatenation; width = sum (≤ 64). |

Example (Byte-8 `ADD rd, rs`):

```
let a = R[rd]; let b = R[rs]; let r = a + b;
C = carry(a, b); V = vadd(a, b);
R[rd] = r; Z = r == 0; N = r[7];
```

Runtime faults — an address outside memory or a computed register index ≥ count — stop the CPU
with `fault()` set; PC is left on the faulting instruction, registers written earlier in that
instruction keep their values.

## 3. Execution and timing

`IsaCpu.step()` fetches and decodes (a table indexed by the first bits of the instruction filters
candidates when the shortest instruction is ≤ 16 bits), sets `PC` to the next sequential address,
runs the compiled semantics, then notifies `ExecutionListener`s with the instruction address, raw
word, next PC and the last data access (address, bytes, read/write).

Two timing modes, chosen per instruction:

* **Semantics mode** — the instruction costs `cycles` (default 1).
* **Microcode mode** — `micro` lists micro-operations, each one statement list executed in one
  cycle; the instruction costs the number of micro-ops executed (a micro-op that executes `halt`
  ends the sequence). Temporaries persist across the micro-ops of one instruction, like internal
  latches. Byte-8 `CALL` (3 micro-ops) and `RET` (2) use this mode.

`step()` always completes a whole instruction; micro-ops are not individually steppable.
`run(max)` is bounded and returns `HALTED`, `FAULT` or `LIMIT`. `reset(pc)` clears registers,
flags, counters and the halt/fault state but keeps memory. Inspection: `register(name)` /
`setRegister` (special registers, flags, file entries), `registers()`, `memory()` (live cell
array), `readMemory`/`writeMemory`, `instructionAt(addr)`, `cycles()`, `instret()`.
On a desktop JVM the generic CPU runs Word-16 code at roughly 15 million instructions per second.

## 4. Assembler and disassembler

```asm
        .equ N, 8               ; constants (also: NAME = expr)
start:  LD r0, #N - 1           ; label, mnemonic, operands per the syntax templates
        ST [passes], r0
        .org 0x80               ; set the location counter (cells)
table:  .byte 1, 0b101, 'A', "text", -1
        .word 0x1234, end - start, $
        .space 16               ; 16 zero cells
```

* Comments start with `;` or `//`. Labels end with `:`; symbol names are case-sensitive and may
  not be register names. Mnemonics, directives and register names are case-insensitive.
* Numbers: decimal, `0x`, `0b`, `0o`, `'c'` (escapes `\n \t \r \0 \\ \' \"`), `_` separators.
  Expressions: `+ - * / % & | ^ ~ << >>`, parentheses, `$` (address of the current statement),
  labels and `.equ` constants (which may refer forward; cycles are reported).
* `.org` and `.space` need values computable from earlier definitions. `.byte` emits one cell per
  value (strings: one cell per character); `.word` emits `wordSize` bits in
  ⌈wordSize / cellBits⌉ cells, in the ISA's endianness. Values must fit (signed or unsigned).
* Instruction selection: instructions with the mnemonic are tried in schema order; the first whose
  template matches wins. Register placeholders accept only register names, expression placeholders
  accept any expression that is not a register name (longest match first, so `-2(r3)` parses).
* Diagnostics carry line and column; at most 100 are reported. Overlapping output (two statements
  writing one cell) and output past the end of memory are errors.
* `Program` gives the full image, which cells are defined, the symbol table, `entry()` (first
  instruction address), and a source map (`lineAt(address)`, `addressOf(line)`, `sourceMap()`).

`Disassembler` decodes memory into lines whose text re-assembles to identical bits: registers by
name, signed immediates in decimal, other values in decimal below 10 and hex above, pc-relative
operands as absolute hex targets. Undecodable cells become `.byte` lines with `legal() == false`.
A jqwik property checks disassemble-then-assemble round trips for random instructions and random
memory on all three bundled ISAs.

## 5. Bundled ISAs

Examples live in `silicon/isa/examples/` and are run by `BundledProgramsTest`, which checks the
computed results.

| ISA | Examples |
|---|---|
| Nibble-4 | `nibble4-fib.asm` (F(n) for n ≤ 7), `nibble4-mul.asm` (shift-and-add multiply, all 256 operand pairs) |
| Byte-8 | `byte8-sum.asm` (array sum), `byte8-sort.asm` (bubble sort), `byte8-factorial.asm` (n! via a CALLed shift-add multiply) |
| Word-16 | `word16-fib.asm` (25 Fibonacci words), `word16-sort.asm` (signed insertion sort), `word16-factorial.asm` (recursive), `word16-mul.asm` (shift-and-add) |

### Nibble-4

A 4-bit accumulator machine for teaching. 256 byte cells, 8-bit PC, accumulator `A` (4 bits),
flags `C` (bit 0) and `Z` (bit 1). Instructions are one byte — opcode in the high nibble, operand in
the low nibble — except jumps, which add an address byte. Data lives in 16 nibble cells at
0xF0–0xFF (operand `n` addresses cell 0xF0 + n; loads use the low nibble). `Z` follows every write
of `A`; `C` is the carry of ADD/ADDI, the borrow of SUB (1 when A < operand), or the bit shifted
out by SHL/SHR. Reset: all zero.

#### Nibble-4 formats

| Format | Bits | Fields (hi:lo kind) |
|---|---|---|
| N | 8 | `op` 7:4 opcode, `n` 3:0 uimm |
| J | 16 | `op` 7:4 opcode, `addr` 15:8 uimm |

#### Nibble-4 instructions

| Assembly | Format | Fixed fields | Cycles | Semantics |
|---|---|---|---|---|
| `NOP` | N | op=0, n=0 | 1 | `(none)` |
| `LDI n` | N | op=1 | 1 | `A = n; Z = A == 0;` |
| `LD n` | N | op=2 | 1 | `A = M[0xF0 + n][3:0]; Z = A == 0;` |
| `ST n` | N | op=3 | 1 | `M[0xF0 + n] = A;` |
| `ADD n` | N | op=4 | 1 | `let m = M[0xF0 + n][3:0]; C = carry(A, m); A = A + m; Z = A == 0;` |
| `SUB n` | N | op=5 | 1 | `let m = M[0xF0 + n][3:0]; C = borrow(A, m); A = A - m; Z = A == 0;` |
| `AND n` | N | op=6 | 1 | `A = A & M[0xF0 + n][3:0]; Z = A == 0;` |
| `OR n` | N | op=7 | 1 | `A = A \| M[0xF0 + n][3:0]; Z = A == 0;` |
| `XOR n` | N | op=8 | 1 | `A = A ^ M[0xF0 + n][3:0]; Z = A == 0;` |
| `ADDI n` | N | op=9 | 1 | `C = carry(A, n); A = A + n; Z = A == 0;` |
| `SHL` | N | op=10, n=0 | 1 | `C = A[3]; A = A << 1; Z = A == 0;` |
| `SHR` | N | op=11, n=0 | 1 | `C = A[0]; A = A >> 1; Z = A == 0;` |
| `JMP addr` | J | op=12 | 1 | `PC = addr;` |
| `JZ addr` | J | op=13 | 1 | `if (Z) PC = addr;` |
| `JC addr` | J | op=14 | 1 | `if (C) PC = addr;` |
| `HLT` | N | op=15, n=0 | 1 | `halt;` |

### Byte-8

An 8-bit CPU with four registers `r0`–`r3`, flags `C Z N V` (bits 0–3 of `F`), 256 byte cells,
8-bit `PC` and `SP`. The stack grows down: `SP` starts at 0, so the first push writes 0xFF.
Addressing modes: immediate `#imm`, register, direct `[addr]`, register indirect `[rs]` and
indexed `[rs + off]` (8-bit unsigned offset, wraps). `CMP`/`SUB` set `C` on borrow, so `JC` after
`CMP a, b` means a < b unsigned. Loads, stores and moves leave flags alone; logic operations clear
`C` and `V`; `INC`/`DEC` leave `C`. Byte-8 has no interrupts. `CALL` and `RET` are microcoded.

#### Byte-8 formats

| Format | Bits | Fields (hi:lo kind) |
|---|---|---|
| S | 8 | `op` 7:4 opcode, `sub` 3:0 opcode |
| SA | 16 | `op` 7:4 opcode, `sub` 3:0 opcode, `addr` 15:8 uimm |
| RR | 8 | `op` 7:4 opcode, `rd` 3:2 register, `rs` 1:0 register |
| R1 | 8 | `op` 7:4 opcode, `rd` 3:2 register, `sub` 1:0 opcode |
| RI | 16 | `op` 7:4 opcode, `rd` 3:2 register, `sub` 1:0 opcode, `imm` 15:8 imm |
| RA | 16 | `op` 7:4 opcode, `rd` 3:2 register, `sub` 1:0 opcode, `addr` 15:8 uimm |
| RRI | 16 | `op` 7:4 opcode, `rd` 3:2 register, `rs` 1:0 register, `off` 15:8 uimm |

#### Byte-8 instructions

| Assembly | Format | Fixed fields | Cycles | Semantics |
|---|---|---|---|---|
| `NOP` | S | op=0, sub=0 | 1 | `(none)` |
| `HLT` | S | op=0, sub=1 | 1 | `halt;` |
| `RET` | S | op=0, sub=2 | 2 (micro) | `PC = M[SP]; ⟶ SP = SP + 1;` |
| `JMP addr` | SA | op=0, sub=3 | 2 | `PC = addr;` |
| `JZ addr` | SA | op=0, sub=4 | 2 | `if (Z) PC = addr;` |
| `JNZ addr` | SA | op=0, sub=5 | 2 | `if (!Z) PC = addr;` |
| `JC addr` | SA | op=0, sub=6 | 2 | `if (C) PC = addr;` |
| `JNC addr` | SA | op=0, sub=7 | 2 | `if (!C) PC = addr;` |
| `JN addr` | SA | op=0, sub=8 | 2 | `if (N) PC = addr;` |
| `JV addr` | SA | op=0, sub=9 | 2 | `if (V) PC = addr;` |
| `CALL addr` | SA | op=0, sub=10 | 3 (micro) | `SP = SP - 1; ⟶ M[SP] = PC; ⟶ PC = addr;` |
| `MOV rd, rs` | RR | op=1 | 1 | `R[rd] = R[rs];` |
| `ADD rd, rs` | RR | op=2 | 1 | `let a = R[rd]; let b = R[rs]; let r = a + b; C = carry(a, b); V = vadd(a, b); R[rd] = r; Z = r == 0; N = r[7];` |
| `SUB rd, rs` | RR | op=3 | 1 | `let a = R[rd]; let b = R[rs]; let r = a - b; C = borrow(a, b); V = vsub(a, b); R[rd] = r; Z = r == 0; N = r[7];` |
| `AND rd, rs` | RR | op=4 | 1 | `let r = R[rd] & R[rs]; R[rd] = r; Z = r == 0; N = r[7]; C = 0; V = 0;` |
| `OR rd, rs` | RR | op=5 | 1 | `let r = R[rd] \| R[rs]; R[rd] = r; Z = r == 0; N = r[7]; C = 0; V = 0;` |
| `XOR rd, rs` | RR | op=6 | 1 | `let r = R[rd] ^ R[rs]; R[rd] = r; Z = r == 0; N = r[7]; C = 0; V = 0;` |
| `CMP rd, rs` | RR | op=7 | 1 | `let a = R[rd]; let b = R[rs]; let r = a - b; C = borrow(a, b); V = vsub(a, b); Z = r == 0; N = r[7];` |
| `LD rd, [rs]` | RR | op=8 | 2 | `R[rd] = M[R[rs]];` |
| `ST [rd], rs` | RR | op=9 | 2 | `M[R[rd]] = R[rs];` |
| `SHL rd` | R1 | op=10, sub=0 | 1 | `let a = R[rd]; C = a[7]; R[rd] = a << 1; Z = R[rd] == 0; N = R[rd][7];` |
| `SHR rd` | R1 | op=10, sub=1 | 1 | `let a = R[rd]; C = a[0]; R[rd] = a >> 1; Z = R[rd] == 0; N = 0;` |
| `INC rd` | R1 | op=10, sub=2 | 1 | `let a = R[rd]; V = vadd(a, 1); R[rd] = a + 1; Z = R[rd] == 0; N = R[rd][7];` |
| `DEC rd` | R1 | op=10, sub=3 | 1 | `let a = R[rd]; V = vsub(a, 1); R[rd] = a - 1; Z = R[rd] == 0; N = R[rd][7];` |
| `PUSH rd` | R1 | op=11, sub=0 | 2 | `push(R[rd]);` |
| `POP rd` | R1 | op=11, sub=1 | 2 | `pop(R[rd]);` |
| `NOT rd` | R1 | op=11, sub=2 | 1 | `R[rd] = ~R[rd]; Z = R[rd] == 0; N = R[rd][7];` |
| `NEG rd` | R1 | op=11, sub=3 | 1 | `let a = R[rd]; C = a != 0; V = a == 0x80; R[rd] = -a; Z = R[rd] == 0; N = R[rd][7];` |
| `LD rd, [rs + off]` | RRI | op=12 | 3 | `R[rd] = M[R[rs] + off];` |
| `ST [rd + off], rs` | RRI | op=13 | 3 | `M[R[rd] + off] = R[rs];` |
| `LD rd, #imm` | RI | op=14, sub=0 | 2 | `R[rd] = imm;` |
| `ADD rd, #imm` | RI | op=14, sub=1 | 2 | `let a = R[rd]; let r = a + imm; C = carry(a, imm); V = vadd(a, imm); R[rd] = r; Z = r == 0; N = r[7];` |
| `SUB rd, #imm` | RI | op=14, sub=2 | 2 | `let a = R[rd]; let r = a - imm; C = borrow(a, imm); V = vsub(a, imm); R[rd] = r; Z = r == 0; N = r[7];` |
| `CMP rd, #imm` | RI | op=14, sub=3 | 2 | `let a = R[rd]; let r = a - imm; C = borrow(a, imm); V = vsub(a, imm); Z = r == 0; N = r[7];` |
| `LD rd, [addr]` | RA | op=15, sub=0 | 3 | `R[rd] = M[addr];` |
| `ST [addr], rd` | RA | op=15, sub=1 | 3 | `M[addr] = R[rd];` |
| `AND rd, #imm` | RI | op=15, sub=2 | 2 | `let r = R[rd] & imm; R[rd] = r; Z = r == 0; N = r[7]; C = 0; V = 0;` |
| `OR rd, #imm` | RI | op=15, sub=3 | 2 | `let r = R[rd] \| imm; R[rd] = r; Z = r == 0; N = r[7]; C = 0; V = 0;` |

### Word-16

A 16-bit load/store RISC intended as a compiler target: eight 16-bit registers `r0`–`r7` (no
hard-wired zero), byte-addressed 64 KiB little-endian memory, 16-bit instructions plus the 32-bit
`LI`. There are no flags: branches compare two registers. Branch targets are pc-relative in
instructions (±32 instructions for `B`, ±2048 for `JMP`/`CALL`); use `LI` + `JR`/`CALLR` for
anything further. `CALL` pushes the return address on the descending stack (`SP` starts at 0, so
the first push writes 0xFFFE–0xFFFF); `RET` pops it. Loads and stores may be unaligned.

#### Word-16 formats

| Format | Bits | Fields (hi:lo kind) |
|---|---|---|
| R | 16 | `op` 15:12 opcode, `rd` 11:9 register, `rs` 8:6 register, `rt` 5:3 register, `fn` 2:0 opcode |
| I | 16 | `op` 15:12 opcode, `rd` 11:9 register, `rs` 8:6 register, `imm` 5:0 simm |
| B | 16 | `op` 15:12 opcode, `rs` 11:9 register, `rt` 8:6 register, `target` 5:0 pcrel ×2 |
| J | 16 | `op` 15:12 opcode, `target` 11:0 pcrel ×2 |
| L | 32 | `op` 15:12 opcode, `rd` 11:9 register, `imm` 31:16 imm |
| S | 16 | `op` 15:12 opcode, `rd` 11:9 register, `rs` 8:6 register, `fn` 5:0 opcode |

#### Word-16 instructions

| Assembly | Format | Fixed fields | Cycles | Semantics |
|---|---|---|---|---|
| `ADD rd, rs, rt` | R | op=0, fn=0 | 1 | `R[rd] = R[rs] + R[rt];` |
| `SUB rd, rs, rt` | R | op=0, fn=1 | 1 | `R[rd] = R[rs] - R[rt];` |
| `AND rd, rs, rt` | R | op=0, fn=2 | 1 | `R[rd] = R[rs] & R[rt];` |
| `OR rd, rs, rt` | R | op=0, fn=3 | 1 | `R[rd] = R[rs] \| R[rt];` |
| `XOR rd, rs, rt` | R | op=0, fn=4 | 1 | `R[rd] = R[rs] ^ R[rt];` |
| `SHL rd, rs, rt` | R | op=0, fn=5 | 1 | `R[rd] = R[rs] << R[rt][3:0];` |
| `SHR rd, rs, rt` | R | op=0, fn=6 | 1 | `R[rd] = R[rs] >> R[rt][3:0];` |
| `SRA rd, rs, rt` | R | op=0, fn=7 | 1 | `R[rd] = sra(R[rs], R[rt][3:0]);` |
| `MUL rd, rs, rt` | R | op=1, fn=0 | 4 | `R[rd] = R[rs] * R[rt];` |
| `DIVU rd, rs, rt` | R | op=1, fn=1 | 16 | `R[rd] = R[rs] / R[rt];` |
| `REMU rd, rs, rt` | R | op=1, fn=2 | 16 | `R[rd] = R[rs] % R[rt];` |
| `SLT rd, rs, rt` | R | op=1, fn=3 | 1 | `R[rd] = slt(R[rs], R[rt]);` |
| `SLTU rd, rs, rt` | R | op=1, fn=4 | 1 | `R[rd] = R[rs] < R[rt];` |
| `MOV rd, rs` | R | op=1, fn=5, rt=0 | 1 | `R[rd] = R[rs];` |
| `ADDI rd, rs, imm` | I | op=2 | 1 | `R[rd] = R[rs] + imm;` |
| `LW rd, imm(rs)` | I | op=3 | 2 | `R[rd] = M2[R[rs] + imm];` |
| `SW rd, imm(rs)` | I | op=4 | 2 | `M2[R[rs] + imm] = R[rd];` |
| `LB rd, imm(rs)` | I | op=5 | 2 | `R[rd] = M[R[rs] + imm];` |
| `SB rd, imm(rs)` | I | op=6 | 2 | `M[R[rs] + imm] = R[rd][7:0];` |
| `BEQ rs, rt, target` | B | op=7 | 1 | `if (R[rs] == R[rt]) PC = target;` |
| `BNE rs, rt, target` | B | op=8 | 1 | `if (R[rs] != R[rt]) PC = target;` |
| `BLT rs, rt, target` | B | op=9 | 1 | `if (slt(R[rs], R[rt])) PC = target;` |
| `BGE rs, rt, target` | B | op=10 | 1 | `if (sge(R[rs], R[rt])) PC = target;` |
| `BLTU rs, rt, target` | B | op=11 | 1 | `if (R[rs] < R[rt]) PC = target;` |
| `JMP target` | J | op=12 | 1 | `PC = target;` |
| `CALL target` | J | op=13 | 2 | `push(PC); PC = target;` |
| `LI rd, imm` | L | op=14 | 2 | `R[rd] = imm;` |
| `HLT` | S | op=15, fn=0, rd=0, rs=0 | 1 | `halt;` |
| `RET` | S | op=15, fn=1, rd=0, rs=0 | 2 | `pop(PC);` |
| `JR rs` | S | op=15, fn=2, rd=0 | 1 | `PC = R[rs];` |
| `PUSH rs` | S | op=15, fn=3, rd=0 | 2 | `push(R[rs]);` |
| `POP rd` | S | op=15, fn=4, rs=0 | 2 | `pop(R[rd]);` |
| `NOP` | S | op=15, fn=5, rd=0, rs=0 | 1 | `(none)` |
| `CALLR rs` | S | op=15, fn=6, rd=0 | 2 | `push(PC); PC = R[rs];` |
| `GETSP rd` | S | op=15, fn=7, rs=0 | 1 | `R[rd] = SP;` |
| `SETSP rs` | S | op=15, fn=8, rd=0 | 1 | `SP = R[rs];` |

## 6. Gate-level Nibble-4 (`isa.circuit`)

`Nibble4Circuit(image, startPc)` builds Nibble-4 as a `logic.Netlist` from `Gate`, `Not`,
`DFlipFlop`, `Constant` and `Input` only, plus `Rom`, a small combinational component written for
program memory. `CircuitBuilder` provides the helpers it uses: hierarchical scopes, one-bit buses,
ripple-carry adder, incrementer, one-hot decoder, 2:1 multiplexers and registers of one-bit D
flip-flops with enable and asynchronous reset.

It is a single-cycle design: `step()` raises and lowers the clock input and settles the event
simulator; one rising edge executes one instruction.

* **Fetch** — ROM port 0 reads the instruction at `PC`; port 1 reads `PC + 1`, the jump target
  byte. Incrementers produce `PC + 1` and `PC + 2`.
* **Control** — a 4→16 decoder on the opcode; enables for A/Z, C, RAM writes and halt; `jump =
  JMP | JZ & Z | JC & C`. Everything is gated by `run = ¬halted`.
* **Data RAM** — 16 × 4 flip-flops (reset to the image's 0xF0–0xFF nibbles), a 4→16 address
  decoder for writes and an AND-OR read multiplexer.
* **ALU** — operand mux (RAM vs. immediate), 4-bit ripple-carry adder with XOR inversion for
  subtraction, AND/OR/XOR, wired shifts, an AND-OR result selector, carry and zero logic.
* **Next PC** — `jump ? target : (two-byte ? PC + 2 : PC + 1)`.

Nets are named hierarchically for a datapath view: `pc.q0..7`, `a.q0..3`, `flags.c.q0`,
`flags.z.q0`, `halt.q0`, `fetch.i0..7`, `fetch.t0..7`, `ctrl.op0..15`, `ctrl.wa`, `ctrl.wc`,
`ctrl.jump`, `alu.sum0..3`, `alu.cout`, `alu.res0..3`, `ram.sel0..15`, `ram.w<k>.q0..3`,
`ram.rd0..3`, `next.pc0..7`, `clk`, `rst` (the remaining internal nets get `scope.kind$n` names).

**Size**: 305 logic gates (207 AND, 53 OR, 29 XOR, 15 NOT, 1 NOR), 79 one-bit D flip-flops
(8 PC, 4 A, C, Z, halt, 64 RAM), 2 ROM ports, 2 inputs and 1 constant. No combinational loops.

**Speed**: about 28,000 instructions per second on the event-driven simulator (unit gate
delays, settled after each clock edge) on a desktop JVM — roughly 500 times slower than `IsaCpu`.

**Equivalence**: `Nibble4EquivalenceTest` runs the example programs, a directed program touching
every instruction and flag path, and 60 random valid programs (random initial RAM, jumps to
instruction boundaries) on both the circuit and `IsaCpu`, comparing PC, A, C, Z, halt and all 16
data nibbles after every instruction. Deliberately breaking the borrow logic makes it fail.

## 7. Limitations

* `IsaCpu` uses its own cell array, not the shared `mem.Bus`, so ISAs cannot yet reach
  memory-mapped devices; there are no interrupts or exceptions beyond halting on a fault.
* Microcoded instructions run as a whole in `step()`; there is no per-micro-op stepping API.
* Instruction fields are single contiguous bit ranges (no split immediates); field values cannot
  be scaled except `pcrel`. Fixed values must be non-negative.
* Semantics errors are reported one per semantics string (parsing stops at the first error in a
  string); errors in different instructions are all reported.
* Comparison operators are unsigned; use `slt`/`sle`/`sgt`/`sge` for signed comparisons.
* Memory is limited to 2^20 cells per ISA.
* The gate-level Nibble-4 fetches from ROM, so stores never modify code (programs must not execute
  from 0xF0–0xFF), and it ignores the reserved operand bits that `IsaCpu` treats as illegal. It
  is simulated with unit delays and no timing analysis.
* Disassembly prints values numerically; it does not recover label names from a symbol table.
