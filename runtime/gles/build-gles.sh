#!/bin/bash
set -euo pipefail
. "$RUNTIME/toolchain.sh"

DRIVERS=$RUNTIME/gles/drivers
RECIPE=$DRIVERS/drivers/mobileglues.json
SRC=$WORK/gles
spec() { jq -r "$1" "$RECIPE"; }

# The container sees no git (only this folder is in it); F-Droid's build does.
ref=$(spec .source.ref)
[ "$(git -C "$RUNTIME/gles/src" rev-parse HEAD 2>/dev/null || echo "$ref")" = "$ref" ] ||
    { echo "src isn't MobileGlues $ref, the recipe's" >&2; exit 1; }
unpack "$RUNTIME/gles/src" "$SRC"
cd "$SRC"
patches=$(spec '.build.patches[]' | sed "s|^|$DRIVERS/|")
# shellcheck disable=SC2086
apply_patches $patches

# The runtime's libstdc++ is older than this compiler's.
cmake -S "$(spec .build.cmake)" -B build -G Ninja $CMAKE_CROSS -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_SHARED_LINKER_FLAGS="-static-libstdc++ -static-libgcc"
ninja -C build

PKG=$OUT/gles/mobileglues
rm -rf "$OUT/gles" && mkdir -p "$PKG"
cp build/libmobileglues.so "$PKG/"
$CC -O2 -shared -fPIC -fvisibility=hidden -Wall -Werror -o "$PKG/libmgx11.so" "$DRIVERS/gles/mgx11.c" \
    -ldl -lX11 -lxcb -lxcb-dri3 -lxcb-present -lpthread
$STRIP --strip-unneeded "$PKG"/*.so
for f in $(spec '.build.licences[]'); do
    folder=$(dirname "$f")
    name=$(basename "$f")
    [ "$folder" = . ] || name=${name%%.*}-$(basename "$folder")
    cp "$f" "$PKG/$name"
done
cp "$RECIPE" "$OUT/gles/mobileglues.json"
ls -la "$PKG"
