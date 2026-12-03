#!/usr/bin/env bash
# Builds the riscv-tests "p" (physical memory, machine mode) images for rv32ui, rv32um, rv32ua,
# rv64ui, rv64um and rv64ua from the vendored sources in third_party/riscv-tests.
#
# For every test:
#   1. clang assembles the .S (C preprocessor + LLVM assembler) into an ELF object, once with
#      linker relaxation (the default, so alignment uses R_RISCV_ALIGN) and once with -mno-relax;
#   2. the Silicon linker (elf.LinkTool) links each object at 0x80000000; both images must be
#      byte-identical, otherwise the script fails;
#   3. the relaxed image is written to silicon-core/src/test/resources/riscv-tests/<name>.img and a
#      line is added to manifest.txt there (entry point, tohost/fromhost addresses, memory size);
#   4. as a cross-check, the clang -E output is assembled with the Silicon assembler and linked;
#      the manifest records whether that image is "identical" to the clang one, "differs" or
#      failed to assemble ("error"). The preprocessed sources of a few tests ($KEEP) are copied to
#      src/ next to the images so RiscvTestImagesTest can repeat that check without clang.
#
# Needs clang with the RISC-V target (CLANG=...) and a JDK 25 (JAVA=..., else found on PATH or in
# the Gradle-provisioned toolchains). Intermediate files go to build/riscv-tests/.
set -euo pipefail
cd "$(dirname "$0")/../.."

CLANG=${CLANG:-}
if [[ -z $CLANG ]]; then
  for c in /opt/homebrew/opt/llvm/bin/clang /usr/local/opt/llvm/bin/clang clang; do
    if command -v "$c" >/dev/null 2>&1; then CLANG=$c; break; fi
  done
fi
[[ -n $CLANG ]] || { echo "clang not found; set CLANG" >&2; exit 1; }

java_major() { "$1" -version 2>&1 | awk -F'"' '/version/ {split($2, v, "."); print v[1]; exit}'; }
JAVA=${JAVA:-}
if [[ -z $JAVA ]]; then
  for c in java "$HOME"/.gradle/jdks/*/bin/java "$HOME"/.gradle/jdks/*/*/bin/java "$HOME"/.gradle/jdks/*/*/Contents/Home/bin/java; do
    if command -v "$c" >/dev/null 2>&1 && [[ $(java_major "$c") -ge 25 ]]; then JAVA=$c; break; fi
  done
fi
[[ -n $JAVA ]] || { echo "JDK 25 not found; set JAVA" >&2; exit 1; }

./gradlew -q :silicon-core:compileJava
classes=silicon-core/build/classes/java/main
link() { "$JAVA" -cp "$classes" io.github.alenewport.silicon.elf.LinkTool "$@"; }

src=third_party/riscv-tests
out=silicon-core/src/test/resources/riscv-tests
work=build/riscv-tests
KEEP="rv32ui-p-simple rv32ui-p-add rv32um-p-mulh rv64ui-p-ld_st rv64ua-p-lrsc"
rm -rf "$work" "$out"
mkdir -p "$work" "$out/src"

manifest=$out/manifest.txt
{
  echo "# riscv-tests p-environment images built by tools/riscv-tests/build.sh with $("$CLANG" --version | head -1)"
  echo "# Derived from riscv-tests (BSD 3-Clause, see third_party/riscv-tests/LICENSE and env/LICENSE)."
  echo "# Each <name>.img is loaded at 0x80000000; memsize includes the zero-filled .bss after the image."
  echo "# Run from entry in M-mode until the word at tohost becomes non-zero: 1 = pass, else failed test = value >> 1."
  echo "# own-asm: whether the Silicon assembler reproduces the image from the preprocessed source."
  echo "# name xlen entry tohost fromhost memsize own-asm"
} > "$manifest"

for suite in rv32ui rv32um rv32ua rv64ui rv64um rv64ua; do
  xlen=${suite:2:2}
  abi=ilp32; [[ $xlen == 64 ]] && abi=lp64
  flags=(--target=riscv$xlen-unknown-elf -march=rv${xlen}ima_zicsr_zifencei -mabi=$abi -I"$src/env/p" -I"$src/isa/macros/scalar")
  tests=$(awk -v var="${suite}_sc_tests" '$1 == var {on = 1; next} on && NF == 0 {exit} on {gsub(/\\/, ""); print}' "$src/isa/$suite/Makefrag")
  for t in $tests; do
    name=$suite-p-$t
    s=$src/isa/$suite/$t.S
    "$CLANG" "${flags[@]}" -c "$s" -o "$work/$name.o"
    "$CLANG" "${flags[@]}" -mno-relax -c "$s" -o "$work/$name.norelax.o"
    "$CLANG" "${flags[@]}" -E "$s" -o "$work/$name.s"
    link --flat "$out/$name.img" --print tohost --print fromhost "$work/$name.o" > "$work/$name.txt"
    link --flat "$work/$name.norelax.img" "$work/$name.norelax.o" > /dev/null
    cmp -s "$out/$name.img" "$work/$name.norelax.img" || { echo "$name: relaxed and unrelaxed objects link differently" >&2; exit 1; }
    own=error
    if link --xlen "$xlen" --flat "$work/$name.own.img" "$work/$name.s" > /dev/null 2> "$work/$name.own.err"; then
      if cmp -s "$out/$name.img" "$work/$name.own.img"; then own=identical; else own=differs; fi
    fi
    if [[ " $KEEP " == *" $name "* ]]; then cp "$work/$name.s" "$out/src/$name.s"; fi
    awk -v n="$name" -v x="$xlen" -v own="$own" '{v[$1] = $2} END {print n, x, v["entry"], v["tohost"], v["fromhost"], v["memsize"], own}' "$work/$name.txt" >> "$manifest"
    echo "$name ($own)"
  done
done
echo "own-asm summary:"; grep -v '^#' "$manifest" | awk '{print $7}' | sort | uniq -c
