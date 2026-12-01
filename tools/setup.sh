#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
x11=third_party/termux-x11
patches=third_party/patches/termux-x11
git submodule update --init $x11
git -C $x11 submodule update --init --recursive --depth 1
# Patches overlap: a changed set (after a pull) can't go on over the old one, so the old one, kept here, comes off
# first. git apply puts a stream of patches on, or takes it off, whole or not at all.
applied=$(git -C $x11 rev-parse --absolute-git-dir)/pocketfoundry-patches
if [ -d "$applied" ] && diff -r "$applied" $patches > /dev/null; then
    echo "Termux:X11's patches are applied"
    exit
fi
kept=
if [ -d "$applied" ]; then
    cat "$applied"/*.patch | git -C $x11 apply -R 2> /dev/null || kept=", the old patches with them,"
    rm -rf "$applied"
fi
if [ -n "$(git -C $x11 status --porcelain --ignore-submodules)" ]; then
    git -C $x11 stash push -q -u -m "tools/setup.sh, before applying Pocket Foundry's patches"
    echo "Termux:X11's changes$kept are in its stash: git -C $x11 stash show -p"
fi
cat $patches/*.patch | git -C $x11 apply
mkdir -p "$applied"
cp $patches/*.patch "$applied/"
ls $patches | sed 's/^/applied: /'
