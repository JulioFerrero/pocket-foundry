#!/bin/bash
set -euo pipefail
# A Debian update between our release build and F-Droid's would change what's built.
SNAPSHOT=20261114T000000Z

# With APT::Snapshot, apt finds a source's snapshot in lists it already has, and F-Droid's server starts with none: its
# 0.9.4 build found no packages at all. F-Droid's server and image (our release builds, tools/fdroid-build.sh) both have
# these four suites, backports among them, and with the pin backports' newer builds win, as they did in every release
# (Wayland 1.26, xkbcommon 1.13, the kernel's 7.2 headers).
sources() {
    local list=/etc/apt/sources.list.d/snapshot.list suite
    for suite in trixie trixie-updates trixie-backports; do
        echo "$list deb https://snapshot.debian.org/archive/debian/$SNAPSHOT $suite main"
    done
    echo "$list deb https://snapshot.debian.org/archive/debian-security/$SNAPSHOT trixie-security main"
    # A snapshot's updates, backports and security lists say they expire a week on; the snapshot itself never changes.
    echo '/etc/apt/apt.conf.d/51snapshot-valid Acquire::Check-Valid-Until "false";'
    # Newer versions may already be installed, depending on the image's age.
    printf '/etc/apt/preferences.d/snapshot %s\n' 'Package: *' 'Pin: origin snapshot.debian.org' 'Pin-Priority: 1001'
}

if [ "${1:-}" = --sources ]; then
    sources
    exit
fi
arch=${2:-$(dpkg --print-architecture)}
if [ "$arch" = arm64 ]; then
    compilers="gcc g++"
    emulator=
else
    compilers="gcc g++ gcc-aarch64-linux-gnu g++-aarch64-linux-gnu"
    # assemble runs our glibc's localedef, an arm64 program.
    emulator=qemu-user
fi

tools="$compilers $emulator make gawk bison flex python3 texinfo gettext jq ca-certificates xz-utils patch file
       meson ninja-build cmake autoconf automake libtool
       python3-mako python3-yaml python3-packaging glslang-tools"
# arm64's pkgconf is the aarch64-linux-gnu-pkg-config that finds them.
dev="pkgconf linux-libc-dev libc6-dev libdrm-dev libexpat1-dev zlib1g-dev libzstd-dev
     libx11-dev libx11-xcb-dev libxext-dev libxfixes-dev libxrandr-dev libxxf86vm-dev
     libxshmfence-dev libxcb1-dev libxcb-glx0-dev libxcb-dri2-0-dev libxcb-dri3-dev
     libxcb-present-dev libxcb-sync-dev libxcb-shm0-dev libxcb-randr0-dev
     libxcb-xfixes0-dev libglvnd-dev libxcursor-dev libxi-dev libxss-dev
     libwayland-dev libwayland-egl-backend-dev
     libvulkan-dev"
ship="libgl1 libglx0 libegl1 libglvnd0 libvulkan1
      libx11-6 libx11-xcb1 libxext6 libxrandr2 libxi6 libxcursor1 libxfixes3 libxss1
      libxrender1 libxkbcommon0 libxkbcommon-x11-0 libxxf86vm1"
data="xkb-data libx11-data"
# shellcheck disable=SC2086
packages=$(echo $tools $data $(for p in $dev $ship; do printf '%s:arm64 ' "$p"; done))

if [ "${1:-}" = --list ]; then
    echo "$packages"
    exit
fi
export DEBIAN_FRONTEND=noninteractive
[ "$arch" = arm64 ] || dpkg --add-architecture arm64
# The snapshot server is https, and the certificates' version builds nothing.
if ! [ -f /etc/ssl/certs/ca-certificates.crt ]; then
    apt-get update -qq && apt-get install -y -qq --no-install-recommends ca-certificates > /dev/null
fi
sources | awk '{ file = $1; sub(/^[^ ]+ /, ""); print > file }'
# Earlier versions of this script set APT::Snapshot, which F-Droid's server doesn't have.
rm -f /etc/apt/apt.conf.d/50snapshot
apt-get update -qq
# shellcheck disable=SC2086
apt-get install -y -qq --no-install-recommends --allow-downgrades $packages > /dev/null
rm -rf /var/lib/apt/lists/*
