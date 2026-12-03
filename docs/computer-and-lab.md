# Computer tab and Performance Lab (desktop app)

Two full-size tabs of the desktop app (`silicon-app`), opened from the welcome page ("Boot
SiliconOS", "Performance lab") or the **Computer** menu (Shortcut+Shift+B, Shortcut+Shift+L). While
one is open, the window's centre is a tab pane whose first tab, **Circuits**, is the usual circuit
workspace; closing the last of these tabs puts the workspace back on its own.

Classes: `ComputerEngine` (worker) and `ComputerTab` (UI); `LabEngine` (worker), `PerfLabTab` and
`PipelineDiagram` (UI); `Pages` hosts the tabs. As elsewhere in the app, each worker owns its
machines on one background thread and publishes immutable states that the UI polls once per
animation frame; the JavaFX thread never runs or waits for a simulation.

## Computer tab

Boots [SiliconOS](os.md) on the reference `RiscvComputer` (RV32IMA, 64 MiB, 320x240 framebuffer,
10 MHz guest clock).

| Control | Effect |
|---|---|
| Power On | boots the bundled disk (`SiliconOs.buildDisk()`) from scratch |
| Reset | reboots with the disk as the guest left it (files written with `echo > f` survive) |
| Run / Pause | runs or pauses the computer |
| Speed | guest cycles simulated per screen frame, 1 000 to 20 000 000 (166 667 is real time at 60 frames/s); a frame gets at most 12 ms of host time |
| Boot Disk Image... | reads a file (at most 64 MiB) and boots it if it is an SFS image with a kernel and an executable `shell`; otherwise explains what is wrong |
| Save Disk Image... | writes the disk as it is at the current point (rewound or not) |

**Screen.** The framebuffer's displayed page, scaled by the largest whole factor that fits (nearest
neighbour, so pixels stay crisp; below 1x it shrinks to fit). Click it or Tab to it to give it the
keyboard focus (a blue frame shows it). Printable characters are sent as their ASCII codes (pressed
and released), other keys (Enter, Backspace, Tab, Esc, Delete, arrows, Home/End, Page Up/Down,
Insert, Shift, Ctrl, Alt, Meta, F1-F12 except F6) as presses and releases with the keyboard
device's codes. Keys with the platform shortcut modifier stay with the application (menus); **F6**
moves the focus to the terminal. Mouse moves, drags and button presses over the picture go to the
guest mouse in framebuffer pixels, so the `gui` program can be used with the host mouse.

**Terminal.** The guest's serial output (UART). Typing in it sends bytes to the UART (Enter sends
`\n`, Backspace `\b`, Esc `ESC`); bytes wait on the host while the 16-byte receive FIFO is full.
The text is rendered from the UART's output buffer: backspace erases, `ESC[2J` clears, other
escape sequences are dropped, and only the last 64 KiB is shown.

**Status line.** State (Off, Running, Paused, Powered off with the exit code), guest cycles,
retired instructions, guest time (cycles / 10 MHz) and the last message or error.

### Time travel

The computer always runs under a `TimeTravelDebugger` ([debugger.md](debugger.md)) with a checkpoint
every 100 000 instructions and a 192 MiB budget (the first checkpoint is a whole machine, about 77
MiB; later ones share unchanged pages, and old ones are thinned as the budget fills, so far-back
jumps replay longer). Keyboard, mouse and serial input go through the debugger, so the recording is
exact. While **paused**:

- **Step** runs one instruction; **Reverse Step** goes back one instruction.
- **Reverse Continue** goes back to the most recent earlier point where a breakpoint would have
  stopped execution, or to the start of the history. **Breakpoints** are hexadecimal pc values
  (virtual addresses), separated by commas or spaces; Run also stops at them.
- The **Timeline** slider covers the recorded history, from its oldest reachable instruction to the
  newest one executed; moving it (mouse or arrow keys) jumps to that instruction.
- The panel shows the pc and the instruction there (translated with an Sv32 walk of the current page
  table), the history memory in use, and the last 12 retired instructions.

Every display is rendered from machine state after each operation (the framebuffer page and the
UART output buffer, as the debugger documentation recommends), so a rewound point shows exactly the
screen and terminal the guest had then.

Guest input is only delivered while the computer runs; keys, mouse and serial input given while
paused are ignored. Running from a rewound point replays the recorded future (including the input
logged then) until new input arrives, which starts a new timeline and drops the old future.

## Performance Lab tab

A front end for `perf.lab.PerfLab` ([memory-and-performance.md](memory-and-performance.md), §10).

**Workloads.** The bundled SiliconC examples (`fib`, `factorial`, `sort`, `bsearch`, `matmul`,
`strings`, `sieve`, `rle`, `bfs`, `linkedlist`), compiled with `-O1` for bare metal with the
standard library and run from reset to power-off on a 4 MiB `RiscvMachine`; and the SiliconOS
benchmarks (`bench_arith` ... `bench_parallel`), measured on the whole computer from an already
booted shell prompt: the shell reads the command, runs the benchmark (kernel and timer interrupts
included) and then `exit` powers the machine off. Booting is done once per tab and is not measured.

**Configuration.** Pipeline model (in-order 5-stage, in-order superscalar, out-of-order
(experimental)), forwarding, issue width, multiply and divide latency; predictor kind, table
entries, BTB entries; caches on or off, L1I/L1D size and ways, line size, an optional L2, memory
latency; TLB entries. Other values are those of `LabConfig.DEFAULT`. Invalid cache geometries are
reported next to the buttons.

**Run** adds a row to the results, with a `config` column describing the configuration (rows
accumulate while their columns match; **Clear Results** empties them). **Sweep** runs one parameter over fixed values (L1D size 1-64 KiB, L1D
associativity 1-16, every predictor, every pipeline model, forwarding on/off, memory latency
25-400) on top of the configuration and replaces the results with the sweep.

| Page | Contents |
|---|---|
| Results | the guest table (deterministic numbers; see `PerfLab` for the columns), **Export CSV...** / **Export JSON...** (`Table.toCsv()`/`toJson()`), and a bar chart of a chosen numeric column, one bar per row |
| Pipeline Diagram | 24 instructions of the last Run, from the chosen first instruction (0-200 000, default 2 000): pc, disassembly and one cell per cycle (F D X M W, `-` stalled, `*` squashed wrong-path fetch cycles). It comes from a second run under the 5-stage in-order model with the run's forwarding, latencies, predictor and caches, whatever model the Run used, because only that model records stage timings |
| Cache State | every set and way of L1I, L1D and L2 at the end of that second run: tag, dirty flag and recency (0 = most recently used), with valid and dirty counts and the hit rate |
| Host Measurements | wall time, simulated MIPS and heap per run; these vary between runs and are kept apart from the guest table |
| Guest Output | the last lines the last Run's guest printed (e.g. the benchmark's self-check line) |

The lab models single-core, tag-only caches, so lines are valid/invalid and clean/dirty; MESI states
exist only in the multicore coherence model (`mem.coherence`), which the lab does not use.

## Demos

`Launcher --demo computer --frames DIR` boots SiliconOS, runs `hello` and `gui`, moves the mouse
and types in the GUI, then pauses and reverse-steps; `--demo perf-lab` runs `sort`, shows the
pipeline diagram and cache state, then sweeps the L1D size.

## Tests

`ComputerEngineTest` (boot, `ls`, reverse step, jumps that restore the exact terminal and pixels,
reverse continue to a breakpoint, input while paused, disk save/boot/validation, terminal
rendering), `LabEngineTest` (example and SiliconOS runs, pipeline window, cache contents, sweeps,
CSV/JSON export, errors) and `ComputerAndLabUiTest` (the real window: boot from the welcome page,
`ls` through the guest keyboard and `hello` through the terminal, pause and reverse step; a lab run
and CSV export).

## Limitations

- One hart; the time-travel memory budget and checkpoint interval are fixed; watchpoints are not
  offered in the UI.
- Keys typed while the screen has focus follow the guest's keyboard map (ASCII; the kernel applies
  Shift to letters only); the host keyboard layout decides which character a key types.
- Input is ignored while paused rather than queued.
- The pipeline diagram always uses the 5-stage model; the superscalar and out-of-order models do
  not record per-stage timings.
- Lab runs cannot be cancelled; a sweep of the longest SiliconOS benchmark takes several seconds.
