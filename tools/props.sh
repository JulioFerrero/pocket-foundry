BUILD_TOOLS=31.0.0

prop() { sed -n "s/^$2=//p" "$1"; }

ndk_version() {
    if [ -n "${1:-}" ]; then
        git -C third_party/termux-x11 show "$(git rev-parse "$1:third_party/termux-x11"):lorie/version.gradle"
    else
        cat third_party/termux-x11/lorie/version.gradle
    fi | sed -n 's/.*termuxX11NdkVersion = "\(.*\)"/\1/p'
}
