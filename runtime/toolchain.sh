# Debian names arm64's tools aarch64-linux-gnu-* both on an arm64 machine and on an x86-64 one that cross-compiles.
T=aarch64-linux-gnu
export CC=$T-gcc CXX=$T-g++ AR=$T-ar STRIP=$T-strip PKG_CONFIG=$T-pkg-config
case "$(uname -m)" in aarch64|arm64) RUN= ;; *) RUN=qemu-aarch64 ;; esac
MESON_CROSS="--cross-file $RUNTIME/aarch64.ini"
unpack() {
    [ -n "$(ls -A "$1" 2>/dev/null)" ] || { echo "$1 is empty: git submodule update --init --recursive" >&2; exit 1; }
    rm -rf "$2" && mkdir -p "$2" && tar -C "$1" --exclude=.git -cf - . | tar -C "$2" -xf -
}
CMAKE_CROSS="-DCMAKE_SYSTEM_NAME=Linux -DCMAKE_SYSTEM_PROCESSOR=aarch64
             -DCMAKE_C_COMPILER=$CC -DCMAKE_CXX_COMPILER=$CXX -DPKG_CONFIG_EXECUTABLE=$PKG_CONFIG"
# A hunk applied with fuzz can land on lines it wasn't written for: our patches apply exactly, and only Termux's glibc
# patches get patch's usual fuzz (FUZZ=2), as disable-clone3.patch needs it.
apply_patches() {
    local p q
    for p in "$@"; do
        if [ -d "$p" ]; then
            for q in "$p"/*.patch; do
                [ -f "$q" ] || continue
                apply_patches "$q"
            done
        else
            patch -p1 --forward --fuzz="${FUZZ:-0}" < "$p"
        fi
    done
}
