#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
here=
[ "${1:-}" = --here ] && { here=1; shift; }
PREFIX=/data/data/dev.pocketfoundry/files/usr
PIECES="glibc mesa sdl programs hybris gles"

# The pieces are built for this script's PREFIX.
sources() {
    from="$1 Dockerfile deps.sh toolchain.sh aarch64.ini build.sh"
    # hybris compiles against Mesa's Vulkan headers, and programs link our SDL.
    case $1 in hybris) from="$from mesa" ;; programs) from="$from sdl" ;; esac
    # F-Droid's scandelete removes test data from submodules before building.
    if [ -n "$(git status --porcelain --ignore-submodules=dirty -- $from)" ]; then echo "uncommitted $(date +%s)"
    else for f in $from; do git rev-parse "HEAD:./$f"; done | tr '\n' ' '; echo; fi
}

stale() {
    for piece in $PIECES; do
        [ "$(cat "out/$piece.stamp" 2>/dev/null)" = "$(sources $piece)" ] || echo $piece
    done
}

named() {
    for name in "$@"; do
        case " $PIECES " in *" $name "*) ;; *) echo "unknown piece: $name" >&2; exit 1 ;; esac
    done
    for piece in $PIECES; do
        for name in "$@"; do
            if [ "$name" = $piece ]; then echo $piece; fi
        done
    done
}

version() {
    { for piece in $PIECES; do cat "out/$piece.stamp"; done; sources assemble; } | shasum -a 256 | cut -c1-16
}

[ $# -gt 0 ] || { echo "usage: $0 all | --stale | $PIECES ..."; exit 1; }
case "$1" in
    --stale)
        pieces=$(stale)
        [ -z "$pieces" ] && [ "$(cat out/assemble.stamp 2>/dev/null)" = "$(version)" ] || pieces="$pieces assemble"
        echo $pieces
        exit ;;
    all) pieces=$(stale) ;;
    *) pieces=$(named "$@") ;;
esac

mkdir -p out
# The same commit has to pack the same bytes, and assemble and the compilers write dates.
SOURCE_DATE_EPOCH=$(git log -1 --format=%ct)
export SOURCE_DATE_EPOCH
if [ -n "$here" ]; then
    run() {
        env PREFIX="$PREFIX" VERSION="${VERSION:-}" SOURCE_DATE_EPOCH="$SOURCE_DATE_EPOCH" \
            RUNTIME="$PWD" OUT="$PWD/out" WORK="$PWD/work" \
            bash "$1/build-$1.sh"
    }
else
    docker build --platform linux/arm64 -t pocketfoundry-build -f Dockerfile .
    # A Mac bind mount is slow for builds.
    run() {
        docker run --rm --platform linux/arm64 -e PREFIX="$PREFIX" -e VERSION="${VERSION:-}" -e SOURCE_DATE_EPOCH \
            -e RUNTIME=/runtime -e OUT=/out -e WORK=/work \
            -v "$PWD:/runtime:ro" -v "$PWD/out:/out" \
            pocketfoundry-build bash "/runtime/$1/build-$1.sh"
    }
fi
for piece in $pieces; do
    run $piece
    sources $piece > "out/$piece.stamp"
done
version=$(version)
if [ "$(cat out/assemble.stamp 2>/dev/null)" != "$version" ]; then
    # The container writes out/ as root on Linux, so assemble writes the version into the APK's assets itself.
    VERSION=$version run assemble
    echo "$version" > out/assemble.stamp
fi
