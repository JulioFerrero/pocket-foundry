#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
out=app/src/main/assets/factorio-sha256sums.txt
sums=$(curl -fsSL --max-time 30 https://factorio.com/download/sha256sums/)
lines=$(grep -E '^[0-9a-f]{64}  [^ /]+\.tar\.xz$' <<< "$sums" || true)
demo=c98da594e45a97f6e3f6257e3d3b4dff76074a7e7963c2d9383f57bb39249c3a
[ "$(wc -l <<< "$lines")" -ge 300 ] && grep -q "^$demo  factorio-demo_linux-arm64_2.1.23.tar.xz$" <<< "$lines" ||
    { echo "factorio.com's sums don't look right: $out stays as it is" >&2; exit 1; }
printf '%s\n' "$lines" > "$out"
