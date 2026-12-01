#!/bin/bash
set -euo pipefail
. "$RUNTIME/toolchain.sh"

SRC=$WORK/mesa

unpack "$RUNTIME/mesa/src" "$SRC"
cd "$SRC"
apply_patches "$RUNTIME/mesa/patches"

options=(
    --prefix="$PREFIX" --libdir=lib --buildtype=release -Db_ndebug=true
    -Dplatforms=x11
    # Zink alone: the Vulkan drivers under it come from the phone or from pocket-foundry-drivers.
    -Dgallium-drivers=zink -Dvulkan-drivers=
    -Dglx=dri -Degl=enabled -Dgbm=disabled -Dglvnd=enabled
    -Dgles1=disabled -Dgles2=enabled
    # llvmpipe links LLVM, three quarters of the runtime packed.
    -Dllvm=disabled
    -Dgallium-va=disabled -Dgallium-rusticl=false -Dteflon=false
    -Dvulkan-layers=[] -Dtools=[] -Dbuild-tests=false -Dhtml-docs=disabled
    -Dvalgrind=disabled -Dlibunwind=disabled -Dlmsensors=disabled
    -Dxlib-lease=disabled -Dandroid-libbacktrace=disabled
    -Dzstd=enabled -Dexpat=enabled
    # Mesa only uses SPIRV-Tools to print a shader it can't parse: 0.7 MB, and Debian's arm64 copy is found only on
    # arm64 machines.
    -Dspirv-tools=disabled
)
meson setup build $MESON_CROSS "${options[@]}"

ninja -C build
rm -rf "$OUT/mesa" && DESTDIR="$OUT/mesa" ninja -C build install
find "$OUT/mesa" -name '*.so*' -type f -exec $STRIP --strip-unneeded {} +
du -sh "$OUT/mesa$PREFIX/lib"
