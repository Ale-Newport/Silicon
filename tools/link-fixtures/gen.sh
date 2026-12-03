#!/usr/bin/env bash
# Regenerates the clang-compiled relocatable objects used by LinkerTest.
#
# For each C file and align.s in silicon-core/src/test/resources/asm/link/, builds four objects:
#   <name>.rv32.o          rv32im / ilp32, default code model (medlow), linker relaxation on
#   <name>.rv32-norelax.o  same with -mno-relax
#   <name>.rv64.o          rv64im / lp64, -mcmodel=medany, linker relaxation on
#   <name>.rv64-norelax.o  same with -mno-relax
# start.s is not compiled here: the test assembles it with the Silicon assembler.
# The objects are committed so CI can run the linker tests without clang.
#
# Usage: tools/link-fixtures/gen.sh          (CLANG=/path/to/clang to override the compiler)
set -euo pipefail
cd "$(dirname "$0")/../.."

CLANG=${CLANG:-}
if [[ -z $CLANG ]]; then
  for c in clang /opt/homebrew/opt/llvm/bin/clang /usr/local/opt/llvm/bin/clang; do
    if command -v "$c" >/dev/null 2>&1; then CLANG=$c; break; fi
  done
fi
[[ -n $CLANG ]] || { echo "clang not found; set CLANG" >&2; exit 1; }

dir=silicon-core/src/test/resources/asm/link
for src in "$dir"/main.c "$dir"/lib.c "$dir"/align.s; do
  name=$(basename "$src"); name=${name%.*}
  common=(-g0 -Wno-unused-command-line-argument)
  [[ $src == *.c ]] && common+=(-O2 -ffreestanding -fno-builtin -fno-pic -fno-asynchronous-unwind-tables -fno-unwind-tables)
  for variant in rv32 rv32-norelax rv64 rv64-norelax; do
    case $variant in
      rv32*) arch=(--target=riscv32-unknown-elf -march=rv32im -mabi=ilp32) ;;
      rv64*) arch=(--target=riscv64-unknown-elf -march=rv64im -mabi=lp64 -mcmodel=medany) ;;
    esac
    relax=(-mrelax)
    [[ $variant == *norelax ]] && relax=(-mno-relax)
    "$CLANG" "${arch[@]}" "${relax[@]}" "${common[@]}" -c "$src" -o "$dir/$name.$variant.o"
    echo "$dir/$name.$variant.o"
  done
done
"$CLANG" --version | head -1 > "$dir/CLANG_VERSION"
