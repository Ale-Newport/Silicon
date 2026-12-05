# Command-line tool

`silicon` (module `silicon-cli`) runs simulations and the RISC-V toolchain without the GUI. Build it
with `./gradlew :silicon-cli:installDist`; the launcher is
`silicon-cli/build/install/silicon/bin/silicon` (it needs a Java 25 runtime: set `JAVA_HOME` or put
it on the `PATH`). `silicon help COMMAND` or `silicon COMMAND --help` shows every option.

| Command | Does |
|---|---|
| `sim` | simulate a circuit from a `.silicon` project |
| `asm` | RISC-V assembly → ELF relocatable object |
| `link` | ELF objects → ELF executable |
| `disasm` | ELF code sections or a raw binary → listing |
| `cc` | SiliconC → assembly or a bare-metal ELF executable |
| `run` | run an ELF file, `.s` or `.sc` program on the RISC-V machine |
| `isa list`, `isa run` | the bundled ISA-designer CPUs |

## Conventions

* **Errors** are one line each on stderr, `error: ...` or, for source diagnostics, the GNU form
  `file:line:col: error: message`. There are no stack traces.
* **Exit status**: 0 on success; 1 when an input cannot be used (missing or unreadable file,
  syntax/compile/link errors, not an ELF file, a program that does not fit in RAM); 2 for usage
  errors (unknown option, malformed number, out-of-range option value). `run` and `isa run` add 124
  (budget exhausted) and 125 (the guest failed); `run` otherwise exits with the guest's exit code.
* **Limits**: every input file is at most 64 MiB (and the assembler, compiler, ELF reader and
  linker apply their own limits, see `docs/riscv.md` and `docs/siliconc.md`); simulations always
  have a budget.
* **Numbers** (addresses, budgets) are decimal, `0x` hex or `0b` binary, with optional `_`
  separators: `--base 0x8000_1000`.
* **Output files** are overwritten; `-o -` writes to standard output.

The examples below were run in a directory with these two files:

```asm
# hello.s
        .text
        .globl _start
_start:
        li sp, 0x80100000
        la a0, msg
        call print
        li t0, 0x00100000       # syscon
        li t1, 0x5555           # power off, exit code 0
        sw t1, 0(t0)
1:      j 1b

        .section .rodata
msg:    .asciz "Hello, Silicon!\n"
```

```asm
# print.s
        .text
        .globl print
print:                          # a0: NUL-terminated string
        li t0, 0x10000000       # UART transmit register
1:      lbu t1, 0(a0)
        beqz t1, 2f
        sb t1, 0(t0)
        addi a0, a0, 1
        j 1b
2:      ret
```

## `silicon asm`

```
silicon asm <file.s> [-o out.o] [--rv64]
```

Assembles one source file (GNU-as compatible subset, see the assembler in `asm.riscv`) into an ELF
relocatable object. The default output is the source name with `.o`. `--rv64` assembles for RV64
(the default is RV32).

```console
$ silicon asm hello.s
$ silicon asm print.s -o print.o
$ silicon asm --rv64 hello.s -o hello64.o
```

## `silicon link`

```
silicon link <objects...> [-o a.out] [--base ADDR] [--entry SYM]
```

Links ELF relocatable objects (from `silicon asm`, or from clang) into an ELF executable. Sections
are laid out from `--base` (default `0x80000000`, the start of RAM in `silicon run`): code, read-only
data, data, then .bss. The entry point is `--entry`, else `_start`, else the start of the code.

```console
$ silicon link hello.o print.o -o hello
$ silicon link hello.o
error: undefined symbol print (referenced by hello.o(.text+0xc))
[exit 1]
$ silicon link hello64.o print.o
error: print.o is RV32 but hello64.o is RV64
[exit 1]
```

## `silicon disasm`

```
silicon disasm <file> [--base ADDR] [--rv64]
```

Lists the code sections of an ELF executable or object, with symbols as labels (objects are listed
from offset 0; relocations are not applied, so calls in an object show offset 0). A file that does
not start with the ELF magic is a raw little-endian binary placed at `--base` (default
`0x80000000`), decoded as RV32 or, with `--rv64`, RV64. Trailing bytes that do not form a word are
reported on stderr.

```console
$ silicon disasm hello
Disassembly of section .text:
_start:
80000000: 80100137  lui sp, 0x80100
80000004: 00000517  auipc a0, 0x0
80000008: 04050513  addi a0, a0, 64
8000000c: 00000097  auipc ra, 0x0
80000010: 01c080e7  jalr ra, 28(ra)
80000014: 001002b7  lui t0, 0x100
80000018: 00005337  lui t1, 0x5
8000001c: 55530313  addi t1, t1, 1365
80000020: 0062a023  sw t1, 0(t0)
80000024: 0000006f  j 0
print:
80000028: 100002b7  lui t0, 0x10000
8000002c: 00054303  lbu t1, 0(a0)
80000030: 00030863  beqz t1, 16
80000034: 00628023  sb t1, 0(t0)
80000038: 00150513  addi a0, a0, 1
8000003c: ff1ff06f  j -16
80000040: 00008067  ret
$ silicon disasm print.o
Disassembly of section .text:
print:
       0: 100002b7  lui t0, 0x10000
       4: 00054303  lbu t1, 0(a0)
       8: 00030863  beqz t1, 16
       c: 00628023  sb t1, 0(t0)
      10: 00150513  addi a0, a0, 1
      14: ff1ff06f  j -16
      18: 00008067  ret
$ silicon disasm --base 0x1000 code.bin
    1000: 00100513  li a0, 1
    1004: 00008067  ret
```

## `silicon cc`

```
silicon cc <files.sc...> [-O0|-O1] [-S] [-o out] [--nostdlib]
```

Compiles SiliconC (see `docs/siliconc.md`). All files form one program, compiled together with the
runtime libraries `lib/string.sc`, `lib/fmt.sc`, `lib/uart.sc` (`putchar`, `puts`, `getchar`) and
`lib/csr.sc`, unless `--nostdlib`. The compiler's bare-metal mode adds `_start`: the stack starts at
the top of the 16 MiB RAM used by default by `silicon run` (`0x81000000`), `.bss` is zeroed, and
`main`'s return value becomes the syscon exit code. When `silicon run` compiles a `.sc` file with
`--ram SIZE`, it instead places the stack at `0x80000000 + SIZE`. A separate `silicon cc` invocation
keeps the 16 MiB default.

* Without `-S`, the assembly is assembled, linked with `lib/csr.s` at `0x80000000` and written as an
  ELF executable (default `a.out`).
* With `-S`, the assembly is written instead (default: the first source with `.s`). It contains
  everything except `lib/csr.s`, which must be assembled and linked separately if the program calls
  the `csr_*` functions.
* `-O1` (the default) enables all optimizations, `-O0` none.
* Warnings and errors are printed as `file:line:col: ...`; any error exits with status 1.

`squares.sc`:

```c
// Prints a table of squares; exits with the number of rows.
int square(int x) { return x * x; }

int main() {
    puts("n  n^2");
    for (int i = 1; i <= 4; i++) fmt_printf(putchar, "%d %4d\n", i, square(i));
    return 4;
}
```

```console
$ silicon cc squares.sc -o squares
$ silicon run squares
n  n^2
1    1
2    4
3    9
4   16
[exit 4]
$ silicon cc -S -O1 squares.sc
$ sed -n '/^main:/,/call square/p' squares.s
main:
	addi sp, sp, -8
	sw ra, 4(sp)
	sw s0, 0(sp)
	addi s0, sp, 8
	addi sp, sp, -24
	sw s1, -12(s0)
	sw s2, -16(s0)
	sw s3, -20(s0)
.Lmain_0:
	# squares.sc:5
	la t3, .Lstr0
	mv a0, t3
	call puts
	mv t4, a0
	# squares.sc:6
	li s1, 1
.Lmain_1:
	# squares.sc:6
	li t1, 4
	blt t1, s1, .Lmain_4
.Lmain_2:
	# squares.sc:6
	la s2, putchar
	la s3, .Lstr1
	mv a0, s1
	call square
$ printf 'int main() {\n    return undefined_name;\n}\n' > broken.sc
$ silicon cc broken.sc
broken.sc:2:12: error: undeclared identifier 'undefined_name'
[exit 1]
```

## `silicon run`

```
silicon run <file> [--ram SIZE] [--max-cycles N] [--trace N] [-O0|-O1] [--rv64]
```

Runs a program on a `RiscvMachine` (`docs/riscv.md`) with RAM at `0x80000000`. The default is
`16M`; `--ram` accepts bytes or `K`, `M`, and `G` suffixes (for example `64M` or `64MiB`) in the
range `1M` through `256M`:

* an **ELF executable** is loaded as is; an **ELF object** is linked alone first;
* a **`.s`/`.asm`** file is assembled (RV32, or RV64 with `--rv64`) and linked alone (no libraries);
* a **`.sc`** file is compiled like `silicon cc` (with `-O0`/`-O1`) and linked.

The UART transmit register goes to standard output. Standard input is read on a background thread
into a bounded queue and fed to the UART's 16-byte receive FIFO as the guest drains it; once the
input has ended, an EOT byte (`0x04`) is offered whenever the FIFO is empty, which `getchar` from
`lib/uart.sc` reports as -1.

The run ends when:

| Event | Exit status |
|---|---|
| the guest powers off through the syscon | the guest's exit code, low 8 bits (`main`'s result for `.sc`) |
| `--max-cycles` guest cycles have run (default 1,000,000,000) | 124, `error: cycle budget of N exhausted` |
| a trap with no handler (`mtvec` = 0), or a jump to address 0 | 125, cause, `mepc` and `mtval` |
| the hart waits in WFI for an interrupt nothing can raise | 125 |

`--trace N` prints the first N executed instructions to stderr.

```console
$ silicon run hello
Hello, Silicon!
$ silicon run --trace 4 hello
trace: 80000000: 80100137  lui sp, 0x80100
trace: 80000004: 00000517  auipc a0, 0x0
trace: 80000008: 04050513  addi a0, a0, 64
trace: 8000000c: 00000097  auipc ra, 0x0
Hello, Silicon!
$ silicon run -O0 squares.sc
n  n^2
1    1
2    4
3    9
4   16
[exit 4]
$ silicon run hello.o
error: undefined symbol print (referenced by hello.o(.text+0xc))
[exit 1]
```

`upper.sc` copies its input in upper case and exits with the number of lines:

```c
int main() {
    int lines = 0;
    for (int c = getchar(); c != -1; c = getchar()) {
        if (c >= 'a' && c <= 'z') c = c - 'a' + 'A';
        if (c == '\n') lines++;
        putchar(c);
    }
    return lines;
}
```

```console
$ printf 'hello\nworld\n' | silicon run upper.sc
HELLO
WORLD
[exit 2]
$ silicon run crash.sc            # int main() { int* p = (int*)0x40; return *p; }
error: guest trap with no handler: load access fault at pc 0x80000068 (mtval 0x40)
[exit 125]
$ printf 'int main() { while (1) { } }\n' > spin.sc
$ silicon run --max-cycles 1000000 spin.sc
error: cycle budget of 1000000 exhausted (pc 0x80000068); raise it with --max-cycles
[exit 124]
```

## `silicon isa list` and `silicon isa run`

```
silicon isa list
silicon isa run --cpu <name> <program> [--max-steps N] [--dump ADDR[:N]]...
```

`isa list` prints the CPUs bundled with the ISA designer (`docs/isa-designer.md`). `isa run`
assembles a program with that CPU's assembler, runs it from its first instruction until it halts
(at most `--max-steps` instructions, default 10,000,000), then prints the counters and the final
registers. These CPUs have no I/O devices; programs leave results in registers or memory, and
`--dump ADDR[:N]` (repeatable; ADDR is a number or a label of the program; N defaults to 1, at most
4096) prints memory cells. Exit status: 0 when halted, 124 when the budget runs out, 125 on a CPU
fault (illegal instruction, bad memory access), 1 for assembler errors. The example sources are in
`silicon-core/src/main/resources/silicon/isa/examples/`.

```console
$ silicon isa list
nibble4  Nibble-4   4-bit words,     256 x  8-bit memory cells, 16 instructions: 4-bit educational accumulator machine. 8-bit instructions: 4-bit opcode + 4-bit operand; jumps carry an extra address byte. Data lives in 16 nibble cells at 0xF0-0xFF.
byte8    Byte-8     8-bit words,     256 x  8-bit memory cells, 38 instructions: 8-bit CPU: four registers r0-r3, flags Z/N/C/V, 256 bytes of memory, a descending stack, CALL/RET, immediate/direct/indirect/indexed addressing. No interrupts.
word16   Word-16   16-bit words,   65536 x  8-bit memory cells, 36 instructions: 16-bit load/store RISC: eight 16-bit registers, byte-addressed 64 KiB little-endian memory, compare-and-branch (no flags), CALL/RET on a descending stack.
$ silicon isa run --cpu byte8 byte8-sort.asm --dump data:8
halted after 412 instructions, 745 cycles
PC     = 0x1d  (29)
SP     = 0x00  (0)
F      = 0x2  (2)
r0     = 0x00  (0)
r1     = 0x25  (37)
r2     = 0x00  (0)
r3     = 0xc8  (200)
mem[0x1e..0x25]: 0 1 3 5 17 17 99 200
$ silicon isa run --cpu nibble4 nibble4-fib.asm --dump 0xF4 --max-steps 50
stopped after 50 instructions, 50 cycles
PC     = 0x0f  (15)
A      = 0x5  (5)
F      = 0x0  (0)
mem[0xf4..0xf4]: 0
error: step budget of 50 exhausted; raise it with --max-steps
[exit 124]
```

## `silicon boot`

Boots [SiliconOS](os.md) on the simulated RISC-V computer (RV32, 64 MiB RAM) with the serial
console on the terminal. Type shell commands such as `help`, `ls`, `cat readme.txt`, `hello` or
`bench`; `exit [CODE]` powers the machine off and becomes the exit status.

```
$ printf 'hello docs\nexit 0\n' | silicon boot
SiliconOS firmware
firmware: RAM 64 MiB, kernel 25472 bytes at 80100000
SiliconOS kernel (hart 0)
mem: 65536 KiB RAM, kernel 42 KiB, 16052 free pages, heap 256 KiB
fs: 8192 sectors, 64 directory entries, framebuffer 320x240

SiliconOS shell. Type 'help' for commands.
$ hello docs
Hello from SiliconOS user space! (pid 2)
argv[1] = docs
$ exit 0
bye
[kernel] init exited with status 0, powering off
```

| Option | Meaning |
| --- | --- |
| `--write-disk FILE` | Write the built-in disk image to `FILE` and exit. |
| `--disk FILE` | Boot from an SFS disk image instead of the built-in one (it must contain a kernel). |
| `--save-disk FILE` | When the run ends, write the disk (with files the guest created or removed) to `FILE`. |
| `--max-cycles N` | Guest cycle budget, 0 = unlimited (default). Exit status 124 when it runs out. |
| `--idle-cycles N` | Once standard input has ended, stop after the guest has printed nothing for `N` cycles (default 50,000,000 = 5 s of guest time). |

Input typed before the shell's first prompt is held back until the prompt appears, so piped
scripts work. The framebuffer, keyboard and mouse are not connected in this text mode, so the
`gui` program has nothing to show.

## `silicon sim`

```
silicon sim <project.silicon> [--circuit NAME] [--set NAME=VALUE]... [--time T] [--vcd FILE]
```

Elaborates a circuit of a `.silicon` project (default: its main circuit), drives inputs by part id
or label, runs the event-driven simulator for `--time` units (default 1000) and prints every probe
(LEDs and other outputs). `--vcd` writes a waveform of every net. For a project with switches `a`,
`b` feeding an AND gate and an LED `y`:

```console
$ silicon sim and.silicon --set a=1 --set b=1 --time 10
t=10, 6 events
y (y)                    1
```

## Limitations

* `silicon run` has one fixed machine (one hart, configurable RAM, UART, CLINT, syscon); there are
  no options for other devices, and the UART interrupt is not wired to the hart.
* `getchar` busy-waits; the EOT end-of-input marker means a raw `0x04` byte in the input also reads
  as end of input.
* `cc` compiles all files as one translation unit (no separate compilation of SiliconC files) and
  produces RV32 only; `-S` output does not include `lib/csr.s`.
* `disasm` does not apply or show relocations of object files and prints no data sections.
