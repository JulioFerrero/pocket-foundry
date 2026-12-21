#!/bin/bash
# Versions before 0.8.18 have their own update check (Updates.kt, since removed), which reads the version, the assets'
# names and the notes' "Since" list.
set -euo pipefail
cd "$(dirname "$0")/.."
source tools/props.sh
fail() { echo "$*" >&2; exit 1; }
VERSION='^[0-9]+\.[0-9]+(\.[0-9]+)?(-beta\.[0-9]+)?$'
beta() { case $1 in *-beta.*) return 0 ;; *) return 1 ;; esac; }
bump() { echo "Pocket Foundry $1"; }

case ${1:-} in check|publish|notes) mode=$1; version=${2:-} ;; *) mode=tag; version=${1:-} ;; esac
grep -Eq "$VERSION" <<< "$version" ||
    fail "usage: $0 [check|publish|notes] <version: 0.8.17-beta.1 from dev, 0.8.17 from main>"
tag=v$version
name=pocket-foundry-$version.apk
out=build/release
apk=${APK:-app/build/outputs/apk/release/app-release.apk}

case $mode in
tag)
    if beta "$version"; then branch=dev; else branch=main; fi
    [ "$(git branch --show-current)" = $branch ] || fail "$version comes from $branch."
    [ -z "$(git status --porcelain --ignore-submodules=dirty)" ] || fail "Commit or stash your changes first."
    git fetch -q origin --tags
    [ "$(git rev-parse HEAD)" = "$(git rev-parse origin/$branch)" ] ||
        fail "$branch and origin/$branch differ: pull or push first."
    ! git rev-parse -q --verify "refs/tags/$tag" >/dev/null || fail "$tag already exists."

    code=$(prop gradle.properties versionCode)
    named=$(prop gradle.properties versionName)
    [ "$named" = "$version" ] || code=$((code + 1))
    # F-Droid builds releases, not betas, and shows each one's news from the fastlane folder, named by its versionCode.
    if ! beta "$version"; then
        news=fastlane/metadata/android/en-US/changelogs/$code.txt
        [ -f "$news" ] || fail "Write and commit $news first: what's new in $version, one change a line, for F-Droid and the release notes."
        [ "$(wc -m < "$news")" -le 500 ] || fail "$news is over F-Droid's 500 characters."
    fi

    sums=app/src/main/assets/factorio-sha256sums.txt
    if tools/factorio-sums.sh; then
        git diff --quiet -- $sums || git commit -q -m "Factorio's file sums as of $(date -u +%F)" -- $sums
    else
        echo "$tag keeps the Factorio sums it has." >&2
    fi

    if [ "$named" != "$version" ]; then
        sed -e "s/^versionCode=.*/versionCode=$code/" -e "s/^versionName=.*/versionName=$version/" gradle.properties \
            > gradle.properties.new
        mv gradle.properties.new gradle.properties
        git commit -q -m "$(bump "$version")" gradle.properties
    fi
    git tag -a "$tag" -m "$(bump "$version")"
    git push -q origin $branch "$tag"

    if [ $branch = main ] && git merge-base --is-ancestor origin/dev HEAD 2>/dev/null; then
        git push -q origin HEAD:dev
        git branch -f dev HEAD
    fi
    echo "GitHub builds and publishes $tag: https://github.com/JulioFerrero/pocket-foundry/actions"
    ;;
check)
    [ "$(prop gradle.properties versionName)" = "$version" ] || fail "gradle.properties isn't at $version."
    apksigner=$(ls -d "$ANDROID_HOME"/build-tools/*/apksigner | tail -1)
    signers=$("$apksigner" verify --print-certs "$apk") || fail "apksigner can't verify $apk."
    grep -qF "certificate SHA-256 digest: $CERTIFICATE" <<< "$signers" ||
        fail "The APK isn't signed with Pocket Foundry's key."
    game='(^|/)(data/(base|core)/|bin/(arm64|x64)/|factorio$)|level\.dat0$'
    files=$(unzip -Z1 "$apk") || fail "unzip can't list $apk."
    ! grep -Eq "$game" <<< "$files" || fail "The APK holds game files."
    files=$(unzip -p "$apk" assets/runtime.tar.xz | xz -dc | tar -t) || fail "Can't list the runtime in $apk."
    ! grep -Eq "$game" <<< "$files" || fail "The runtime holds game files."
    rm -rf "$out" && mkdir -p "$out"
    cp "$apk" "$out/$name"
    # The in-app updater of 0.8.17 and older only offers a release with a $name.sha256, and can't install this app
    # (dev.pocketfoundry since 0.9).
    (cd "$out" && sha256sum "$name" > SHA256SUMS)
    ;;
publish|notes)
    beta "$version" && prerelease=1 || prerelease=
    if [ -n "$prerelease" ]; then previous=$(git describe --tags --abbrev=0 "$tag^")
    else previous=$(git describe --tags --abbrev=0 --exclude='*-*' "$tag^"); fi
    repo=${GITHUB_SERVER_URL:-https://github.com}/${GITHUB_REPOSITORY:-JulioFerrero/pocket-foundry}
    if [ $mode = notes ]; then
        mkdir -p "$out"
        gh release download "$tag" -p SHA256SUMS -D "$out" --clobber
        run=${GITHUB_RUN_ID:+$repo/actions/runs/$GITHUB_RUN_ID}
        run=${run:-$(gh run list -b "$tag" -w release.yml -L 1 --json url -q '.[0].url')}
    else
        run=$repo/actions/runs/$GITHUB_RUN_ID
    fi
    notes=$out/notes.md
    changes=$(git log --reverse --no-merges --format='- %s' "$previous..$tag" -- app runtime third_party)
    news=fastlane/metadata/android/en-US/changelogs/$(git show "$tag:gradle.properties" | sed -n 's/^versionCode=//p').txt
    {
        if [ -n "$prerelease" ]; then
            echo "**Beta, for testing.** Install it by hand, or turn on Include prereleases for Pocket Foundry in Obtainium. It updates to the release once that's out."
            echo
        fi
        echo "**Since $previous:**"
        if [ -z "$prerelease" ] && [ -s "$news" ]; then sed -e '/^$/d' -e 's/^/- /' "$news"; else echo "$changes"; fi
        echo
        echo "**Install:** open \`$name\` on the phone (Android 10 or later), tap **Download** and sign in to factorio.com, through Steam too. Or import the Linux (arm64) .tar.xz from [factorio.com/download](https://factorio.com/download), the free demo too. Updates come through [F-Droid](https://f-droid.org/packages/dev.pocketfoundry/) or [Obtainium](https://github.com/ImranR98/Obtainium)."
        echo
        if [ -z "$prerelease" ]; then
            echo "<details><summary>Every change since $previous</summary>"
            echo
            echo "$changes"
            echo
            echo "</details>"
            echo
        fi
        echo "<details><summary>Drivers, updates and checking the download</summary>"
        echo
        echo "**Drivers:** Pocket Foundry asks before downloading a driver for your GPU from pocket-foundry-drivers: Turnip on Adreno 6xx or newer, experimental builds on some Mali and Xclipse GPUs, Phone's OpenGL ES (MobileGlues) or the CPU elsewhere. Without downloads it plays through Phone's OpenGL ES (MobileGlues), which comes with the app, Phone's Vulkan (experimental) or an imported one. The app holds no part of Factorio: you bring your own copy."
        echo
        echo "**Updates:** a new version installs over the last and keeps the game and saves. Pocket Foundry doesn't check for updates itself. F-Droid builds each release from the source a few days after GitHub and publishes the same APK, so you can move between them without reinstalling. Obtainium, given this repository's link, brings each one at once, and the betas too with Include prereleases. From 0.8, 0.9 installs as a new app next to the old one and brings its saves, mods and config over; in Obtainium, remove the old Pocket Foundry and add it again."
        echo
        echo "**Signing certificate (SHA-256):** \`$CERTIFICATE\`"
        echo
        echo "**Built on GitHub** from [$tag]($repo/tree/$tag), GPL-3.0, in [this run]($run): the APK and the runtime inside it (glibc, Mesa, libhybris, SDL, MobileGlues, Termux:X11's X server), from the sources and build scripts in \`runtime/\` and \`third_party/\` at that tag. To check a download came from that build: \`gh attestation verify $name -R ${GITHUB_REPOSITORY:-JulioFerrero/pocket-foundry}\`. SHA-256 of the APK: \`$(cut -d' ' -f1 "$out/SHA256SUMS")\`"
        echo
        echo "</details>"
    } > "$notes"
    if [ $mode = notes ]; then cat "$notes"; exit; fi
    gh release create "$tag" --verify-tag ${prerelease:+--prerelease} --title "Pocket Foundry $version" \
        --notes-file "$notes" "$out/$name" "$out/SHA256SUMS"
    ;;
esac
