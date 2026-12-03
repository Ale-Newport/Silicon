# RISC-V core

Packages: `io.github.alenewport.silicon.cpu.riscv` (hart, MMU, machine) and
`io.github.alenewport.silicon.dev.riscv` (CLINT, UART, syscon).

This is a functional, instruction-level model of one RISC-V hart written from the RISC-V
Unprivileged and Privileged ISA specifications. It is meant for teaching, bare-metal programs and
a small guest OS ([SiliconOS](os.md), which brings its own SBI-like firmware). It does not boot
Linux and makes no claim of Linux compatibility: there is no device tree, no C/F/D extensions and
no PMP. `RiscvComputer` adds a PLIC and the other platform devices (see [devices](devices.md)).

## ISA

| Item | Supported |
|---|---|
| ISA string (`Cpu.isa()`) | `rv32ima_zicsr_zifencei` or `rv64ima_zicsr_zifencei` |
| XLEN | 32 or 64, chosen at construction (`new RiscvCpu(xlen, bus)`) |
| Base | RV32I / RV64I (incl. the RV64 `*W` word ops) |
| M | all multiply/divide ops; divide-by-zero and overflow follow the spec (no exceptions) |
| A | LR/SC and all AMOs, `.W` and (RV64) `.D` |
| Zicsr | all six CSR instructions |
| Zifencei | `fence.i` is a no-op (see below) |
| Not implemented | C, F, D, V, H, Zb*, Svpbmt, Svnapot, Sv48/57, debug mode, PMP entries |

* **`fence`** is a no-op: one in-order hart with no caches has nothing to order.
* **`fence.i`** is a no-op because the core has no instruction or decoded-instruction cache: every
  fetch reads memory through the bus, so code is always coherent with earlier stores.
* **IALIGN = 32** (no C): a taken branch/jump to an address that is not 4-byte aligned raises
  *instruction address misaligned* on the branch itself (`mepc` = branch pc, `mtval` = target,
  `rd` not written). `mepc`/`sepc` bits 1:0 always read as zero.
* **Misaligned loads/stores/AMOs always trap** with *load/store address misaligned* (cause 4/6,
  `mtval` = virtual address). They are never emulated in hardware.
* **A extension**: `aq`/`rl` are ignored because execution is sequentially consistent. The
  reservation is one physical address (the exact LR address). An SC succeeds only if a reservation
  for the same physical address is held; every SC clears it, and so does every trap entry. Stores by
  the same hart do not clear it; in a multi-hart machine another hart's store to the aligned 8-byte
  granule does (`snoopStore`, see `docs/multicore.md`). Misaligned LR raises load-misaligned; SC
  and AMOs raise store/AMO misaligned. SC/AMO need write permission (store/AMO page fault) and
  bus errors report *store/AMO access fault*.
* `mtval` on illegal instruction holds the instruction bits; on `ebreak` it holds the pc; on
  `ecall` it is 0; on address faults it is the faulting virtual address.

## Privilege modes and traps

M, S and U modes. Reset state: M-mode, `mstatus` all zero except `UXL`/`SXL` = 2 on RV64,
`mtvec` = 0, paging off.

* `ecall` from U/S/M raises cause 8/9/11. `ecall`/`ebreak` and other exceptions do not retire
  (they do not count in `instret` and are not reported to listeners).
* Exceptions are precise: the faulting instruction has no architectural effect.
* `mret`/`sret` follow the spec (`xIE ← xPIE`, `xPIE ← 1`, `xPP ← U`, `MPRV ← 0` when leaving
  M). `sret` is illegal in U and in S when `mstatus.TSR=1`; `mret` is illegal outside M.
* `wfi` is illegal in U-mode and in S-mode when `TW=1`. Otherwise the hart stops fetching until
  `mip & mie != 0` (regardless of the global enables, per spec). While waiting, `step()` consumes
  one idle cycle; `isWaitingForInterrupt()` reports the state.
* **Delegation**: `medeleg` (writable bits for causes 0-9, 12, 13, 15; ecall-from-M is not
  delegable) and `mideleg` (SSIP, STIP, SEIP). A trap is delegated to S only when it occurs in S or
  U. Delegated interrupts are never taken in M-mode.
* **Interrupts**: priority MEI > MSI > MTI > SEI > SSI > STI. M-level interrupts are enabled in M
  when `mstatus.MIE`, and always in S/U. S-level interrupts are enabled in S when `SIE`, always in
  U, never in M. Interrupts are checked before each instruction.
* `mtvec`/`stvec`: direct (mode 0) and vectored (mode 1, interrupts go to `base + 4*cause`).
  Writing a reserved mode (2, 3) leaves the register unchanged.

### Interrupt inputs

| Source | Method |
|---|---|
| Machine timer (MTIP) | `setMachineTimerInterrupt(boolean)` — driven by the CLINT |
| Machine software (MSIP) | `setMachineSoftwareInterrupt(boolean)` — driven by the CLINT |
| External (MEIP, SEIP) | `setExternalInterrupt(boolean machine, boolean supervisor)` — driven by the PLIC in `RiscvComputer` |
| SSIP, STIP | written by M-mode software through `mip` (STIP is not driven by hardware) |

`mip.SEIP` reads as the OR of the software-written bit and the external line; only the software bit
takes part in `csrrs`/`csrrc` read-modify-write, as the spec requires.

## CSRs

| CSR | Notes |
|---|---|
| `mstatus` | writable: SIE, MIE, SPIE, MPIE, SPP, MPP, MPRV, SUM, MXR, TVM, TW, TSR. MPP=2 is ignored (keeps the old value). FS/VS/XS/SD = 0, little-endian only, UXL/SXL = 2 (RV64) read-only. |
| `mstatush` (RV32) | reads 0 |
| `sstatus` | view of `mstatus`: SIE, SPIE, SPP, SUM, MXR writable; UXL visible |
| `misa` | MXL plus A, I, M, S, U; writes ignored |
| `mvendorid`, `marchid`, `mimpid`, `mconfigptr` | read 0 |
| `mhartid` | `setHartId` value, 0 by default |
| `medeleg`, `mideleg` | see delegation |
| `mie`, `mip`, `sie`, `sip` | `sie`/`sip` are views masked by `mideleg`; only SSIP is writable through `sip` |
| `mtvec`, `stvec`, `mscratch`, `sscratch`, `mepc`, `sepc`, `mcause`, `scause`, `mtval`, `stval` | standard |
| `satp` | modes Bare and Sv32 (RV32) / Bare and Sv39 (RV64). Writing another mode is ignored entirely. ASIDLEN = 0 (ASID bits read 0). |
| `mcounteren`, `scounteren` | gate U/S access to `cycle`/`time`/`instret`/`hpmcounter*` |
| `cycle`, `instret`, `mcycle`, `minstret` (+ `h` halves on RV32) | `mcycle`/`minstret` writable; a write to `minstret` is not followed by that instruction's own increment |
| `time` (+`timeh`) | read-only, from the time source (the CLINT's `mtime` in `RiscvMachine`, the cycle counter otherwise) |
| `hpmcounter3..31`, `mhpmcounter3..31`, `mhpmevent3..31`, `mcountinhibit` | read 0, writes ignored |
| `pmpcfg*`, `pmpaddr*` | read 0, writes ignored: zero PMP entries, so all accesses pass PMP |
| `menvcfg`, `senvcfg` (+`menvcfgh` on RV32) | read 0, writes ignored |

Unknown CSRs, writes to read-only CSRs, and accesses from too low a privilege raise illegal
instruction. With `mstatus.TVM=1`, `satp` access and `sfence.vma` in S-mode are illegal.

## Virtual memory

Sv32 on RV32 and Sv39 on RV64, used for fetches in S/U and for loads/stores whose effective
privilege (MPP when `MPRV=1` in M-mode) is S or U.

* Full page walk per spec, including superpages (4 MiB Sv32; 2 MiB and 1 GiB Sv39), misaligned
  superpage faults, `R=0,W=1` reserved encoding, non-canonical Sv39 addresses, and RV64 PTE bits
  63:54 required to be zero (Svpbmt/Svnapot absent).
* Permission checks: R/W/X, U pages from U only, S access to U pages only for loads/stores with
  `SUM=1` (never fetch), `MXR` makes X pages readable.
* **A/D bits are set by hardware**: the walker writes A (and D for stores) back into the PTE after
  the permission check. A bus error during the walk or the update is an access fault of the
  original access type.
* Faults: instruction/load/store page fault (12/13/15) with `tval` = virtual address.
* **TLB**: direct-mapped, power-of-two entries (default 64, `new RiscvCpu(xlen, bus, entries)`),
  4 KiB granularity (a superpage is cached as the 4 KiB pieces touched). Permissions are checked
  on every hit, so privilege, SUM and MXR changes need no flush. A store that hits an entry with
  D=0 re-walks to set D. `sfence.vma` with `rs1=x0` flushes everything, otherwise every entry
  derived from the leaf PTE that maps `rs1` (all pieces of a superpage); the ASID operand is
  ignored. Writing `satp` also flushes the TLB (more than the spec requires, since there are no
  ASIDs). Counters: `tlbHits()`, `tlbMisses()`, `tlbEntries()`.

## Cycle model

`cycles()` counts guest cycles: every step costs 1, plus loads/stores +1, AMO/LR/SC +2,
multiplies +2, divides/remainders +32. A trap entry or interrupt costs 1, an idle WFI step 1. TLB
misses and page walks add nothing. This is a simple documented model, not a timing-accurate one.

## Devices and memory map (`RiscvMachine`)

| Base | Size | Device |
|---|---|---|
| `0x0010_0000` | 4 KiB | syscon (power-off) |
| `0x0200_0000` | 64 KiB | CLINT |
| `0x1000_0000` | 8 B | UART |
| `0x8000_0000` | configurable | RAM; reset pc |

* **CLINT**: `msip` at +0x0 (bit 0), `mtimecmp` at +0x4000, `mtime` at +0xBFF8 (with several
  harts: `msip` of hart h at +4h, `mtimecmp` at +0x4000 + 8h, one shared `mtime`). Aligned 4- or
  8-byte accesses only (`msip`: 4); other offsets fault. `mtime` increments once per guest cycle
  (`Device.tick`), `mtimecmp` resets to all ones. MTIP = `mtime >= mtimecmp` (unsigned).
* **UART** (16550 subset, byte-wide registers): RBR/THR/DLL (0), IER/DLM (1), IIR/FCR (2), LCR
  (3), MCR (4, bit 4 = loopback), LSR (5: DR, OE, THRE, TEMT), MSR (6, reads 0), SCR (7). Transmit
  is instant; bytes go to an optional `setTransmitListener` callback and a bounded buffer
  (`takeOutput()`, default 1 MiB; when full the oldest half is discarded and counted in
  `droppedOutput()`). The host feeds the 16-byte rx FIFO with `receive(b)` (returns false when
  full). `interruptPending()` exposes the interrupt level; `RiscvComputer` routes it to PLIC
  source 1, `RiscvMachine` leaves it unwired.
* **syscon**: 32-bit register at offset 0 using the SiFive test-finisher encoding: `0x5555`
  powers off with exit code 0, `0x3333 | code << 16` powers off with `code`; other values are
  ignored. Power-off halts the hart (`isHalted()`).

`RiscvMachine.run(maxSteps)` returns a `StopReason`:

* `HALTED` — powered off via syscon; `exitCode()` has the code.
* `BREAKPOINT` — the pc reached an address from `addBreakpoint` (never on the first step of a
  call, so calling `run` again resumes).
* `BUDGET_EXHAUSTED` — `maxSteps` steps executed. A step is one instruction or one trap, so trap
  loops are bounded too.
* `WFI_IDLE` — the hart waits in WFI and nothing inside the machine can wake it (MTIE off or
  `mtimecmp` never reached). If MTIE is on, the machine fast-forwards idle cycles to `mtimecmp`
  instead (one step).

`loadBinary(byte[])` resets all devices and the hart, copies a flat binary to `0x8000_0000`, and
sets the pc there. ELF loading is not part of this package. Guest code can only reach the devices
above; nothing touches host files or the network.

The integrator owns time: `RiscvCpu` never ticks devices. `RiscvMachine.step()` advances the bus by
the cycles each CPU step consumed.

## Verification

* **Unit tests** (`silicon-core/src/test/java/.../cpu/riscv`, `.../dev/riscv`), with instructions
  hand-encoded by a small test helper (`Asm`):
  * `InstructionTest`: every RV32I/RV64I/M opcode family, overflow, shifts by ≥ XLEN and RV64 W
    shifts (5-bit amounts), illegal shift encodings, division by zero / overflow, sign and zero
    extension of loads, x0, jumps/branches, fence/fence.i, listener records, cycle model.
  * `AtomicTest`: LR/SC success/failure, reservation cleared by SC and traps, all AMOs (W and D,
    signed/unsigned min/max), misaligned and access faults.
  * `PrivilegedTest`: CSR semantics and WARL fields, access rules, ecall/ebreak, misaligned fetch
    and data, access faults, mret/sret, delegation, interrupt enables and priority, vectored
    mode, SEIP read-modify-write, WFI, counter gating and writes.
  * `MmuTest`: Sv32 and Sv39 translation, A/D updates, megapages and gigapages, misaligned
    superpages, every permission fault, SUM/MXR/MPRV, non-canonical addresses, walk access
    faults, delegated page faults, TLB hit/miss behaviour, `sfence.vma`.
  * `DevicesTest`, `RiscvMachineTest`: CLINT timer/software interrupts, UART FIFO, loopback and
    bounded output, syscon, end-to-end programs (hello world, timer interrupt waking WFI, UART
    loopback and host input, breakpoints, budgets, WFI idle).
* **Differential tests** (`GoldenTest`): `tools/riscv-diff/gen_golden.py` generates seeded random
  straight-line programs (200 instructions; register-register, immediate, `lui`/`auipc`, and in
  the `mem` sets loads/stores into a 1 KiB data window) for RV32IM and RV64IM, runs them in the
  **Unicorn engine 2.1.4** (QEMU-based) and stores the initial state, final registers and a SHA-256
  of the data window in `silicon-core/src/test/resources/riscv/golden/` (16 programs per set,
  64 in total). The Java test replays each on `RiscvCpu` and compares all 32 registers, the pc
  and the data hash. Regenerating is deterministic. To regenerate:

  ```sh
  python3 -m venv "$TMPDIR/uc" && "$TMPDIR/uc/bin/pip" install unicorn==2.1.4
  "$TMPDIR/uc/bin/python" tools/riscv-diff/gen_golden.py silicon-core/src/test/resources/riscv/golden
  ```

* **Official riscv-tests** (`RiscvTestsConformanceTest`): all 148 `p`-environment tests of
  rv32ui, rv32um, rv32ua, rv64ui, rv64um and rv64ua run on `RiscvMachine` in M-mode
  (images built from `third_party/riscv-tests`, see `docs/assembler.md`). 146 pass. The two
  `ma_data` tests require hardware support for misaligned loads and stores; this hart traps on
  them instead (allowed by the privileged spec), and the test checks exactly that: the
  environment reports an unexpected trap and `mcause` is load/store address misaligned.

**Not verified**: CSRs, traps, interrupts and the MMU beyond what the `p` tests exercise are
covered by spec-derived unit tests only, not by a reference model; the `riscv-arch-test`
suite and the `v`-environment (virtual memory) riscv-tests have not been run; multi-hart
behaviour of this hart model does not exist.

## Performance

No decoded-instruction cache: a quick measurement of a load/multiply loop through
`RiscvMachine.run` gives about 40 MIPS on an Apple-silicon laptop (JDK 25), so decoding is not
the bottleneck worth caching yet. `ExecutionListener.Retired` records are only built when a
listener is registered.
