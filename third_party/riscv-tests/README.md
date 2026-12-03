# riscv-tests (vendored subset)

Unmodified files from the official RISC-V ISA tests, used to build the test images under
`silicon-core/src/test/resources/riscv-tests/` with `tools/riscv-tests/build.sh`.

| Path | Upstream | Commit |
|------|----------|--------|
| `isa/` | https://github.com/riscv-software-src/riscv-tests | `9117a35d5a906a1380d50d4d6b87be5e6d29be82` |
| `env/` | https://github.com/riscv/riscv-test-env (the `env` submodule) | `a1c373ec89a3500630bafabf406108a8fc568bcc` |

Included: `isa/rv{32,64}u{i,m,a}/` (sources and `Makefrag` test lists),
`isa/macros/scalar/test_macros.h`, `env/encoding.h` and `env/p/` (physical-memory, single-core,
machine-mode environment; `link.ld` is kept for reference only, since the Silicon linker uses its
own fixed layout).

License: BSD 3-Clause, Copyright (c) 2012-2015 The Regents of the University of California; see
`LICENSE` and `env/LICENSE`.
