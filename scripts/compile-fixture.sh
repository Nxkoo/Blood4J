#!/usr/bin/env bash
# Standalone M1 proof. The Windows IR and Linux header use one compiler and source tree.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
out="${1:-${BLOOD4J_BUILD_ROOT:-$root/build}/native}"
mkdir -p "$out/linux-x86_64"
out="$(cd "$out" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
cp -R "$root/fixtures/blood/mathops/src" "$root/fixtures/blood/mathops/package.blood" "$work/"
cd "$work"
version="$(blood --version)"
echo "$version"
[[ "$version" == "blood 0.0.19 (#5e13f0cd,"* ]] || { echo "Expected Blood v0.0.19 Linux x86_64 (#5e13f0cd)" >&2; exit 1; }
{ echo "$version"; clang --version; uname -m; getconf GNU_LIBC_VERSION; } > "$out/linux-x86_64/toolchain.txt"
blood test
blood check
blood lint
blood build mathops --emit cdylib --emit-header "$out/linux-x86_64/mathops.h" -o "$out/linux-x86_64/libmathops.so"
if [[ "${2:-}" == "--windows-ir" ]]; then
    blood build mathops --emit-ir --cdylib --target x86_64-pc-windows-msvc -o "$out/windows-ir"
    (cd "$out/windows-ir" && sha256sum -- *.ll > SHA256SUMS)
fi
