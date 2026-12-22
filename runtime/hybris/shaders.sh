#!/bin/bash
set -euo pipefail
. "$RUNTIME/toolchain.sh"
cd "$RUNTIME/.."
. tools/props.sh

version=$(ndk_version)
ndk=${ANDROID_NDK:-${ANDROID_HOME:-}/ndk/$version}
grep -qx "Pkg.Revision = $version" "$ndk/source.properties" 2>/dev/null ||
    { echo "The shaders need the Android NDK $version: sdkmanager 'ndk;$version'" >&2; exit 1; }
tools=$(dirname "$ndk"/shader-tools/*/glslc)
SRC=$(mktemp -d)
trap 'rm -rf "$SRC"' EXIT
unpack "$RUNTIME/hybris/libhybris" "$SRC"
cd "$SRC"
apply_patches "$RUNTIME/hybris/patches"
shaders=hybris/vulkan/compat/shaders
rm $shaders/bc_decode.inc
GLSLC=$tools/glslc SPIRV_VAL=$tools/spirv-val python3 $shaders/generate-bc.py
mkdir -p "$OUT/shaders"
cp $shaders/bc_decode.inc "$OUT/shaders/"
