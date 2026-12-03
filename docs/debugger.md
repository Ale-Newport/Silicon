# Snapshots and the time-travel debugger

Packages `io.github.alenewport.silicon.machine` (state contract), `cpu.riscv` (machine snapshots)
and `io.github.alenewport.silicon.debug` (debugger).

## 1. Machine state capture

`machine.Stateful` is the whole contract: `saveState(previous)` returns an opaque, immutable
`Stateful.State`; `restoreState(state)` puts it back. A state may be restored any number of times
and only into the object that saved it (or one configured identically; sizes and XLEN are checked,
a foreign state is an `IllegalArgumentException`). `State.bytesExcluding(a, b)` estimates the heap
bytes a state holds that it does not share with states `a` and `b`; budgets use it.

What each part saves:

| Part | State |
|---|---|
| `RiscvCpu` | x1..x31, pc, privilege, every CSR field (including the counter offsets and the hardware-driven mip bits), WFI and halted flags, LR reservation, cycle and instret counters, and the TLB contents and hit/miss counters |
| `Ram` | all bytes, as 4 KiB pages |
| CLINT | mtime, mtimecmp, msip, timer level (restoring re-drives both interrupt wires) |
| UART | rx FIFO, registers, overrun flag, the output buffer and the dropped-byte count |
| syscon | powered-off flag and exit code |
| PLIC | priorities, enables, thresholds, claims in flight, line levels |
| keyboard, mouse | event FIFO and overflow flag, interrupt enable; mouse position and buttons |
| block device | registers, the in-flight command and its remaining latency, and the disk contents |
| RTC | counter, epoch, period timer, latched high word, status, control |
| framebuffer | both pixel pages, front/requested page, vsync counter and phase, status, control |
| GPU | VRAM, all registers, ring head/tail, unspent time credit, statistics and render state (target, depth, texture, viewport, matrices, constants, bound shader) |

`RiscvMachine.snapshot()/restore()` and `RiscvComputer.snapshot()/restore()` combine these.
Breakpoints, tick hooks, listeners, the UART transmit listener and other wiring are not state.

**The TLB is saved, not flushed.** A flushed TLB would be architecturally allowed, but a guest that
edits a page table without `sfence.vma` could then see a different translation after a restore
than it saw originally, and the hit/miss counters would differ. Saving 64 entries is cheap and
makes replay exact.

**Incremental snapshots.** `machine.PageSnapshot` stores a `byte[]`/`int[]` as 4 KiB pages. Passing
the previous snapshot (`snapshot(previous)`) reuses its page objects for unchanged pages, so every
snapshot is complete on its own but a history costs only the pages that changed. RAM knows which
pages changed from its dirty-page bits (valid when `previous` is the state RAM last saved or
restored; otherwise it compares contents). Framebuffer, VRAM and the UART output buffer compare
page contents. The disk carries a version number that changes on every write, so an unwritten disk
is shared without comparing. Saving consumes RAM's dirty set: do not call `Ram.takeDirtyPages`
while taking snapshots. Writes made through `Ram.data()` bypass dirty tracking; use `Ram.load` or
the bus.

## 2. The time-travel debugger

`TimeTravelDebugger` wraps a `RiscvComputer` or a plain `RiscvMachine`. All execution goes through
it, one machine step at a time (`run(1)`), so recording and replay take exactly the same steps.

### Positions

The user-facing coordinate is `instret`, the number of retired instructions. Several step
boundaries can have the same `instret` (a trap entry and WFI waits retire nothing), so internally
positions are the hart's cycle counter, which grows by at least one on every step.
`goTo(n)` lands on the **earliest** boundary with `instret == n`, i.e. right after the n-th
instruction retired, before any trap that follows it. `stepInstruction()` stops at the same kind of
boundary, so `reverseStep(1)` followed by `stepInstruction()` returns to the same `instret`.

### Checkpoints and replay

A checkpoint (a complete machine snapshot sharing pages with the previous checkpoint) is taken when
construction starts and then whenever at least `checkpointInterval` instructions retired since the
newest checkpoint and execution has moved beyond it. Going to an earlier point restores the newest
checkpoint before it and steps forward. Moving forward inside the recorded history replays: logged
input is delivered at its recorded instants.

### Host input log

Host input must enter through the debugger: `pressKey`, `releaseKey`, `moveMouse`,
`pressMouseButton`, `releaseMouseButton` and `uartReceive` (the last works on a plain machine
too). Each is applied immediately and logged with the cycle count (and instret) of the boundary it
was delivered at; on replay it is applied at the same boundary, before the next step, in the same
order. A UART byte offered while the receive FIFO is full is logged too and refused again on
replay. Input given directly to the devices bypasses the log and breaks exact replay.

Other host changes (registers, memory, CSRs, device registers) go through `edit(Runnable)`. The
change is made and a checkpoint is taken right after it; replay that reaches that boundary
switches to the edited state. Edit checkpoints are never thinned (they hold information found
nowhere else) until history start passes them.

**Branching.** Input or an edit given while the machine is at an earlier point discards the
recorded future: checkpoints after the point and input not yet delivered are dropped, and a new
timeline is recorded from there.

### Breakpoints, watchpoints and stepping

- **Breakpoints** are pc values (virtual addresses when translation is on). `resume` stops at a boundary whose pc is a breakpoint,
  except when the last step neither changed the pc nor retired an instruction (an idle WFI wait),
  and never at the boundary it started from.
- **Watchpoints** are physical address ranges with READ, WRITE or READ_WRITE. They see the hart's
  data accesses through `RiscvCpu.MemoryObserver` (loads, stores, LR, successful SC, both halves of
  an AMO), not instruction fetches or page-table walks, and not device DMA (block device, GPU
  present). Execution stops after the accessing instruction; the `Stop` carries the address, size,
  direction and the instruction's pc.
- `resume(maxSteps)`; `stepInstruction()`; `stepOver()` (a `jal`/`jalr` that links `ra` or `t0` is
  a call: run until the matching return); `stepOut()` (run until a `ret` — `jalr x0` through `ra`
  or `t0` — leaves the current call depth). Call depth is counted from retired instructions, so
  code that returns without `ret` (longjmp, trap handlers that switch stacks) confuses it.
  Breakpoints and watchpoints stop these operations too.
- `goTo(instret)` and `reverseStep(n)` ignore breakpoints.
- `reverseContinue()` finds the most recent earlier boundary where `resume` would have stopped for
  a breakpoint or watchpoint, by replaying the checkpoint segments before the current point from
  newest to oldest, and goes there. With no hit it stops at the oldest checkpoint
  (`START_OF_HISTORY`).
- Every operation stops with `HALTED` when the hart halts, `IDLE` when it waits in WFI with nothing
  inside the machine able to wake it, and `LIMIT` after `operationStepLimit` steps.

### Traces

- **Instruction trace**: a ring of the last `traceCapacity` retired instructions — instret, cycles,
  pc, raw bits, destination register and the value written to it, and the data address, size and
  direction.
- **Trap trace**: a ring of trap entries and MRET/SRET returns (`RiscvCpu.TrapEvent`: interrupt or
  exception, cause, epc, tval, privilege before and after, target pc), from `RiscvCpu.TrapListener`.

Both follow the current point: going back drops entries after it, and replay records them again. An
entry older than the checkpoint a rewind restored may have been overwritten by later execution, so
after rewinding the trace can hold fewer entries than its capacity. A separate register/memory change
log was not added; the instruction trace already records each register write and data access.

### Memory budget

`bytesUsed()` is checkpoint memory (each shared page counted once: pages are only ever shared
between neighbouring checkpoints, so removing one frees exactly the pages neither neighbour holds),
64 bytes per logged input and a fixed estimate for the two trace rings. After every checkpoint or
input the debugger evicts checkpoints until it is within `memoryBudget`: it removes the middle
checkpoint whose removal leaves the smallest gap relative to its age, so spacing grows with age and
recent history stays cheap to reach. When only edit checkpoints and the two ends are left, the
oldest goes, history start moves forward and input older than the new oldest checkpoint is dropped.
The newest checkpoint is always kept, so a budget smaller than one snapshot is exceeded (it is a
soft bound in that case). Byte counts are estimates of payload; JVM object headers and the
checkpoint list itself are approximated.

### What rewinds and what does not

Everything in the machine rewinds with it: RAM, devices, the UART output buffer, framebuffer pixels,
VRAM and disk contents. Host-side effects do not: text a terminal already displayed, a frame already
shown, a disk image the host already saved to a file. Hosts should render the terminal from
`Uart.output()` and the display from `Framebuffer.frame()` after every debugger operation instead of
streaming from the UART transmit listener, which fires again for each replayed byte. `takeOutput()`
clears the buffer and is a state change the debugger does not know about; use `output()` while
debugging.

### Determinism and precision

Replay is exact because every device is driven only by guest cycles, input enters at recorded
boundaries and nothing reads host time. Tests record state hashes (`StateHash`: registers, CSRs,
counters, RAM, UART output, pixels, VRAM, disk, device registers) at many points of runs with
keyboard, mouse and UART input, then jump around in random order and compare hashes and UART
output. `StateHash` covers what can be observed without side effects; internal latches such as the
GPU's time credit are not hashed directly but would show up in later observable state. GPU parallel
mode produces the same results as sequential mode, so it does not affect replay.

Known limits: one hart (a multicore debugger is not provided); memory is accounted approximately;
`reverseContinue` cost grows with the distance to the previous hit; every restore copies all of
RAM, VRAM, pixels and the disk image (pages are shared in storage, not skipped on restore).
