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
$CC $CFLAGS -shared -fPIC -o "$LIB/libpocketfoundry-low.so" "$RUNTIME/programs/pocketfoundry-low.c" -ldl -lpthread
$STRIP "$BIN"/* "$LIB"/*
echo "built: $(file -b "$BIN/pocketfoundry-wm")"
