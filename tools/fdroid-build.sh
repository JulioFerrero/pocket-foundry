#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
SRC=$PWD
source /etc/profile.d/bsenv.sh
source tools/props.sh
export ANDROID_HOME=/opt/android-sdk serverwebroot=/tmp
appid=dev.pocketfoundry
code=$(prop gradle.properties versionCode)

# fdroid build clones this checkout as F-Droid's vagrant user.
git config --system --add safe.directory '*'
git submodule update -q --init third_party/termux-x11
# Its clone takes every submodule from copies of their commits alone.
tools/source-copies.sh "$home_vagrant/sources" "$home_vagrant/.gitconfig"
# runtime/build.sh keeps and reuses pieces there.
[ -z "${RUNTIME_CACHE:-}" ] || { mkdir -p "$RUNTIME_CACHE" && chown -R vagrant "$RUNTIME_CACHE"; }
mkdir -p "$home_vagrant/metadata" "$home_vagrant/tmp" "$home_vagrant/.android"
# With Binaries and AllowedAPKSigningKeys, fdroid build compares its APK with our release, not out yet.
tools/fdroid-recipe.sh HEAD "$SRC" | grep -v -e '^Binaries:' -e '^AllowedAPKSigningKeys:' \
    > "$home_vagrant/metadata/$appid.yml"

apt-get update -qq
apt-get install -qq -y --no-install-recommends sudo openjdk-21-jdk-headless > /dev/null
update-alternatives --set java /usr/lib/jvm/java-21-openjdk-amd64/bin/java
sdkmanager "platform-tools" "build-tools;$BUILD_TOOLS" > /dev/null
[ -d "$fdroidserver" ] || git clone -q --depth 1 https://gitlab.com/fdroid/fdroidserver.git "$fdroidserver"
git -C "$home_vagrant/gradlew-fdroid" pull -q
mkdir -p "$home_vagrant/.gradle/init.d" && cp tools/central-mirror.gradle "$home_vagrant/.gradle/init.d/"
chown -R vagrant "$home_vagrant"

cd "$home_vagrant"
# fdroid build runs the recipe's sudo lines, then takes sudo away for the build itself.
sudo --preserve-env --user vagrant env PATH="$fdroidserver:$PATH" PYTHONPATH="$fdroidserver:$fdroidserver/examples" \
    PYTHONUNBUFFERED=true HOME="$home_vagrant" GRADLE_USER_HOME="$home_vagrant/.gradle" \
    fdroid build --verbose --test --refresh-scanner --on-server --no-tarball "$appid:$code"
mkdir -p "$SRC/build/fdroid"
cp "$home_vagrant/tmp/${appid}_$code.apk" "$SRC/build/fdroid/"
echo "built: build/fdroid/${appid}_$code.apk"
