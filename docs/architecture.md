# Silicon architecture

Silicon is split into a UI-free simulation library and thin front ends. Everything that
computes — logic simulation, processors, toolchains, devices, analysis — lives in
`silicon-core` and is usable as a Java library, from the `silicon` CLI, or from the desktop app.

```mermaid
flowchart LR
    subgraph core[silicon-core]
        logic[logic<br/>four-state values, nets,<br/>event simulator, parts]
        schematic[schematic<br/>sheets, part library,<br/>elaborator, .silicon files]
        hdl[hdl<br/>Verilog subset]
        isa[isa<br/>ISA designer + 4/8/16-bit CPUs]
        riscv[cpu.riscv<br/>RV32/RV64 IMA, privilege, MMU]
        asm[asm / elf<br/>assembler, linker, ELF]
        cc[cc<br/>SiliconC compiler]
        mem[mem<br/>bus, RAM, caches, coherence]
        dev[dev / gpu<br/>devices, virtual GPU]
        perf[perf<br/>pipeline + performance models,<br/>performance lab]
        debug[debug<br/>time-travel debugger]
        os[os<br/>SiliconOS build + SFS disks]
    end
    cli[silicon-cli] --> core
    app[silicon-app<br/>JavaFX] --> core
    bench[silicon-bench<br/>JMH] --> core
    schematic --> logic
    hdl --> logic
    hdl --> schematic
    isa --> logic
    riscv --> mem
    dev --> mem
    cc -->|assembly text| asm
    asm -->|images| riscv
    perf -->|retired-instruction trace| riscv
    debug -->|snapshots + replay| riscv
    os -->|compiles with| cc
    os -->|boots on| riscv
```

## Design rules

- **The UI never owns simulation state.** The app drives core objects from a single simulation
  worker thread and renders published, immutable values.
- **Determinism.** The logic engine orders events by (time, insertion sequence); processors and
  devices advance only by guest cycles. Host wall-clock time never influences guest-visible
  behaviour, which makes replay and reverse stepping exact.
- **Untrusted inputs.** Project files, HDL, assembly, SiliconC, ELF files and disk images are
  validated with bounded sizes and execution budgets; guest code has no path to host files or the
  network.
- **Honest abstraction levels.** Gate-level (event-driven, per-component delays), RTL (behavioural
  components, delta-cycle semantics), compiled cycle mode (levelized, zero-delay, synchronous
  designs only), instruction-level CPUs, and trace-driven microarchitecture timing models. Each
  document in `docs/` states what precision its model provides.

## Logic engine (`logic`)

`Value` packs up to 64 four-state bits into two `long` planes. A `Netlist` is a flat graph of
`Net`s (each with drivers and fan-out) and `Component`s. The `Simulator` keeps a priority queue of
timed driver updates. At each time step it applies all updates, re-resolves the affected nets
(wired resolution: Z yields, conflicts give X) and evaluates every component whose inputs changed
exactly once, in id order. Zero-delay outputs create further delta cycles at the same time; a
step needing more than the configured bound of delta cycles is reported as a non-converging
combinational loop instead of hanging. `snapshot()`/`restore()` capture the full state for time
travel.

## Schematics (`schematic`)

The editor document is geometric: `Part`s sit on a grid and `Wire`s are axis-aligned segments.
The `Elaborator` derives connectivity with a union-find over coinciding points (T-junctions join,
crossings do not, tunnels join by label), flattens subcircuits with hierarchical names and keeps,
for every sheet instance, the net of each wire so the editor can colour live values. Part types
are registered in a `PartLibrary`; the editor's palette lists whatever is registered.

## Processors and platforms

- `cpu.riscv`: an instruction-level RV32/RV64 IMA + Zicsr/Zifencei hart with M/S/U privilege,
  Sv32/Sv39 and a TLB (`docs/riscv.md`). `RiscvMachine` adds RAM, CLINT, UART and a power-off
  device; `RiscvComputer` adds a PLIC, keyboard, mouse, DMA disk, RTC, framebuffer and the
  virtual GPU (`docs/devices.md`, `docs/gpu.md`).
- `mem.cache`, `mem.coherence`, `perf`: caches, DRAM, MESI coherence and trace-driven pipeline,
  superscalar and out-of-order timing models that consume the retired-instruction stream of any
  CPU (`docs/memory-and-performance.md`).
- `cpu.riscv.multicore`: a deterministic 1–8 hart machine (round-robin with a quantum) with MESI
  coherence statistics (`docs/multicore.md`).
- `debug`: a record-and-replay time-travel debugger over `RiscvMachine`/`RiscvComputer` snapshots
  (`docs/debugger.md`); `perf.lab` runs workloads under chosen timing models and exports tables.
- `asm`, `elf`: the RISC-V assembler, disassembler, ELF reader/writer, linker and loader
  (`docs/assembler.md`).
- `hdl`: the Verilog subset — parser, simulation, schematic translation and export (`docs/hdl.md`).
- `isa`: the ISA designer, its assembler and the bundled teaching CPUs (`docs/isa-designer.md`).
- `cc`: the SiliconC compiler (front end, IR, optimizer, RV32IM code generator;
  `docs/siliconc.md`).
- `os`: SiliconOS, a small operating system for the RISC-V computer (firmware, Sv32 kernel,
  shell, GUI and benchmarks written in SiliconC), its build pipeline and the SFS disk format
  (`docs/os.md`).

## Desktop app (`silicon-app`)

Each part of the app runs its core objects on one worker thread of its own and publishes
immutable frames that the JavaFX thread renders:

- `SimEngine` simulates the circuit being edited; `Document` and `UndoStack` hold the project as
  JSON states, and `Recovery` autosaves it for crash recovery.
- `ProgramEngine` builds and runs programs from the code workspace (assembly, SiliconC, ISA
  assembly, Verilog testbenches) under an instruction budget, for the console and the CPU view.
- `ComputerEngine` runs SiliconOS on the full computer through the time-travel debugger, for the
  Computer tab.
- `LabEngine` runs Performance Lab workloads and sweeps.
- `Challenges` checks learning-path solutions by simulating them against every input combination
  or a clocked script.

See `docs/app.md` and `docs/computer-and-lab.md`.

## File formats

- `.silicon` project files: JSON, `"format": "silicon-project"`, integer `version` (currently 1).
  Readers reject newer versions with a clear message; saving is atomic and keeps a `.bak`.
- VCD waveform export (IEEE 1364) from the CLI and the app.
- SFS disk images: see `os/SfsImage.java` for the exact layout.
