#!/usr/bin/env bash
# Regenerates the LLVM golden objects that AsmGoldenTest compares the assembler against.
#
# Every silicon-core/src/test/resources/asm/golden/rv{32,64}-*.s is assembled with llvm-mc into a
# relocatable ELF object next to it (<name>.o). The test assembles the same source with the Silicon
# assembler and requires identical section contents, alignment, relocations and global symbols.
# Linker relaxation and compressed instructions are disabled, since the Silicon assembler emits
# neither. The committed objects let CI run the comparison without LLVM installed.
#
# Usage: tools/asm-golden/gen.sh            (LLVM_MC=/path/to/llvm-mc to override the tool)
set -euo pipefail
shopt -s nullglob
cd "$(dirname "$0")/../.."

LLVM_MC=${LLVM_MC:-}
if [[ -z $LLVM_MC ]]; then
  for c in llvm-mc /opt/homebrew/opt/llvm/bin/llvm-mc /usr/local/opt/llvm/bin/llvm-mc; do
    if command -v "$c" >/dev/null 2>&1; then LLVM_MC=$c; break; fi
  done
fi
[[ -n $LLVM_MC ]] || { echo "llvm-mc not found; set LLVM_MC" >&2; exit 1; }

dir=silicon-core/src/test/resources/asm/golden
for src in "$dir"/rv32-*.s "$dir"/rv64-*.s; do
  name=$(basename "$src" .s)
  triple=riscv${name:2:2}
  "$LLVM_MC" -triple="$triple" -mattr=+m,+a,+zicsr,+zifencei,-c,-relax -filetype=obj "$src" -o "$dir/$name.o"
  echo "$dir/$name.o"
done
"$LLVM_MC" --version | grep -i 'llvm version' | sed 's/^ *//' > "$dir/LLVM_VERSION"
