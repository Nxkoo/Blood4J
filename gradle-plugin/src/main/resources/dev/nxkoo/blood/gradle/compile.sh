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
mkdir "$work/package"
tar -C "$src" --exclude=.blood -cf - . | tar -C "$work/package" -xf -
cd "$work/package"
# Since 0.0.23 the default workspace cache is global and keyed by absolute
# path. A fresh temporary source tree would otherwise leak a cache per build.
export BLOOD_CACHE_DIR="$work/.blood4j-cache"
export NO_COLOR=1
version="$("$blood" --version)"
echo "$version"
[[ "$version" == 'blood 0.0.23 (#304e45c1, store vintage #ce5d0f30)' ]] || { echo "Unsupported Blood compiler: $version" >&2; exit 1; }
if [[ "$action" == test ]]; then
    "$blood" test
    exit
fi
mkdir -p "$out/linux-x86_64"
{ echo "$version"; "$cc" --version; } > "$out/linux-x86_64/toolchain.txt"
"$blood" check
"$blood" build "$module" --emit cdylib --emit-header "$out/$module.h" -o "$out/lib$module.so"
printf '#include <stddef.h>\n_Static_assert(sizeof(size_t) == 8, "Blood4J requires a 64-bit size_t");\n' > "$work/width.h"
"$cc" -x c -std=c11 -include "$work/width.h" -fsyntax-only -Xclang -ast-dump=json "$out/$module.h" > "$out/linux-x86_64.json"
if [[ "$targets" == *windows-x86_64* ]]; then
    "$cc" -x c -std=c11 --target=x86_64-pc-windows-msvc -ffreestanding -include "$work/width.h" -fsyntax-only -Xclang -ast-dump=json "$out/$module.h" > "$out/windows-x86_64.json"
    "$blood" build "$module" --emit-ir --cdylib --target x86_64-pc-windows-msvc -o "$out/windows-ir"
    (cd "$out/windows-ir" && sha256sum -- *.ll > SHA256SUMS)
fi
