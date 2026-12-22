#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
x11=third_party/termux-x11
steam=third_party/javasteam
zstd=third_party/zstd
git submodule update --init $x11 $steam $zstd
git -C $zstd sparse-checkout set lib build/cmake
git -C $x11 submodule update --init --recursive --depth 1

# Patches overlap: a changed set (after a pull) can't go on over the old one, so the old one, kept here, comes off
# first. git apply puts a stream of patches on, or takes it off, whole or not at all.
patch() {
    local name=$1 dir=$2 patches=third_party/patches/$(basename "$2")
    local applied
    applied=$(git -C "$dir" rev-parse --absolute-git-dir)/pocketfoundry-patches
    if [ -d "$applied" ] && diff -r "$applied" "$patches" > /dev/null; then
        echo "$name's patches are applied"
        return
    fi
    local kept=
    if [ -d "$applied" ]; then
        cat "$applied"/*.patch | git -C "$dir" apply -R 2> /dev/null || kept=", the old patches with them,"
        rm -rf "$applied"
    fi
    if [ -n "$(git -C "$dir" status --porcelain --ignore-submodules)" ]; then
        git -C "$dir" stash push -q -u -m "tools/setup.sh, before applying Pocket Foundry's patches"
        echo "$name's changes$kept are in its stash: git -C $dir stash show -p"
    fi
    cat "$patches"/*.patch | git -C "$dir" apply
    mkdir -p "$applied"
    cp "$patches"/*.patch "$applied/"
    ls "$patches" | sed "s/^/applied to $name: /"
}
patch Termux:X11 $x11
patch JavaSteam $steam
