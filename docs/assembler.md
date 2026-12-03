# RISC-V assembler, linker and ELF support

Silicon ships a small RISC-V toolchain written in Java. It has no native dependencies.

| Piece | Entry point |
|-------|-------------|
| Assembler | `asm.riscv.Assembler.assemble(fileName, source, xlen)` returns `asm.ObjectFile` |
| Disassembler | `new asm.riscv.Disassembler(xlen, aliases, symbols)`, then `.disassemble(word, pc)` / `.listing(bytes, base)` |
| ELF reader | `elf.ElfFile.parse(bytes)` / `ElfFile.read(path)`; `elf.ElfObjects.toObject(elf, name)` for `.o` files |
| Linker | `elf.Linker.link(objects)` / `link(objects, base, entrySymbol)` returns `elf.LinkedImage` |
| ELF writer | `elf.ElfWriter.executable(image)`, `ElfWriter.relocatable(objectFile)` |
| Loader | `elf.ElfLoader.load(elf, bus)`, `LinkedImage.loadInto(bus)` |
| Command line | `elf.LinkTool` (used by `tools/riscv-tests/build.sh`) |

All packages are prefixed with `io.github.alenewport.silicon`. Everything targets little-endian
RV32 or RV64 (`xlen` 32 or 64) with the I, M, A, Zicsr and Zifencei extensions and the privileged
instructions. Compressed (C), floating-point, vector and other extensions are not supported.

## Assembler

The assembler aims to accept what GNU `as` and LLVM's integrated assembler accept for the supported
ISA. Where GNU as and LLVM differ, it follows LLVM, because LLVM is the reference that the golden
tests check against.

### Syntax

- **Statements and comments.** There is one statement per line, or several separated by `;`.
  `#` starts a comment that runs to the end of the line, and `/* ... */` comments may span lines.
- **C preprocessor line markers.** Markers such as `# 12 "file.S"` and `#line 12 "file.S"` set the
  file and line reported in diagnostics and recorded in the source map. This means `clang -E` output
  can be assembled directly. The assembler does not run the preprocessor itself.
- **Labels.** A label is written `name:`; names may contain letters, digits, `_`, `.` and `$`.
- **Numeric local labels.** Write `1:` to define one, and refer to it as `1b` (nearest previous) or
  `1f` (next).
- **Assembler-local symbols.** Names starting with `.L` are local and are not written to the symbol
  table.
- **Registers.** Both `x0`-`x31` and the ABI names are accepted (`zero ra sp gp tp t0-t6 s0-s11 a0-a7`,
  plus `fp` for `s0`).
- **CSRs.** CSRs can be given by number (0-4095) or by name. Machine, supervisor and user CSRs from
  the privileged specification are recognized, including `mstatus`, `mtvec`, `mepc`, `mcause`,
  `satp`, `pmpcfg0`-`15`, `pmpaddr0`-`63`, `mhpmcounter3`-`31` and the `h` variants on RV32.
- **Numbers.** Decimal, `0x`, `0b`, and octal with a leading `0` are accepted. Values may go up to
  2^64-1. Character literals such as `'a'` and `'\n'` are also accepted.
- **Expressions.** The operators are `+ - * / % << >> & | ^ ~` and parentheses. Precedence follows
  LLVM: `* / % << >>` bind tightest, then `| & ^`, then `+ -`. `>>` is a logical shift, as in LLVM.
  - A symbolic expression is `symbol + constant` or `symbolA - symbolB + constant`.
  - `A - B` folds to a constant when both labels are in the same section.
  - Otherwise `A - B` becomes an ADD/SUB relocation pair (in data) or an error (in instructions).
- **Relocation operators.** `%hi(x)` and `%lo(x)` are for `lui` and I/S immediates. `%pcrel_hi(x)`
  is for `auipc`. `%pcrel_lo(label)` must name the label of the `auipc` that carries `%pcrel_hi`.
- **Symbol assignment.** `sym = expr` is equivalent to `.set sym, expr`.

### Directives

| Directive | Notes |
|-----------|-------|
| `.text` `.data` `.rodata` `.bss` | Switch to the standard sections. |
| `.section name[, "flags"[, @type]]` | Flags are `a`, `w` and `x`; `M` and `S` are ignored. Types are `@progbits`, `@nobits`, `@note` and `@init_array`/`@fini_array`/`@preinit_array`. Without flags, the flags follow the name (`.text.*`, `.rodata.*`, `.srodata*`, `.data.*`, `.sdata*`, `.bss.*`, `.sbss*`). Group (`G`) and TLS (`T`, `.tdata`, `.tbss`) sections are rejected. |
| `.pushsection` `.popsection` `.previous` | Section stack, as in GNU as. |
| `.globl` `.global` `.local` `.weak` | Set the binding. |
| `.type sym, @function\|@object\|@notype` `.size sym, expr` | Set the ELF symbol type and size. |
| `.equ` `.set` | Assign a constant or a symbol plus an offset. Both may redefine a symbol that is not a label, as in GNU as. Assigning to `.` is not supported. |
| `.byte` `.half`/`.short`/`.2byte` `.word`/`.long`/`.4byte` `.dword`/`.quad`/`.8byte` | Data values. Symbols are allowed in 4- and 8-byte data. Symbol differences are allowed at every size. |
| `.ascii` `.asciz` `.string` | String data; `.asciz` and `.string` add a NUL terminator. |
| `.zero n` `.space`/`.skip n[, fill]` `.fill n[, size[, value]]` | Fill data. |
| `.align p` `.p2align p[, fill[, max]]` `.balign n[, fill[, max]]` | `.align` takes a power of two, as on RISC-V. In code sections, padding is NOPs, preceded by zero bytes if the gap is not a multiple of 4. |
| `.option rvc\|norvc\|push\|pop\|relax\|norelax\|nopic` | Accepted and ignored. No compressed or relaxable code is ever emitted. Any other `.option` is an error. |
| `.macro name a, b` … `.endm` | Macros. In the body, `\a` substitutes a parameter and `\@` substitutes a per-expansion counter. Nesting is limited to depth 64. |
| `.rept n` … `.endr` | Repeat the body `n` times. |
| `.file` `.ident` `.attribute` `.addrsig*` `.hidden` `.protected` `.internal` `.loc` `.cfi_*` | Accepted and ignored. |

The following are **not** supported:
- `.if`/`.ifdef` and friends, `.irp`, `.comm`/`.lcomm`, `.incbin`, `.include`;
- `.uleb128`/`.sleb128` and `.reloc`;
- `.insn`;
- named macro arguments with defaults (`a=1`) and `vararg`.

Use `.weak` or a `.bss` definition instead of `.comm`. The linker still accepts COMMON symbols from
clang objects.

Data in `.bss` and other NOBITS sections is allowed only if it is zero (`.word 0`, `.zero n`). Any
other value is an error.

### Instructions and pseudo-instructions

**Base ISA.** All RV32I/RV64I, M and A instructions are supported, including the `.aq`, `.rl` and
`.aqrl` suffixes on AMOs and `lr`/`sc`. Also supported:
- `fence pred, succ` (bare `fence` means `fence iorw, iorw`), `fence.i`;
- `ecall`, `ebreak`, `mret`, `sret`, `wfi`, `sfence.vma [rs1[, rs2]]`;
- the Zicsr instructions.

**Immediate forms of R-type mnemonics.** The R-type mnemonics `add and or xor slt sltu sll srl sra`
and `addw sllw srlw sraw` also accept an immediate as the last operand, in which case the I-type
instruction is assembled (GNU as and LLVM do the same). A bare name is treated as an immediate only
if the symbol is already known at that point; otherwise the operand is reported as a bad register.

**Pseudo-instructions.**

| Group | Instructions |
|-------|--------------|
| Basics | `nop`, `mv`, `not`, `neg`, `negw`, `sext.w`, `seqz`, `snez`, `sltz`, `sgtz` |
| Branches | `beqz`, `bnez`, `blez`, `bgez`, `bltz`, `bgtz`, `bgt`, `ble`, `bgtu`, `bleu` |
| Jumps | `j`, `jal label`, `jr`, `jalr rs`, `ret`, `call sym`, `tail sym` (`tail` uses `t1`) |
| Constants | `li rd, imm`. It produces exactly LLVM's sequence (RISCVMatInt, without C or Zb*), checked for 624 RV64 values. |
| Addresses | `la`/`lla` (`auipc` + `addi`, PC-relative; `la` never uses the GOT) |
| Symbol loads and stores | `lw rd, sym` and `sw rs, sym, rt` (`auipc` + load/store) |
| CSRs | `csrr`, `csrw`, `csrs`, `csrc`, `csrwi`, `csrsi`, `csrci` |
| Counters | `rdcycle[h]`, `rdtime[h]`, `rdinstret[h]` |
| Other | `unimp` (`0xC0001073`) |

### Branches, relocations and relaxation

References to local labels in the same section are resolved by the assembler. Everything else
(global or weak symbols, other sections, undefined symbols) becomes a relocation:

| Use | Relocation |
|-----|------------|
| Conditional branch | `R_RISCV_BRANCH` |
| `jal`/`j` | `R_RISCV_JAL` |
| `call`/`tail` | `R_RISCV_CALL_PLT` (no `R_RISCV_RELAX`) |
| `%pcrel_hi`/`%pcrel_lo`, `la`, symbol loads and stores | `R_RISCV_PCREL_HI20`, `R_RISCV_PCREL_LO12_I`/`_S` |
| `%hi`/`%lo` | `R_RISCV_HI20`, `R_RISCV_LO12_I`/`_S` |
| `.word sym` / `.dword sym` | `R_RISCV_32` / `R_RISCV_64` |
| `.byte`…`.dword` with `A - B` across sections | `R_RISCV_ADD8`…`ADD64` with `R_RISCV_SUB8`…`SUB64` |

**Long branches.** Like LLVM, the assembler handles conditional branches to a local label in the
same section whose target is outside ±4 KiB by emitting an inverted branch over `jal zero, target`
(8 bytes). The assembler re-runs pass 1 with the widened branches until none is out of range. This
takes at most 16 rounds, after which the remaining branches are reported as out of range.

**Branches to non-local symbols.** These are not widened. They get `R_RISCV_BRANCH`, as in GNU as.
LLVM instead widens them pessimistically, so for such branches the output differs from LLVM (and so
the golden tests do not use them).

No `R_RISCV_RELAX` or `R_RISCV_ALIGN` relocations are emitted, and no compressed instructions.

### Output, diagnostics and limits

- **Output.** The result is an `ObjectFile`: sections with data, alignment, relocations and a source
  map (`LineEntry`: offset, size, file, line), plus a symbol table in ELF order (locals first).
  `ElfWriter.relocatable` writes it as an ELF `.o`. This output has been checked with
  `llvm-readelf` and `llvm-objdump`, and round-trips through `ElfObjects`.
- **Diagnostics.** Errors are collected and thrown together as an `AsmException`, up to 100 of them.
  Each one is reported as `file:line:col: error: message`.
- **Limits.** All inputs are bounded:
  - source: 64 MiB;
  - each section: 64 MiB;
  - statements after macro and `.rept` expansion: 4 million;
  - expression nesting: 200;
  - alignment: 64 KiB.

## Disassembler

`Disassembler.disassemble(word, pc)` returns text that `Assembler` accepts and that re-assembles to
the same word. A jqwik property test checks this round trip.

- **Aliases.** With aliases enabled, common forms print as their pseudo-instruction (`nop li mv not
  neg seqz snez sltz sgtz beqz … j jal ret jr csrr csrw …`).
- **Targets.** Branch and jump targets print as a symbol name if the supplied lookup knows the
  address, otherwise as a numeric PC-relative offset.
- **Invalid words.** Words that are not valid instructions print as `.word 0x…`. This includes
  reserved encodings such as RV32 shifts with bit 25 set, and `fence` with non-zero `fm`/`rd`/`rs1`.
- **Listings.** `listing(bytes, base)` prints one line per word.

## ELF

**Reading.** `ElfFile` reads little-endian ELF32 and ELF64 RISC-V files: relocatables and
executables.
- Every header, offset, size, count, string and symbol index is checked against the file. Corrupt
  input raises `ElfException`, never another exception. A fuzz property test corrupts bytes of real
  objects to check this.
- Files are limited to 256 MiB.
- Big-endian files, other machines, extended section numbering and `SHT_REL` sections are rejected.

**Converting objects.** `ElfObjects.toObject` converts an `ET_REL` into an `ObjectFile`.
- It keeps `SHF_ALLOC` sections, their `SHT_RELA` relocations and the symbols.
- Debug and other non-allocated sections are dropped.
- TLS sections are rejected.

**Writing executables.** `ElfWriter.executable` writes an `ET_EXEC` with:
- one `PT_LOAD` segment per output group, with RWX flags taken from the group;
- `.text`, `.rodata`, `.data` and `.bss` section headers;
- a `.symtab`.

`llvm-readelf` and `llvm-objdump` read these files cleanly.

**Loading.** `ElfLoader.load(elf, bus)` copies the segments onto a `mem.Bus`, zero-filling up to
`p_memsz`, and returns the entry point and symbols.

## Linker

`Linker.link` combines objects from this assembler and from clang/LLVM (`-c` output, with or
without `-mno-relax`) into a flat image. The default base address is 0x80000000.

### Layout

Output is laid out in four groups, in this order:
1. text, with `.text.init` first;
2. read-only data;
3. data, followed by the GOT if one is needed;
4. bss, followed by COMMON symbols.

Within a group, sections are placed in input order, each at its own alignment.

The entry point is `--entry`/the `entry` argument if given, otherwise `_start` if defined, otherwise
the start of the text group.

The linker defines `_end`, `__bss_start`, `_edata` and `__global_pointer$` (the start of data plus
0x800), unless an input already defines them.

### Symbols

Precedence is strong definition > COMMON (the largest size and alignment win) > weak definition >
undefined.
- Two strong definitions of the same symbol are an error.
- An undefined weak symbol resolves to 0. For `auipc`-based references to it, the `auipc` is rewritten
  to `lui rd, 0`, so the address really is 0 and not PC-relative.
- Local symbols never cross objects.

All objects must have the same XLEN and the same float-ABI and RVE flags.

### Relocations

The linker applies:
- `R_RISCV_32` and `R_RISCV_64`;
- `BRANCH`, `JAL`, `CALL` and `CALL_PLT` (resolved directly; there is no PLT);
- `PCREL_HI20` and `PCREL_LO12_I`/`_S`. The `_LO12` part finds its `HI20` through the label, as the
  psABI specifies;
- `GOT_HI20`, which gets a GOT slot holding the absolute address;
- `HI20` and `LO12_I`/`_S`;
- `ADD8`/`16`/`32`/`64`, `SUB6`/`8`/`16`/`32`/`64`;
- `SET6`/`8`/`16`/`32`;
- `32_PCREL` and `PLT32`.

`R_RISCV_RELAX` and `R_RISCV_NONE` are ignored. On RV32, PC-relative arithmetic wraps modulo 2^32.
Values that do not fit their field are reported with the object, section, offset and value.

The linker rejects, with an explanation:
- TLS relocations;
- dynamic relocations;
- `RVC_*` (compressed code);
- `SET_ULEB128` and `SUB_ULEB128`;
- unknown relocation types.

### R_RISCV_ALIGN

Relaxing compilers emit, at every alignment point, the maximum NOP padding that might be needed plus
an `R_RISCV_ALIGN` relocation. The psABI requires a linker to remove the excess even when it does not
relax. The linker does this:
- It keeps exactly the padding the alignment needs.
- It deletes the remaining bytes and moves symbols, relocations and source-map entries after them.
- It reports an error if the section alignment is smaller than the requested one.

Tests check that relaxed and `-mno-relax` clang objects link to identical images. This covers a C
fixture and all 148 riscv-tests.

### Bounds

The image is limited to 256 MiB, and at most 50 problems are reported per link (`LinkException`).

## Verification

| What | How |
|------|-----|
| Encodings, relocations, symbols | `tools/asm-golden/gen.sh` assembles `silicon-core/src/test/resources/asm/golden/*.s` with `llvm-mc` (version in `LLVM_VERSION`). `AsmGoldenTest` requires identical section bytes, alignment, relocations and global symbols. The sources cover every instruction, the pseudo-instructions, 624 `li` values on RV64, relocations, long branches and the GNU compatibility forms. |
| Linker with clang code | `tools/link-fixtures/gen.sh` compiles `main.c`, `lib.c` and `align.s` with clang for RV32 and RV64, with and without relaxation. `LinkerTest` links them with `start.s` and runs `main` on a small test-only RV32IM/RV64IM interpreter. `main` checks calls, globals, jump tables, weak and common symbols, alignment and the GOT. |
| riscv-tests | `tools/riscv-tests/build.sh` builds the rv32ui/um/ua and rv64ui/um/ua `p` tests (148 in all) from `third_party/riscv-tests` with clang. It links them with the Silicon linker, both relaxed and unrelaxed, and requires identical images. It also assembles the `clang -E` output with the Silicon assembler: all 148 images are byte-identical. `RiscvTestImagesTest` checks the manifest, and re-assembles five committed preprocessed sources in CI. |

`RiscvTestsConformanceTest` (in `cpu.riscv`) runs all 148 images on the Silicon hart; see
`docs/riscv.md` for the results.

## Running riscv-tests on a CPU

Each entry of `silicon-core/src/test/resources/riscv-tests/manifest.txt` gives the name, XLEN, entry,
the addresses of `tohost` and `fromhost`, and the memory size. To run a test:

1. Map RAM at 0x80000000 of at least `memsize` bytes, and copy `<name>.img` to its start. The rest
   is the zero-filled `.bss`.
2. Start at `entry` in M-mode with `mhartid` = 0. Other harts spin forever.
3. Setup (`riscv_test.h`):
   - The `INIT_*` macros write `mnstatus`, `satp`, `pmpaddr0`/`pmpcfg0`, `medeleg` and `mideleg`.
     Each write is preceded by pointing `mtvec` just past it, so if the CSR is not implemented, the
     resulting illegal-instruction trap simply skips the write.
   - `csrwi mie, 0` is **not** guarded. If it traps, the handler re-executes it forever, so `mie`
     must at least accept writes.
   - The test then installs its trap handler in `mtvec` and clears `mstatus`.
   - It `mret`s to the test body. With MPP = 0 the body runs in U-mode. A CPU without U-mode keeps
     MPP = M (it is WARL), and that works too.
4. **Finish.**
   - **Pass/fail.** The body ends with `ecall`, which needs mcause 8, 9 or 11. The trap handler stores
     `gp` (TESTNUM) to `tohost`, zeroes `tohost + 4`, and repeats the store forever.
   - **Detection.** A harness should stop when the 32-bit word at `tohost` becomes non-zero:
     - `1` means pass;
     - any other value means fail, and the failing test case number is `value >> 1`.
   - **Unexpected trap.** Any other trap stores `TESTNUM | 1337`. The test number is unreliable then.
   - **CPU requirements.** The CPU needs `mhartid`, `mstatus`, `mie`, `mepc`, `mcause`, `mtvec`
     (direct mode) and `mret`, and `ecall` must trap to `mtvec`.

   Bound the run with an instruction limit, so that a CPU bug that never reaches `tohost` cannot
   hang the test.

To regenerate the images, run `tools/riscv-tests/build.sh`. It needs clang with the RISC-V target
and a JDK 25.

## Known limitations

- No C, F/D, V or Zb* extensions. No TLS, no PIC/GOT model in the assembler, and no shared objects.
- No conditional assembly (`.if`), `.include`, `.incbin`, `.comm` or ULEB128 directives.
- Branches to non-local symbols are not widened (see above).
- The linker uses a fixed layout. It does not read linker scripts, and `link.ld` in riscv-tests is
  ignored. Placement only matches clang's for the order described above.
- The linker performs no relaxation: `call` stays `auipc`+`jalr`, and no `gp`-relative rewrites
  are made.
