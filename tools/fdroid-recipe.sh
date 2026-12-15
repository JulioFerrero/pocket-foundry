#!/bin/bash
# fdroiddata's CI wants the file as \`fdroid rewritemeta\` writes it, long lines wrapped its way.
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/props.sh
commit=$(git rev-parse "${1:-HEAD}^{commit}")
repo=${2:-https://github.com/JulioFerrero/pocket-foundry.git}
gradle=$(git show "$commit:gradle.properties")
version=$(prop /dev/stdin versionName <<< "$gradle")
code=$(prop /dev/stdin versionCode <<< "$gradle")
ndk=$(ndk_version "$commit")
# The recipe's sudo lines run before our source is there.
deps() { git show "$commit:runtime/deps.sh" | bash -s -- "$@"; }
packages=$(deps --list amd64 | fold -s -w 100 | sed -e 's/ *$//' -e '2,$s/^/        /')
# YAML reads ": " as a key, so a file with one in its lines goes in one quoted printf.
sources=$(deps --sources | awk -v q="'" '
    function flush(    i, all) {
        if (yaml) {
            for (i = 1; i <= n; i++) all = all line[i] "\\n"
            print "      - " q "printf \"" all "\" > " file q
        } else
            for (i = 1; i <= n; i++) print "      - echo " q line[i] q (i > 1 ? " >> " : " > ") file
        n = yaml = 0
    }
    $1 != file { flush(); file = $1 }
    { line[++n] = substr($0, length($1) + 2); if (line[n] ~ /: /) yaml = 1 }
    END { flush() }')
[ -n "$version" ] && [ -n "$code" ] && [ -n "$ndk" ] && [ -n "$packages" ] && [ -n "$sources" ] ||
    { echo "No version, NDK, packages or apt sources found" >&2; exit 1; }

# In the submodules F-Droid's scanner flags text it takes for binaries by their names (glibc's Hurd linker scripts, a
# test ld.so.conf and its info directory, libhybris's symbol lists), test data (charsets, time zones, freedreno traces)
# and a file of SDL's Xcode folder, and JavaSteam's recorded Steam messages; the build needs none of it.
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
$sources
      - apt-get update
      - apt-get install -y --no-install-recommends --allow-downgrades $packages
    gradle:
      - yes
    prebuild:
      - ../tools/setup.sh
      - sed -i -e 's/-Xmx4g/-Xmx2g/' ../gradle.properties
    scandelete:
      - runtime
      - third_party/javasteam/src/test/resources
    build: ../runtime/build.sh --here all
    ndk: $ndk

AllowedAPKSigningKeys: $CERTIFICATE

AutoUpdateMode: Version
UpdateCheckMode: Tags ^v[0-9.]+$
UpdateCheckData: gradle.properties|versionCode=(\d+)|.|versionName=(.+)
CurrentVersion: $version
CurrentVersionCode: $code
EOF
