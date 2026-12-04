#!/bin/bash
# The runtime pieces release builds keep for the next ones, as artifacts named runtime-<piece>-<key>
# (runtime/build.sh --keys), in $RUNTIME_CACHE. GitHub's cache is no use here: a tag's build can't read another tag's.
#   tools/runtime-cache.sh restore   the pieces an earlier build kept with the same keys
#   tools/runtime-cache.sh kept      for $GITHUB_OUTPUT: each piece's key, and which this build added
set -euo pipefail
cd "$(dirname "$0")/.."
: "${RUNTIME_CACHE:?}"
mkdir -p "$RUNTIME_CACHE"
# As tools/fdroid-build.sh does: the checkout belongs to another user than the container's root.
[ "$(id -u)" != 0 ] || git config --system --add safe.directory '*'

case ${1:-} in
restore)
    runtime/build.sh --keys | while read -r piece key; do
        id=$(gh api "repos/$GITHUB_REPOSITORY/actions/artifacts?name=runtime-$piece-$key&per_page=1" \
            --jq '.artifacts[] | select(.expired | not) | .id')
        [ -n "$id" ] || { echo "$piece: none kept for $key"; continue; }
        gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$id/zip" > "$RUNTIME_CACHE/$piece.zip"
        python3 -m zipfile -e "$RUNTIME_CACHE/$piece.zip" "$RUNTIME_CACHE"
        rm "$RUNTIME_CACHE/$piece.zip"
        echo "$piece-$key" >> "$RUNTIME_CACHE/restored"
        echo "$piece: kept by an earlier build"
    done
    ;;
kept)
    runtime/build.sh --keys | while read -r piece key; do
        echo "$piece=$key"
        added=false
        [ -f "$RUNTIME_CACHE/$piece-$key.tar" ] && ! grep -qx "$piece-$key" "$RUNTIME_CACHE/restored" 2>/dev/null &&
            added=true
        echo "$piece-added=$added"
    done
    ;;
*)
    echo "usage: $0 restore | kept" >&2
    exit 1 ;;
esac
