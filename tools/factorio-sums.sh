#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
out=app/src/main/assets/factorio-sha256sums.txt
sums=$(curl -fsSL --max-time 30 https://factorio.com/download/sha256sums/)
lines=$(grep -E '^[0-9a-f]{64}  [^ /]+\.tar\.xz$' <<< "$sums" || true)
[ "$(wc -l <<< "$lines")" -ge 100 ] || { echo "factorio.com's sums don't look right: $out stays as it is" >&2; exit 1; }
printf '%s\n' "$lines" > "$out"
