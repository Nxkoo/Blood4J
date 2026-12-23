#!/usr/bin/env bash
set -euo pipefail
src="$1"
out="$2"
module="$3"
action="$4"
targets="$5"
blood="${6:-blood}"
cc="${7:-clang}"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
cp -R "$src"/. "$work/"
cd "$work"
version="$("$blood" --version)"
echo "$version"
[[ "$version" == 'blood 0.0.19 (#5e13f0cd,'* ]] || { echo 'Expected Blood 0.0.19 (#5e13f0cd)' >&2; exit 1; }
if [[ "$action" == test ]]; then
    "$blood" test
    exit
fi
mkdir -p "$out"
mkdir -p "$out/linux-x86_64"
{ echo "$version"; "$cc" --version; } > "$out/linux-x86_64/toolchain.txt"
"$blood" check
"$blood" build "$module" --emit cdylib --emit-header "$out/$module.h" -o "$out/lib$module.so"
"$cc" -x c -std=c11 -fsyntax-only -Xclang -ast-dump=json "$out/$module.h" > "$out/linux-x86_64.json"
if [[ "$targets" == *windows-x86_64* ]]; then
    "$cc" -x c -std=c11 --target=x86_64-pc-windows-msvc -ffreestanding -fsyntax-only -Xclang -ast-dump=json "$out/$module.h" > "$out/windows-x86_64.json"
    "$blood" build "$module" --emit-ir --cdylib --target x86_64-pc-windows-msvc -o "$out/windows-ir"
    (cd "$out/windows-ir" && sha256sum -- *.ll > SHA256SUMS)
fi
