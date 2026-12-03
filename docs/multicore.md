# Multicore RISC-V

Package `io.github.alenewport.silicon.cpu.riscv.multicore`, class `RiscvMulticore`.

## Machine

`new RiscvMulticore(xlen, ramSize, harts, quantum[, coherenceConfig])` builds 1 to 8 `RiscvCpu`
harts on one `Bus` with the `RiscvMachine` memory map: syscon `0x0010_0000`, CLINT `0x0200_0000`,
UART `0x1000_0000`, RAM `0x8000_0000`. Every hart resets to the start of RAM and reads its number
from `mhartid` (`RiscvCpu.setHartId`). The CLINT has one `msip` (`+4h`) and one `mtimecmp`
(`+0x4000 + 8h`) per hart and one shared `mtime`; each hart's `time` CSR reads that `mtime`. Writing
the syscon halts every hart (machine power-off). The host may halt a single hart with
`hart(h).halt()`.

## Interleaving model

`run(maxSteps)` executes **rounds**. In a round the harts take turns in order 0, 1, ..., n-1; each
running hart executes up to `quantum` steps (an instruction, or a trap entry) and ends its turn early
when it halts or starts waiting in WFI with nothing pending. `quantum = 1` interleaves instruction
by instruction; a large quantum approximates coarse time slices. After the round, devices advance
by the largest number of cycles any hart used in it, so harts are modelled as running in parallel
and guest time is the maximum, not the sum.

- A hart asleep in WFI (no interrupt both pending and enabled in `mie`) takes no steps; its cycle
  counter advances with guest time. It wakes as soon as an interrupt becomes pending (another hart
  writing its `msip`, or its timer).
- If every running hart is asleep, time jumps to the earliest timer a sleeping hart has enabled
  (counted as one step of the budget); with no timer armed, `run` returns `WFI_IDLE`.
- `run` returns `HALTED` when every hart has halted and `BUDGET_EXHAUSTED` after `maxSteps` hart
  steps.

The schedule depends only on the program, the hart count and the quantum, never on host threads or
time, so every run is reproducible; tests run each program twice per configuration and compare
results, cycle counts and coherence statistics.

## Atomics and the memory consistency model

Each instruction, including an AMO, executes completely within one hart's turn, so AMOs are atomic
and every execution is an interleaving of the harts' instructions in program order: the model is
**sequentially consistent**. That is stronger than RVWMO, so every correctly synchronized RISC-V
program behaves as it would on hardware, but programs with races can never observe the reorderings
RVWMO allows (store buffering, for example). `fence`, `aq` and `rl` are accepted and have no effect.

**LR/SC**: an LR reserves its physical address. The reservation is dropped by the hart's own SC (which
succeeds only for the reserved address), by a trap entry, and by any store from another hart (plain
store, successful SC or AMO) that touches the reservation's aligned 8-byte granule
(`RiscvCpu.snoopStore`, driven by each hart's `MemoryObserver`). Device DMA is not snooped (this
machine has none). A hart's own stores to the granule do not clear its reservation.

There is no forward-progress guarantee beyond the deterministic schedule: with `quantum = 1` two
harts may in principle keep breaking each other's reservations, but the tested lock loops (LR, test,
SC) make progress because the lock holder's critical section continues while others spin.

## Coherence statistics

Each retired load, store, LR, successful SC and AMO that hits RAM is fed, by physical address
(8-byte word), into `mem.coherence.SnoopingSystem` (`CoherenceConfig.DEFAULT`: MESI, 64 sets × 4
ways × 64-byte lines per hart). An AMO counts as one write (a read-for-ownership, `BusRdX` or
`BusUpgr`), as on a real cache. Instruction fetches, device accesses and page-table walks are not
modelled. The model is a statistics side-channel: it never changes what the harts read, it adds no
latency, and its stores carry the value RAM holds after the store. `coherence().stats()` reports
bus reads, read-exclusives, upgrades, invalidations, cache-to-cache transfers (flushes), memory
reads and writebacks; `checkInvariants()` checks single-writer/multiple-reader.

Example, 4 harts each taking an LR/SC spinlock 50 times around a plain load/add/store of a shared
counter (counter on its own line):

| Lock | Quantum | Counter | Invalidations | Cache-to-cache transfers |
|---|---|---|---|---|
| yes | 1 | 200 | 1003 | 601 |
| yes | 64 | 200 | 108 | 73 |
| no | 1 | 50 | 303 | 203 |
| no | 64 | 128 | 26 | 27 |

Without the lock, fine-grained interleaving loses updates (deterministically); with it the count
is always right, and finer interleaving makes the lock line bounce between caches far more often.

## Example programs (tests)

`RiscvMulticoreTest` hand-encodes and checks, for 1, 2, 3, 4 and 8 harts and quanta 1, 2, 7, 64 and
1000:

- **Parallel array sum**: hart h sums elements h, h+n, ...; partial sums are combined with
  `amoadd.w`, a second `amoadd.w` counts finished harts, hart 0 spins until all are done and powers
  off. Four harts finish in fewer guest cycles than one.
- **Spinlock**: LR/SC lock around a non-atomic counter increment; the counter is exactly 50 × n.
  A lock-free variant loses updates at quantum 1.
- **Producer/consumer chain**: hart 0 produces a value and sets the next hart's flag; each hart waits
  on its flag, transforms the value and passes it on; the last hart stores the result.
- Reservation breaking by another hart's store (same granule fails, next granule succeeds),
  inter-processor interrupts through `msip` waking a sleeping hart, and `WFI_IDLE` when all sleep.

## Limits

No PLIC or other devices besides CLINT, UART and syscon; no snapshots or debugger support for the
multicore machine; timing is the functional cycle model of each hart (no cache or coherence
latency); coherence statistics use physical addresses of data accesses only.
