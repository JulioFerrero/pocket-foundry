#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
x11=third_party/termux-x11
git submodule update --init $x11
git -C $x11 submodule update --init --recursive --depth 1
# Patches overlap: a changed set (after a pull) can't be applied one by one over the old one.
applied=$(git -C $x11 rev-parse --absolute-git-dir)/pocketfoundry-patches
if [ -d "$applied" ] && diff -r "$applied" third_party/patches/termux-x11 > /dev/null; then
    echo "Termux:X11's patches are applied"
    exit
fi
changed=$(git -C $x11 status --porcelain --untracked-files=no --ignore-submodules)
if [ -n "$changed" ] || [ -d "$applied" ]; then
    if [ -n "$changed" ]; then
        git -C $x11 stash push -q -m "tools/setup.sh, before applying Pocket Foundry's patches"
        echo "Termux:X11's changes, the old patches' with them, are in its stash: git -C $x11 stash show -p"
    fi
    for p in "$applied"/*.patch third_party/patches/termux-x11/*.patch; do
        [ -f "$p" ] || continue
        awk '/^--- \/dev\/null/ { new = 1; next } new && sub(/^\+\+\+ b\//, "") { print } { new = 0 }' "$p" |
            while read -r f; do rm -f "$x11/$f"; done
    done
fi
rm -rf "$applied"
for p in third_party/patches/termux-x11/*.patch; do
    git -C $x11 apply "../../$p"
    echo "applied: $(basename "$p")"
done
mkdir -p "$applied"
cp third_party/patches/termux-x11/*.patch "$applied/"
