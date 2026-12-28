#!/usr/bin/env bash
# A mod's added code in the moved top of the game's memory (tests/interp/tail_code_test.cpp, #41),
# on a connected device or emulator. Needs no game files and touches only /data/local/tmp.
# usage: bash tools/tail_code_test.sh <adb serial> [another x86_interp.c, to compare]
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$ROOT/tools/env.sh"
export MSYS_NO_PATHCONV=1
S="$1"
W="$(cygpath -m "$ROOT")"
INTERP="${2:-$W/src/interp/x86_interp.c}"
OUT="$W/build/tail-code-test"
mkdir -p "$OUT"
case "$("$ADB" -s "$S" shell getprop ro.product.cpu.abi | tr -d '\r')" in
  x86_64) T=x86_64-linux-android29 ;;
  *) T=aarch64-linux-android29 ;;
esac
F=(--target=$T -O2 -w -fno-strict-aliasing -ffp-contract=off -DRECOMP_FLAT_MEMORY -DINTERP_MOVED_TAIL "-I$W/external/pcrecomp/runtime/recomp32"
   "-I$W/external/pcrecomp/runtime/win32hle" "-I$W/src/host" "-I$W/src/interp" "-I$W/src/mods" "-I$W/src/hle")
O=()
for c in "$INTERP" "$W/src/host/ff8_tail.c" "$W/src/host/ff8_crash.c"; do
  o="$OUT/$(basename "$c").o"; "$NDK_BIN/clang.exe" "${F[@]}" -c "$c" -o "$o"; O+=("$o")
done
for c in "$W/src/host/ff8_hext.cpp" "$W/src/mods/hext.cpp" "$W/tests/interp/tail_code_test.cpp"; do
  o="$OUT/$(basename "$c").o"; "$NDK_BIN/clang++.exe" "${F[@]}" -std=c++20 -c "$c" -o "$o"; O+=("$o")
done
"$NDK_BIN/clang++.exe" --target=$T -static-libstdc++ "${O[@]}" -o "$OUT/tail_code_test"
"$ADB" -s "$S" push "$OUT/tail_code_test" /data/local/tmp/tail_code_test >/dev/null
"$ADB" -s "$S" shell 'cd /data/local/tmp && chmod 755 tail_code_test; echo "== patch"; ./tail_code_test 2>&1; echo "exit $?"; echo "== crash"; ./tail_code_test crash 2>&1; echo "exit $?"; rm -f tail_code_test'
