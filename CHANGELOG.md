# Changelog

All notable changes to Silicon are recorded here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/). Before 1.0, minor versions may change file formats and
APIs.

## [0.1.0] - 2026-12-03

The first public release.

### Digital logic

- Deterministic four-state (0/1/X/Z) discrete-event simulator with propagation delays, buses up to
  64 bits, wired resolution, and switch-level MOSFETs with pull resistors.
- Gates, routing parts (mux, demux, decoder, priority encoder, splitter, joiner, extender),
  arithmetic parts, an n-bit ALU with flags, latches, flip-flops, counters, shift registers, RAM
  and ROM, LEDs and seven-segment displays.
- Hierarchical circuit definitions, a compiled cycle-based mode for synchronous designs,
  simulation-based equivalence checking, timing analysis, net reports, and VCD export.
- A versioned project file format with atomic saving.

### Desktop application

- JavaFX editor with a welcome screen, example gallery, part palette, wiring with auto-routing,
  subcircuits, inspector, live values, diagnostics, timing diagram, undo/redo, autosave and crash
  recovery.
- A code workspace for RISC-V assembly, SiliconC, ISA assembly and Verilog, with highlighting,
  build messages that jump to the line, a console, and a CPU view with registers, disassembly,
  breakpoints and memory.
- A Computer tab that boots SiliconOS with a screen, keyboard, mouse and serial terminal, and lets
  you step backwards through the recorded run.
- A Performance Lab tab: run SiliconC examples and SiliconOS benchmarks on configurable pipeline,
  predictor and cache models, sweep a parameter, chart and export the results, and view the
  pipeline diagram and cache contents.
- A learning path of twelve checked challenges, from gates to small programs, with reference
  solutions.
- A scripted demo mode that records PNG frames, and end-to-end TestFX tests.

### CPUs and computers

- An ISA designer with JSON schemas, a semantics compiler, a generic core, and a schema-driven
  assembler and disassembler. Three bundled teaching CPUs: Nibble-4 (also built gate by gate and
  checked in lock-step), Byte-8 and Word-16.
- An RV32/RV64 IMA + Zicsr/Zifencei hart with M/S/U modes, traps and delegation, interrupts,
  Sv32/Sv39 paging and a TLB. It passes the official riscv-tests (rv32/rv64 ui, um, ua; see
  `docs/riscv.md` for the `ma_data` case) and is cross-checked against Unicorn.
- A complete reference computer: PLIC, CLINT, 16550-subset UART, syscon, keyboard, mouse,
  framebuffer, DMA block device, RTC, and an educational GPU with a rasterizer, shader bytecode and
  compute units.
- A deterministic multicore machine with 1–8 harts and MESI statistics.
- Timing models: set-associative caches, cache hierarchies, TLBs, DRAM row buffers, MESI/MSI
  coherence, branch predictors, a five-stage pipeline, superscalar in-order and experimental
  out-of-order models, with JSON and CSV reports.

### Toolchains and hardware description

- Two-pass RISC-V assembler (matched byte for byte against `llvm-mc`), disassembler, ELF reader
  and writer, static linker and loader.
- SiliconC, a small C-inspired language: parser, semantic analysis, IR with toggleable
  optimizations and an interpreter, RV32IM code generation with linear-scan register allocation,
  and a runtime library.
- A Verilog subset: parser, elaboration onto the event simulator, testbenches, black-box modules
  in schematics, translation into auto-laid-out schematics, and structural Verilog export.

### SiliconOS

- Firmware with an SBI-like interface, a paging kernel with U-mode processes, a preemptive
  scheduler, syscalls, the SFS filesystem, a shell, a framebuffer desktop and eight self-checking
  benchmarks. It boots on the simulated computer and is tested by typing into it.

### Debugging and performance

- Snapshots of complete machine state and a record-and-replay time-travel debugger with reverse
  step and continue and watchpoints.
- A performance lab backend, and JMH benchmarks of the gate simulator, the RISC-V hart and the
  toolchain.

### Command line

- `silicon sim`, `asm`, `link`, `disasm`, `cc`, `run`, `isa` and `boot`.

### Project

- CI on Linux, macOS and Windows, CodeQL, secret scanning, Dependabot, and packaged builds for all
  three platforms with SHA-256 checksums.

[0.1.0]: https://github.com/Ale-Newport/Silicon/releases/tag/v0.1.0
