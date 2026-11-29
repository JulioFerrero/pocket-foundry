#!/bin/sh
# Prints F-Droid's build recipe for a commit: the metadata/dev.pocketfoundry.yml we keep in fdroiddata, and what
# tools/fdroid-build.sh builds our releases with. Both build the same way so the APKs match: F-Droid ships ours, signed
# with Pocket Foundry's key, only when its own build of the commit comes out the same.
#   tools/fdroid-recipe.sh [commit [repository]]     HEAD and GitHub by default
# Needs Termux:X11 checked out (tools/setup.sh): the recipe names its NDK. fdroiddata's CI wants the file as
# \`fdroid rewritemeta\` writes it, long lines wrapped its way: run that on it before it goes in a merge request.
set -e
cd "$(dirname "$0")/.."
commit=$(git rev-parse "${1:-HEAD}^{commit}")
repo=${2:-https://github.com/JulioFerrero/pocket-foundry.git}
prop() { git show "$commit:gradle.properties" | sed -n "s/^$1=//p"; }
version=$(prop versionName)
code=$(prop versionCode)
ndk=$(sed -n 's/.*termuxX11NdkVersion = "\(.*\)"/\1/p' third_party/termux-x11/lorie/version.gradle)
[ -n "$version" ] && [ -n "$code" ] && [ -n "$ndk" ] || { echo "No version or NDK found" >&2; exit 1; }
# The runtime's tools and arm64 libraries (runtime/deps.sh), from its Debian snapshot: the recipe's sudo lines run
# before our source is there, so they say what deps.sh does. The snapshot is a source of its own, as Electrum's
# recipe has it, not APT::Snapshot: apt finds a source's snapshot in lists it already has, and F-Droid's server
# starts with none, so its 0.9.4 build found no packages at all. Its four suites are the ones F-Droid's server and
# image (our release builds, tools/fdroid-build.sh) both have, backports among them: with the pin, backports'
# newer builds win, as they did in every release (Wayland 1.26, xkbcommon 1.13, the kernel's 7.2 headers).
deps() { git show "$commit:runtime/deps.sh" | sh -s -- "$@"; }
packages=$(deps --list amd64 | fold -s -w 100 | sed -e 's/ *$//' -e '2,$s/^/        /')
snapshot=$(deps --snapshot)

# What F-Droid's scanner flags in the submodules, deleted before the build, which needs none of it: text it takes for
# binaries by their names (glibc's Hurd linker scripts, a test ld.so.conf and its info directory, libhybris's symbol
# lists), test data (charsets, time zones, freedreno traces) and a file of SDL's Xcode folder.
cat <<EOF
AntiFeatures:
  NonFreeDep:
    en-US: Needs your own copy of Factorio, a paid game.
Categories:
  - Emulator
  - Strategy Game
License: GPL-3.0-only
AuthorName: JulioFerrero
WebSite: https://pocketfoundry.dev
SourceCode: https://github.com/JulioFerrero/pocket-foundry
IssueTracker: https://github.com/JulioFerrero/pocket-foundry/issues
Changelog: https://github.com/JulioFerrero/pocket-foundry/releases

AutoName: Pocket Foundry

RepoType: git
Repo: $repo
Binaries: https://github.com/JulioFerrero/pocket-foundry/releases/download/v%v/pocket-foundry-%v.apk

Builds:
  - versionName: $version
    versionCode: $code
    commit: $commit
    subdir: app
    submodules: true
    sudo:
      - dpkg --add-architecture arm64
      - echo 'deb https://snapshot.debian.org/archive/debian/$snapshot trixie main' > /etc/apt/sources.list.d/snapshot.list
      - echo 'deb https://snapshot.debian.org/archive/debian/$snapshot trixie-updates main' >> /etc/apt/sources.list.d/snapshot.list
      - echo 'deb https://snapshot.debian.org/archive/debian/$snapshot trixie-backports main' >> /etc/apt/sources.list.d/snapshot.list
      - echo 'deb https://snapshot.debian.org/archive/debian-security/$snapshot trixie-security main' >> /etc/apt/sources.list.d/snapshot.list
      - echo 'Acquire::Check-Valid-Until "false";' > /etc/apt/apt.conf.d/51snapshot-valid
      - 'printf "Package: *\nPin: origin snapshot.debian.org\nPin-Priority: 1001\n" > /etc/apt/preferences.d/snapshot'
      - apt-get update
      - apt-get install -y --no-install-recommends --allow-downgrades $packages
    gradle:
      - yes
    prebuild:
      - ../tools/setup.sh
      - sed -i -e 's/-Xmx4g/-Xmx2g/' ../gradle.properties
    scandelete:
      - runtime
    build: ../runtime/build.sh --here all
    ndk: $ndk

AllowedAPKSigningKeys: 0e301617d64bc294bcc2d1dbee71a8c83f8fcc7b7c3616edc26e9b2e89c7e35f

AutoUpdateMode: Version
UpdateCheckMode: Tags ^v[0-9.]+$
UpdateCheckData: gradle.properties|versionCode=(\d+)|.|versionName=(.+)
CurrentVersion: $version
CurrentVersionCode: $code
EOF
