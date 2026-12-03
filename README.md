# Silicon

![Building a half adder in the Silicon editor, then watching a 4-bit ripple counter count in the timing diagram](docs/media/demo.gif)

[![CI](https://github.com/Ale-Newport/Silicon/actions/workflows/ci.yml/badge.svg)](https://github.com/Ale-Newport/Silicon/actions/workflows/ci.yml)
[![CodeQL](https://github.com/Ale-Newport/Silicon/actions/workflows/codeql.yml/badge.svg)](https://github.com/Ale-Newport/Silicon/actions/workflows/codeql.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Java 25](https://img.shields.io/badge/Java-25-orange.svg)

**Silicon is a virtual computer architecture lab.** Draw digital circuits and simulate them with
four-state logic, design your own CPU's instruction set, write RISC-V assembly or a small C-like
language, describe hardware in a Verilog subset, and boot a small operating system on a simulated
RISC-V computer — all in one open-source Java application for macOS, Linux and Windows.

[Website](https://ale-newport.github.io/Silicon/) ·
[Download](https://github.com/Ale-Newport/Silicon/releases/latest) ·
[Documentation](docs/) ·
[Discussions](https://github.com/Ale-Newport/Silicon/discussions)

## What's inside

| Layer | What you get | Docs |
| --- | --- | --- |
| Digital logic | Deterministic discrete-event simulator with 0/1/X/Z values, propagation delays, buses up to 64 bits, wired resolution, hierarchy, switch-level MOSFETs, a compiled cycle mode, equivalence checking and timing analysis | [logic](docs/logic.md) |
| Desktop app | Circuit editor (palette, auto-routed wiring, subcircuits, inspector, live values, diagnostics, timing diagram, undo/redo, autosave and crash recovery); a code workspace for assembly, SiliconC and Verilog with a CPU view; a Computer tab that boots SiliconOS with time travel; a Performance Lab; a learning path of checked challenges | [app](docs/app.md), [computer & lab](docs/computer-and-lab.md) |
| Building blocks | ALUs, adders, multipliers, registers, counters, RAM/ROM, caches, DRAM timing, MESI coherence | [memory & performance](docs/memory-and-performance.md) |
| CPUs | An ISA designer with three bundled teaching CPUs (4-, 8- and 16-bit), one also built gate by gate; an RV32/RV64 IMA + Zicsr/Zifencei hart with M/S/U modes, Sv32/Sv39 and a TLB | [ISA designer](docs/isa-designer.md), [RISC-V](docs/riscv.md) |
| Toolchain | Two-pass RISC-V assembler, disassembler, ELF reader/writer, static linker and loader; SiliconC, a small C-inspired compiler with an optimizer | [assembler](docs/assembler.md), [SiliconC](docs/siliconc.md) |
| Hardware description | A Verilog subset with testbenches; translation to schematics and structural Verilog export | [HDL](docs/hdl.md) |
| Platform | PLIC, UART, keyboard, mouse, DMA disk, RTC, framebuffer and an educational GPU (rasterizer, shaders, compute units); a deterministic multicore machine with MESI statistics | [devices](docs/devices.md), [GPU](docs/gpu.md), [multicore](docs/multicore.md) |
| SiliconOS | A small operating system that really boots on the simulated computer: firmware, paging kernel, processes with U-mode isolation, preemptive scheduler, syscalls, a filesystem, a shell, a framebuffer GUI and eight self-checking guest benchmarks | [OS](docs/os.md) |
| Debugging & performance | Record-and-replay time-travel debugger (reverse step and continue, watchpoints, exact replay); a performance lab with pipeline, cache, branch-predictor and TLB models; JMH benchmarks of the host engines | [debugger](docs/debugger.md), [memory & performance](docs/memory-and-performance.md) |
| Command line | `silicon sim`, `asm`, `link`, `disasm`, `cc`, `run`, `isa`, `boot` | [CLI](docs/cli.md) |

## Screenshots

| | |
| --- | --- |
| ![SiliconOS desktop in the Computer tab, paused with time-travel controls](docs/media/computer.png) | ![Code workspace stepping a SiliconC program in the CPU view](docs/media/code.png) |
| SiliconOS in the Computer tab, paused for reverse stepping | Code workspace and CPU view |
| ![Learning path: half adder challenge passed](docs/media/learn.png) | ![Performance Lab pipeline diagram](docs/media/pipeline.png) |
| Learning path | Performance Lab pipeline diagram |

## Try it in a terminal

```bash
./gradlew :silicon-cli:installDist     # the start script needs JAVA_HOME (or java) to be a JDK 25
export PATH="$PWD/silicon-cli/build/install/silicon/bin:$PATH"
silicon boot                       # SiliconOS: try help, ls, cat readme.txt, hello, bench
silicon run silicon-core/src/main/resources/silicon/cc/examples/sieve.sc; echo "exit $?"
silicon isa list
```

## How it is verified

Every subsystem ships with its own tests. The current numbers are always in the CI logs. A few
highlights:

- The RISC-V hart runs the official **riscv-tests** (rv32/rv64 ui, um, ua; 148 tests): 146 pass,
  and the two `ma_data` tests check the misaligned-access trap this hart takes instead of
  emulating misaligned accesses (allowed by the spec). Random programs are also cross-checked
  against the Unicorn engine.
- The assembler matches `llvm-mc` byte for byte on golden files, and the linker reproduces all 148
  riscv-tests images built by clang.
- Gate-level, RTL and compiled simulation modes are checked against each other; Verilog designs
  round-trip through schematics and back.
- SiliconOS boot, shell, process isolation, scheduling, syscalls, GUI and benchmarks are tested by
  booting the real disk image on the simulated computer and typing into it.
- The time-travel debugger is checked by replaying recorded runs and comparing full machine-state
  hashes.
- The desktop editor has end-to-end tests that drive the real UI with mouse and keyboard (TestFX).

What is *not* verified is stated in each document under `docs/`.

## Install

Download the archive for your platform from
[Releases](https://github.com/Ale-Newport/Silicon/releases/latest) and check it against
`SHA256SUMS.txt`:

```bash
shasum -a 256 -c SHA256SUMS.txt --ignore-missing
```

Each package bundles its own Java runtime and contains two programs: the **Silicon** desktop app
and the **silicon-cli** command-line tool. The builds are not code-signed. On macOS, after
unzipping, remove the download quarantine flag once:

```bash
xattr -dr com.apple.quarantine Silicon.app
```

## Build from source

You need Git and a JDK 17 or newer to start Gradle; the build downloads JDK 25 by itself. A
plain `java` older than 25 cannot run the CLI start script from `installDist`: set `JAVA_HOME`
to a JDK 25, or use a packaged build, which bundles its own runtime.

```bash
git clone https://github.com/Ale-Newport/Silicon.git
cd Silicon
./gradlew build                     # compile and run all tests
./gradlew :silicon-app:run          # desktop app
./gradlew :silicon-cli:installDist  # CLI in silicon-cli/build/install/silicon/bin
./gradlew :silicon-app:jpackage     # self-contained app in silicon-app/build/jpackage/out
./gradlew :silicon-bench:jmh        # JMH benchmarks
```

## Project layout

| Module | Purpose |
| --- | --- |
| `silicon-core` | Everything that computes: logic engine, schematics, CPUs, toolchains, devices, GPU. No UI; usable as a library. |
| `silicon-cli` | Headless command-line tools |
| `silicon-app` | JavaFX desktop application |
| `silicon-bench` | JMH benchmarks |

[docs/architecture.md](docs/architecture.md) explains how the pieces fit together.

## Contributing

Bug reports, examples, docs and code are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md) and the
issues labelled [good first issue](https://github.com/Ale-Newport/Silicon/labels/good%20first%20issue).
Please report security problems privately as described in [SECURITY.md](SECURITY.md).

## License

[MIT](LICENSE). Third-party test material under [`third_party/`](third_party/) keeps its own
license (riscv-tests: BSD 3-Clause).
