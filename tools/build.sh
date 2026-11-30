#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Termux:X11's CMake applies patches with `patch`, and Apple's silently skips them.
[ "$(uname)" != Darwin ] || PATH="$(brew --prefix gpatch)/libexec/gnubin:$PATH"
[[ $(patch --version 2>/dev/null) == *'GNU patch'* ]] ||
    { echo "Termux:X11's patches need GNU patch: brew install gpatch" >&2; exit 1; }
[ -f runtime/out/apk/assets/runtime.tar.xz ] || { echo "Build the runtime first: runtime/build.sh all"; exit 1; }
[ -z "$(runtime/build.sh --stale)" ] ||
    echo "The runtime isn't built from this checkout; the APK gets the old one. To rebuild: runtime/build.sh all" >&2
exec ./gradlew "${@:-:app:assembleDebug}"
