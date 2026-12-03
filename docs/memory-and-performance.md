# Memory hierarchy, coherence and performance models

This document describes the timing and memory models in `silicon-core`:

| Package | Contents |
|---|---|
| `mem.cache` | `Cache`, `CacheConfig`, `ReplacementPolicy`, `CacheHierarchy`, `Tlb`, `Dram`, `MemoryController`, `CachedDevice` |
| `mem.coherence` | `SnoopingSystem` (MESI / MSI with data) |
| `perf.branch` | `BranchPredictor`, `Btb` |
| `perf.pipeline` | `Insn`, `PipelineModel`, `InOrderPipeline`, `SuperscalarPipeline`, `OutOfOrderPipeline` (experimental), `FunctionalUnits`, `StallCause`, `EnergyModel` |
| `perf` | `PerfReport` (JSON / CSV) |

These are **models**, not reproductions of any real chip. "Cycle-accurate" here means exactly this:
each model gives the cycle count its documented rules imply, and the tests check hand-computed cycle
counts against those rules. None of the models has been checked against real hardware or against
another simulator. Where a number is an estimate or an illustrative assumption, it is labelled as one.

All models are deterministic. The only randomness is the `RANDOM` replacement policy, which uses a
`SplittableRandom` with the seed from the configuration (and gets that seed again on `reset()`).

---

## 1. Caches (`mem.cache.Cache`)

**What it is.** A *tag-only* set-associative cache. It records which lines are present, whether
they are dirty and how recently they were used. It holds **no data**: the backing memory always has
the data. So a cache can never change what a program reads. (The coherence model, which does carry
data, is separate. See §6.)

**Geometry** (`CacheConfig`): size, line size and associativity must be positive powers of two, and
the size must hold at least one full set (`size >= line * ways`). The number of sets is
`size / (line * ways)`. Up to 2^26 lines are allowed. Bad geometries throw
`IllegalArgumentException` with a message that names the cache. `latency` must be `>= 0`.

**Addressing.** An access looks up the line that contains its *first* byte. An access that crosses
a line boundary counts as one line access. Index bits come from just above the offset bits, and the
tag is the rest of the address (unsigned shifts).

**Replacement.** An invalid way is always filled first, starting with the lowest-numbered way.
Otherwise:

| Policy | Victim |
|---|---|
| `LRU` | way with the oldest last-use stamp (true LRU) |
| `FIFO` | way with the oldest fill stamp; hits do not refresh |
| `PLRU` | binary tree with `ways-1` bits per set; each access sets the bits on its path to point *away* from the way used, and the victim search follows the bits |
| `RANDOM` | `nextInt(ways)` from the seeded generator |

**Write policies.** Write-back marks a line dirty on a write. Write-through never makes a line
dirty. Write-allocate fills on a write miss. No-write-allocate leaves the cache unchanged on a write
miss.

**Statistics** (`Cache.Stats`): reads, writes, read hits, write hits, fills, evictions, writebacks.
The tests check these relations:
- `hits + misses = accesses`
- `validLines = fills - evictions`
- `writebacks <= evictions`
- write-through caches have no dirty lines and no writebacks
- read-only traffic never makes a line dirty or causes a writeback

**State viewer.** `set(i)` and `lines()` return one `LineState(set, way, valid, dirty, tag, age)`
per way. `age` is the line's recency rank among the valid lines of its set (0 = most recently used),
whatever the policy is. For a PLRU or FIFO cache, `age` therefore shows true recency, not the policy's
internal state.

Textbook checks in the tests: the reference string `1 2 3 4 1 2 5 1 2 3 4 5` with four frames gives
10 FIFO faults and 8 LRU faults (the classic page-replacement numbers). Tree PLRU gives 7, traced by
hand. The sequence `A B C D A E` evicts B under LRU, A under FIFO and C under PLRU.

## 2. Hierarchy (`mem.cache.CacheHierarchy`)

**Structure.** Split L1I and L1D (pass the same `Cache` twice for a unified L1), then any number of
lower levels (normally L2, L3), then a `Memory` timing function (`fixedLatency(n)` or a `Dram`).
Line sizes must not get smaller going down, and a cache may appear only once.

**Inclusion: non-inclusive, non-exclusive (NINE).** A demand miss fills every level it passes
through. An eviction from a lower level does **not** invalidate copies in the levels above (there is
no back-invalidation), so inclusion is not guaranteed.

**Latency (serial look-up).** A demand access returns the sum of the `latency` of every level it
visits, plus the memory latency if it misses in every level:

```
L1 hit:            L1
L1 miss, L2 hit:   L1 + L2
miss everywhere:   L1 + L2 + L3 + memory
```

**Write traffic is buffered.** Dirty-victim writebacks and write-through or no-write-allocate
stores go to the next level through an assumed infinite write buffer. They update that level's state
and statistics but add **no latency** to the access that caused them. A writeback of a whole line
that misses in a write-allocate lower level is allocated without fetching the line from further
down. A partial write (a write-through store, for example) that misses there does fetch the line.

**Statistics:** demand accesses, total and average latency, and main-memory line reads and writes.

**Exact or estimated:** the hit/miss/eviction behaviour and the latency sums are exact for this
model. Real hierarchies overlap look-ups, have MSHRs and limited write buffers, and charge for
critical-word-first fills. None of that is modelled.

## 3. TLB (`mem.cache.Tlb`)

A `Cache` of page numbers: entries and associativity are powers of two, line size = page size, with
a configurable policy and seed. `access(vaddr)` returns 0 on a hit and a fixed `missPenalty` on a
miss. It models hit and miss behaviour only. Page walks, ASIDs, permissions and multiple page sizes
are not modelled. The TLB is not connected to the pipelines because the trace contains only one
address space with no translation information. The performance lab (§10) uses it.

## 4. `CachedDevice`

A `Device` decorator that times every read and write of a wrapped device (for example `Ram`)
through a `CacheHierarchy`, and adds up the latency in `memoryCycles()`. Data always comes from the
wrapped device. A property test checks that reads through it always equal reads from a plain `Ram`
that received the same writes. `Device` cannot tell instruction fetches from loads, so every access
counts as a data access.

## 5. DRAM and memory controller

**`Dram`.** Each bank has a row buffer, under an **open-page** policy: a row stays open until a
different row in the same bank is needed. Address mapping is `[row | bank | column]`, where the
column is the offset within a row, so consecutive row-sized chunks rotate across banks. Timings are
given in **CPU cycles**:

| Outcome | Latency |
|---|---|
| row hit | tCAS + tBurst |
| bank closed (empty) | tRCD + tCAS + tBurst |
| row conflict | tRP + tRCD + tCAS + tBurst |

`Config.DDR4_LIKE = (16 banks, 8 KiB rows, tCAS = tRCD = tRP = 42, tBurst = 10)` is an
**illustrative assumption**: a DDR4-2400-class part (CL ≈ tRCD ≈ tRP ≈ 14 ns, an 8-beat burst of
≈ 3.3 ns) seen from a 3 GHz core. It does not come from a specific datasheet.

Not modelled: refresh, tRAS/tRC/tFAW/tRRD/tWTR, read/write bus turnaround, ranks and channels,
power-down, and a closed-page policy.

**`MemoryController`.** A single channel over a `Dram`, given a list of `Request(address, write,
arrival)`. It serves **one request at a time**, so there is no bank-level parallelism, and the queue
is unbounded.
- **FCFS:** serve the oldest request that has arrived.
- **FR-FCFS:** serve the oldest request that hits an open row, otherwise the oldest request. There
  is no starvation cap.

Each `Completion` records start, finish, row outcome and latency (queueing plus service). The
controller is a separate tool for the lab. `CacheHierarchy` uses `Dram` directly, because its
accesses block and never queue.

## 6. Coherence (`mem.coherence.SnoopingSystem`)

**Model.** N cores, each with a private write-back cache that uses LRU replacement. A configurable
number of sets (a power of two), ways and line size (a power of two, at least 8). Caches carry real
data as 64-bit words, and accesses must be 8-byte aligned. One **atomic snooping bus**: every access,
including its bus transaction and snoop responses, finishes before the next access starts.

**Consistency model.** Because every operation is atomic and runs in the order it is issued, any
interleaving of per-core operations is **sequentially consistent**: every read returns the most
recent write to that address in the modelled interleaving. A property test checks this against a
reference map over random 4-core interleavings, for both protocols and with eviction pressure.
Store buffers, out-of-order memory operations and transient states are not modelled. This is a
protocol model, not a timing model, and bus transactions have no latency.

**MESI transitions** (MSI is the same without E: a read miss always fills S):

| Event at requester | Bus | Requester | Other copies |
|---|---|---|---|
| read hit (M/E/S) | – | unchanged | – |
| read miss | BusRd | E if no other copy (MESI), else S | M → Flush, then S; E → S |
| write hit in M | – | M | – |
| write hit in E | – (silent) | M | – |
| write hit in S | BusUpgr | M | S → I |
| write miss | BusRdX | M | M → Flush, then I; E/S → I |
| evict M | writeback | – | – |
| evict E/S | – (silent) | – | – |

A Flush supplies the line to the requester (counted as a cache-to-cache transfer) **and** updates
memory. Clean copies never supply data: memory does.

**Statistics:** reads, writes, hits (accesses that found the line valid, including S write hits that
needed BusUpgr), BusRd, BusRdX, BusUpgr, flushes, invalidations (copies invalidated),
cache-to-cache transfers, memory line reads and writebacks.

**Invariants** (`checkInvariants()`, run after every operation in the property tests):
- Single-writer/multiple-reader: at most one M or E copy of a line, and no other valid copy while
  one exists.
- No E state under MSI.
- Every clean (S or E) copy equals memory.

## 7. Pipeline timing models (`perf.pipeline`)

### Common front end (`PipelineModel`)

The models are trace-driven. A model is an `ExecutionListener` and consumes `Retired(pc, raw,
nextPc, memAddr, memSize, memWrite)` records. It decodes from `raw` only the fields it needs
(`Insn`): opcode class, rd/rs1/rs2 and the branch or JAL target. RV32/RV64 I, M and A encodings are
recognised.

**Decoding limitation:** compressed (16-bit) instructions and unknown opcodes, including FENCE and
floating point, decode as `OTHER` with no register dependencies. `x0` never creates a dependency.

The trace holds **only the correct path**, so wrong-path fetch is modelled as **bubbles**: after a
redirect, the next correct-path instruction is fetched later. Each control transfer is put into one
of these classes:

| Class | When |
|---|---|
| `NONE` | sequential, as predicted |
| `TAKEN` | taken, and the BTB gave the right target at fetch (a branch also needs a taken prediction) |
| `DECODE` | a taken JAL without a correct BTB target, or a correctly predicted taken branch without a correct BTB target (the target is computed at decode) |
| `RESOLVE` | wrong direction, an indirect JALR without a correct BTB target, or a trap or other discontinuity (`nextPc != pc + length` on a non-control instruction) |

A branch predicted taken but whose BTB has no entry uses the fall-through at fetch, then the decode
target. If the branch turns out not taken, the cost is a `RESOLVE` redirect. The BTB is looked up
only for control instructions (as if pre-decoded) and is updated with the target of every taken
transfer. The predictor is updated with every conditional branch.

**Cache hook-up (optional).** With a `CacheHierarchy`, each instruction does one FETCH access at
its PC, and each instruction with `memSize > 0` does one READ or WRITE access at `memAddr`. A stage
normally takes one cycle, so the stall is `latency - 1` cycles. An L1 latency of 1 therefore costs
nothing extra on a hit.

### Five-stage in-order (`InOrderPipeline`)

IF ID EX MEM WB, one instruction per stage. The first instruction is fetched in cycle 0, so `n`
instructions with no hazards take `n + 4` cycles. The model is computed per instruction: instruction
*i* enters stage *s* at the earliest cycle that satisfies all of these:

- it left stage *s-1* (the stage start plus the stage's duration);
- the previous instruction has left stage *s* (in-order, one instruction per stage);
- the hazards below.

| Rule | Model |
|---|---|
| Register file | write in the first half of WB, read in the second half of ID |
| Forwarding on | ALU/MUL/DIV/JAL/JALR results are available to EX in the cycle after their EX ends; load results one cycle later. Load-use stall = 1. Back-to-back ALU = 0 |
| Forwarding off | a consumer's EX starts no earlier than producer WB + 1, so a dependent instruction right after its producer stalls 2 |
| Operands needed | at EX for every instruction, including store data. With forwarding and resolution in ID, branches and JALR need them in ID (ALU→branch stall 1, load→branch stall 2) |
| Branch resolution | `ID`, `EX` (default) or `MEM`; a `RESOLVE` redirect fetches the next instruction in the cycle after that stage ends: penalty 1 / 2 / 3 bubbles |
| `DECODE` redirect | 1 bubble |
| Multiply/divide | occupy EX for `mulLatency` / `divLatency` cycles, not pipelined |
| Unified memory port | IF cannot overlap the MEM cycles of an older load or store; the fetch waits |
| Caches | IF and MEM last 1 + stall cycles (blocking) |

**Stall attribution.** An instruction's new stall cycles are how much later its WB comes than the
previous instruction's WB + 1. The model walks back from WB through the stages that the instruction's
own progress bound. Extra cycles it spent in IF, EX and MEM are charged to `ICACHE`, `MUL_DIV` and
`DCACHE`. The rest goes to the hazard that bound the first stage *not* bound by its own progress:
`RAW`, `LOAD_USE`, `CONTROL` or `STRUCTURAL`. A property test checks, on random traces under random
configurations, that `cycles = n + 4 + sum of stall cycles`.

**Pipeline diagram.** `timings()` keeps the first `diagramLimit` instructions as `Timing(pc, raw,
kind, fetchCycle, stages, squashedBefore)`. `stages` has one character per cycle starting at
`fetchCycle`: `F D X M W` while the instruction is working in a stage, and `-` while it is stalled
there. Examples: `FD-XMW` is a load-use stall; `FDXXXXMW` is a 4-cycle multiply. `squashedBefore`
counts the wrong-path fetch cycles flushed just before this instruction. `diagram()` renders the
timings as text, with squashed cycles shown as `*`.

### N-wide in-order superscalar (`SuperscalarPipeline`)

This is a more abstract, issue-centred model than the 5-stage one:
- Instructions issue in program order, at most `width` per cycle, within the `FunctionalUnits`
  limits. ALU, memory and multiply units are pipelined. Dividers are busy for their whole latency.
- Bypassing is full: a consumer may issue `latency` cycles after its producer issued. Defaults: ALU
  1, load 2, store 1, multiply 3, divide 20.
- The first instruction issues in cycle `frontEndDepth` (default 2), and cycles = last result + 1
  (one writeback cycle). With width 1 and no hazards that is `n + 3` cycles, because there is no MEM
  stage for ALU operations, so the result is not identical to the 5-stage model.
- `TAKEN` ends the issue group (counted as `CONTROL`), `DECODE` costs one bubble, and `RESOLVE`
  restarts issue `frontEndDepth` cycles after the branch's result. With width 1 that is the same
  two bubbles as the 5-stage model resolving in EX.
- A data-cache stall blocks all later issue. An I-cache stall delays its own instruction.
- Stall cycles count how far each instruction's issue slipped past the earliest cycle that in-order
  issue and the width allowed, by cause. Unlike the 5-stage model, these do not add up to the total
  cycle count.

### Out-of-order (`OutOfOrderPipeline`) — EXPERIMENTAL

This is a Tomasulo/ROB-style model, computed per instruction with a per-cycle reservation table
rather than simulated cycle by cycle:
- **Dispatch:** in order, `width` per cycle, from cycle `frontEndDepth`. It needs a free ROB entry,
  which frees the cycle after that instruction commits, and a free window entry, which frees the
  cycle after that instruction issues.
- **Renaming** removes WAR and WAW hazards.
- **Issue:** the earliest cycle after dispatch when the sources are ready, a unit is free and fewer
  than `width` instructions issued that cycle. Older instructions are reserved first, which gives
  oldest-first selection.
- **Commit:** in order, `width` per cycle, no earlier than the result cycle.
- **Memory:** disambiguation is perfect, and D-cache misses are non-blocking with unlimited MSHRs
  (they only lengthen the load).
- **Redirects:** `RESOLVE` restarts dispatch `frontEndDepth` cycles after the branch result.
  Wrong-path resource use is not modelled.
- **Stalls** count dispatch delays: `CONTROL`, `ICACHE`, `ROB_FULL`, `WINDOW_FULL`.

The model's results follow from these rules, and the tests check hand-computed cases: independent
divides overlapping, and ROB and window limits. It is labelled experimental because the rules are
simplified: there is no load/store queue, no replay, no register-file port limits, and issue width
equals dispatch and commit width. Its numbers should not be read as predictions for a real
out-of-order core.

### Branch predictors (`perf.branch`)

| Predictor | Rule |
|---|---|
| static not-taken | always predicts not taken |
| static BTFN | predicts taken if the target is at or before the PC |
| 1-bit | last outcome per entry (initially not taken) |
| 2-bit | saturating counter, initially weakly not taken (1); predicts taken at 2 or above |
| gshare | 2-bit counters indexed by `(pc >>> 2) XOR history`, with 2^historyBits entries (McFarling) |

Tables are indexed by `pc >>> 2`, so with compressed code two branches 2 bytes apart share an
entry. The `Btb` is direct-mapped with full-PC tags. Accuracy counts conditional branches only. The
report's `redirects` counts every `DECODE` and `RESOLVE` redirect, jumps included.

Tests check exact misprediction counts:
- A 10-iteration loop run 5 times: not-taken 45, BTFN 5, 1-bit 10, 2-bit 6.
- Alternating outcomes: 100 % wrong for 1-bit and 2-bit, learned by gshare.
- gshare(12) predicts the loop exit after warm-up, but gshare(8) cannot.

## 8. Energy estimate (`EnergyModel`)

Energy = Σ(events × coefficient), split into: core (per instruction class, plus a per-instruction
overhead), L1, L2, L3 (and deeper levels), DRAM line accesses, and static energy (cycles ×
leakage).

L1 counts L1I plus L1D accesses. L2 is the first level below L1, and L3 is everything deeper.
Without a hierarchy, every fetch and every memory operation counts as one L1 access, and there are
no L2 or DRAM accesses.

Default coefficients, `EnergyModel.HOROWITZ_45NM`, in picojoules:

| Event | pJ | Source |
|---|---|---|
| ALU op (also branches, jumps, other) | 0.1 | Horowitz 2014: 32-bit integer add, 45 nm |
| multiply | 3.1 | Horowitz 2014: 32-bit integer multiply |
| divide | 31 | **illustrative**: 10 × multiply, not from the source |
| load/store address generation | 0.1 | treated as an add |
| per-instruction overhead | 45 | Horowitz 2014 reports ~70 pJ per instruction on a simple core, of which ~25 pJ is the I-cache; the I-cache part is charged separately as L1 |
| L1 access | 20 | Horowitz 2014: 32 KiB SRAM, 64-bit read |
| L2 access | 100 | Horowitz 2014: 1 MiB SRAM, 64-bit read |
| L3 access | 300 | **illustrative** extrapolation |
| DRAM line access | 2000 | **illustrative**: Horowitz gives 1.3–2.6 nJ per 64-bit DRAM access; a full-line cost is not derived |
| static per cycle | 0 | not modelled |

Source: M. Horowitz, "Computing's energy problem (and what we can do about it)", ISSCC 2014. These
values were taken from memory of that paper and not re-checked in this work; check them before
relying on them.

The numbers are 45 nm order-of-magnitude values. Cache costs are charged per access, not per line or
per byte. Writebacks to memory count as DRAM accesses. Clock-tree, interconnect and voltage/frequency
effects are not modelled. Treat the result as a relative comparison between configurations, not as
an absolute power figure.

## 9. Performance report (`perf.PerfReport`)

`PipelineModel.report()` (or `report(EnergyModel)`) returns:
- model name, cycles, instructions, IPC and CPI (0 when undefined);
- instruction mix and stall cycles by cause (every `StallCause`, in enum order);
- branch statistics: predictor, conditional branches, mispredictions, accuracy, redirects;
- per-level cache statistics;
- memory statistics, or null without a hierarchy: accesses, total and average latency, main-memory
  reads and writes;
- functional-unit utilisation (superscalar and out-of-order): busy unit-cycles over available
  unit-cycles;
- energy breakdown.

`toJson()` is Gson pretty-printed JSON of the record. `toCsv()` gives two columns, `metric,value`,
with dotted names such as `stall.LOAD_USE` and `cache.L1D.hitRate`. Doubles are formatted with
`%.6g` (Locale.ROOT), and values containing commas are quoted.

Give each model its own predictor, BTB and hierarchy: they are trained and counted as the model
consumes the trace.

## 10. Performance lab (`perf.lab`)

`PerfLab.run(program, LabConfig)` builds a fresh `RiscvMachine` from a `Supplier` (so every run
starts from the same state), attaches one timing model as an `ExecutionListener`, runs the program
functionally (up to `maxSteps`) and returns a `Result`:

- **Guest results** (deterministic: same program and configuration, same numbers): the model's
  `PerfReport` (IPC/CPI, instruction mix, stalls by cause, branch statistics, per-level cache
  hits/misses, memory accesses and average latency, FU utilization, energy estimate), TLB hit/miss
  statistics, TLB stall cycles, `totalCycles` and `guestSeconds = totalCycles / clockHz`.
- **Host measurements** (`Host`, vary from run to run): wall time of the run, simulated
  instructions per host second, JVM heap in use afterwards. They are never mixed into guest numbers.

`LabConfig` groups what can be varied: `Core` (in-order, superscalar or out-of-order model;
forwarding for the in-order model; multiply/divide latency; issue width), `Branch` (predictor kind
and size, BTB entries), `Memory` (L1I/L1D/L2 `CacheConfig`s or none, main-memory latency, TLB
entries/ways/miss penalty) and the guest clock. `LabConfig.DEFAULT` documents the defaults.

The TLB is one unified 4 KiB-page TLB looked up with the virtual pc of every instruction and the
virtual address of every data access; each miss adds its fixed penalty to `totalCycles`, assuming a
blocking walk that nothing overlaps. Pipeline cycles themselves come from the trace-driven models
above (wrong paths are bubbles, caches are tag-only).

`PerfLab.sweep(program, base, axes)` runs the cartesian product of `Axis` values (the first axis
varies slowest). Each axis has a name, values and a function applying a value to a config, so any
field can be swept (L1 size × associativity, predictor kinds, forwarding on/off, models...). The
`SweepResult` holds a guest `Table` (axis columns, then model, stop reason, instructions, cycles,
IPC, CPI, guest seconds, stall cycles, branch accuracy and mispredictions, L1I/L1D/L2 hit rates,
memory accesses and average latency, TLB hit rate and stall cycles, energy) and a separate host
`Table` (axis columns, wall milliseconds, host MIPS, heap MiB), each exportable with `toCsv()` and
`toJson()`; missing values are empty cells or JSON null.

Tests (`PerfLabTest`) use hand-encoded loops with known answers: strided walks give exactly one L1D
miss per line touched; a counted loop gives exactly n-1 mispredictions for static not-taken and 2
for BTFN, one-bit and two-bit; a 4 KiB array walked twice fits an 8 KiB L1D and thrashes a 1 KiB
one; turning forwarding off slows the in-order model only; TLB misses equal the pages touched;
sweeps repeated give identical guest tables. Only single-hart `RiscvMachine` programs are supported
(not `RiscvMulticore`).

## 11. Verification status

**Verified by tests:**
- textbook cache sequences per policy and stat conservation;
- hierarchy latency sums and write propagation;
- DRAM outcomes;
- FCFS vs FR-FCFS ordering;
- coherence transitions, SWMR and SC data correctness on random interleavings;
- predictor misprediction counts;
- exact cycle counts for each pipeline rule above;
- complete stall attribution in the 5-stage model;
- determinism of every model.

**Not verified:** agreement with real hardware, RTL or other simulators; the energy coefficients
(see §8); behaviour on real program traces from the RISC-V CPU, which did not exist when these
models were written.
