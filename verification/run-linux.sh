#!/usr/bin/env bash
set -euo pipefail
cd "$1"
sha256sum --check SHA256SUMS
timeout -k 5 90 java --enable-native-access=ALL-UNNAMED -XX:MaxDirectMemorySize=32m -cp '.:lib/*' Contract
