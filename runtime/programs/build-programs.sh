#!/bin/bash
set -euo pipefail
. "$RUNTIME/toolchain.sh"
BIN=$OUT/programs$PREFIX/bin
LIB=$OUT/programs$PREFIX/lib
SDL=$OUT/sdl$PREFIX
CFLAGS="-O2 -Wall -Wextra -Wshadow"
rm -rf "$OUT/programs" && mkdir -p "$BIN" "$LIB"
$CC $CFLAGS -o "$BIN/pocketfoundry-wm" "$RUNTIME/programs/pocketfoundry-wm.c" -lxcb -lxcb-randr
$CC $CFLAGS -o "$BIN/pocketfoundry-drivercheck" "$RUNTIME/programs/pocketfoundry-drivercheck.c" -lGL -lX11
$CC $CFLAGS -o "$BIN/pocketfoundry-speedtest" "$RUNTIME/programs/pocketfoundry-speedtest.c" -lGL -lX11 -lm
$CC $CFLAGS -DSPEEDTEST_SDL -o "$BIN/pocketfoundry-speedtest-sdl" "$RUNTIME/programs/pocketfoundry-speedtest.c" \
    -I"$SDL/include" -L"$SDL/lib" -lSDL3 -lm
ASTC=$RUNTIME/astc/src/Source
[ -f "$ASTC/astcenc.h" ] || { echo "$ASTC is empty: git submodule update --init runtime/astc/src" >&2; exit 1; }
OBJ=$WORK/programs
rm -rf "$OBJ" && mkdir -p "$OBJ"
ASTC_FLAGS="-O3 -fPIC -fvisibility=hidden -std=c++17 -DNDEBUG -DASTCENC_NEON=1 -DASTCENC_SVE=0 -DASTCENC_SSE=0
            -DASTCENC_AVX=0 -DASTCENC_POPCNT=0 -DASTCENC_F16C=0 -I$ASTC"
PIDS=()
for f in "$ASTC"/astcenc_*.cpp "$RUNTIME/programs/low-astc-encode.cpp"; do
    $CXX $ASTC_FLAGS -c "$f" -o "$OBJ/$(basename "$f" .cpp).o" &
    PIDS+=($!)
done
for p in "${PIDS[@]}"; do wait "$p"; done
$CC $CFLAGS -fPIC -c "$RUNTIME/programs/pocketfoundry-low.c" -o "$OBJ/pocketfoundry-low.o"
# The game has its own C++ library: ours goes in hidden.
$CXX -shared -o "$LIB/libpocketfoundry-low.so" "$OBJ"/*.o -static-libstdc++ -static-libgcc -Wl,--exclude-libs,ALL \
    -Wl,--version-script="$RUNTIME/programs/pocketfoundry-low.map" -ldl -lpthread
# It reads the game's stack to see who asks for the memory, through frame pointers.
$CC $CFLAGS -fPIC -shared -fno-omit-frame-pointer -ftls-model=initial-exec -o "$LIB/libpocketfoundry-cold.so" \
    "$RUNTIME/programs/pocketfoundry-cold.c" -ldl -lpthread
$CC $CFLAGS -mbranch-protection=standard -fPIC -shared -o "$LIB/libpocketfoundry-steam.so" \
    "$RUNTIME/programs/pocketfoundry-steam.c" -ldl
$STRIP "$BIN"/* "$LIB"/*
echo "built: $(file -b "$BIN/pocketfoundry-wm")"
