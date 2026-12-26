#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
out="${1:-${BLOOD4J_BUILD_ROOT:-$root/build}/native}"
mkdir -p "$out/linux-x86_64"
out="$(cd "$out" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
mkdir "$work/package"
cp -R "$root/fixtures/blood/mathops/src" "$root/fixtures/blood/mathops/package.blood" "$work/package/"
cd "$work/package"
# Since 0.0.23 the default workspace cache is global and keyed by absolute
# path. A fresh temporary source tree would otherwise leak a cache per build.
export BLOOD_CACHE_DIR="$work/.blood4j-cache"
export NO_COLOR=1
version="$(blood --version)"
echo "$version"
[[ "$version" == 'blood 0.0.23 (#304e45c1, store vintage #ce5d0f30)' ]] || { echo "Unsupported Blood compiler: $version" >&2; exit 1; }
{ echo "$version"; clang --version; uname -m; getconf GNU_LIBC_VERSION; } > "$out/linux-x86_64/toolchain.txt"
blood test
blood check
blood lint
blood build mathops --emit cdylib --emit-header "$out/linux-x86_64/mathops.h" -o "$out/linux-x86_64/libmathops.so"
if [[ "${2:-}" == "--windows-ir" ]]; then
    blood build mathops --emit-ir --cdylib --target x86_64-pc-windows-msvc -o "$out/windows-ir"
    (cd "$out/windows-ir" && sha256sum -- *.ll > SHA256SUMS)
fi
