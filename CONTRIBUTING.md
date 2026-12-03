# Contributing to Silicon

Thanks for your interest! Silicon welcomes bug reports, documentation fixes, new example circuits
and programs, tests and features.

## Getting started

Requirements: a JDK 17+ to run Gradle (the build downloads JDK 25 automatically via Gradle
toolchains) and Git.

```bash
git clone https://github.com/Ale-Newport/Silicon.git
cd Silicon
./gradlew build          # compile everything and run all tests
./gradlew :silicon-app:run   # start the desktop application
./gradlew :silicon-cli:run --args="--help"
```

## Project layout

| Module | Purpose |
| --- | --- |
| `silicon-core` | Simulation engine, CPUs, toolchains, devices, GPU, guest software (no UI) |
| `silicon-cli` | Headless command-line interface |
| `silicon-app` | JavaFX desktop application |
| `silicon-bench` | JMH benchmarks (`./gradlew :silicon-bench:jmh`) |

See [`docs/architecture.md`](docs/architecture.md) for how the pieces fit together.

## Workflow

1. Fork the repository and create a branch from `main`.
2. Keep changes focused: one fix or feature per pull request.
3. Add or update tests. Every bug fix needs a regression test.
4. Run `./gradlew build` locally; CI runs the same build on Linux, macOS and Windows plus CodeQL
   and secret scanning.
5. Open a pull request and fill in the template. All external contributions are reviewed and
   approved by the maintainer before merging.

## Guidelines

- Prefer the simplest correct solution; avoid new dependencies unless clearly justified.
- Simulation must stay deterministic: no wall-clock time or unseeded randomness in guest-visible
  behaviour.
- Treat every imported file and guest program as untrusted: validate and bound resources.
- Code, comments, UI and documentation are in English.
- Be honest in docs: describe exactly what is implemented and verified.

Look for issues labelled
[`good first issue`](https://github.com/Ale-Newport/Silicon/labels/good%20first%20issue) or
[`help wanted`](https://github.com/Ale-Newport/Silicon/labels/help%20wanted) to get started.

By contributing you agree that your contributions are licensed under the MIT License and that you
will follow the [Code of Conduct](CODE_OF_CONDUCT.md).
