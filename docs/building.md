# Building and how it works

## How it works

- **Your copy, imported:** the archive is unpacked into Pocket Foundry's private storage. The APK carries none of Factorio.
- **A small Linux runtime:** glibc built for Android's paths, Termux:X11's X server as the screen and a tiny window
  manager. The game binary itself is never modified.
- **Graphics drivers:** the game's OpenGL reaches the GPU through Mesa's Zink on a Vulkan driver (Turnip, PanVK, RADV,
  or the phone's own through libhybris), Mesa's Freedreno, or MobileGlues on the phone's own OpenGL ES.
  [Phones and drivers](phones.md) has each one.
- **Sound and controls through SDL:** the game's static SDL3 hands over to Pocket Foundry's SDL 3.4 through SDL's
  dynamic API. That SDL plays audio through the app, adds a virtual gamepad driven by the on-screen controller or a
  real one, and paces frames for the 30 FPS cap. It also tells the game how many pixels make a display point, so the
  UI scale you pick in Factorio looks the same at every resolution. Touch reaches the game through the X server, as
  a mouse.
- **The launcher:** drawn with Factorio's own GUI sprites, read from your copy (`data/core/graphics/gui-new.png`, cut
  where the game's `style.lua` says). Behind it, Pocket Foundry's own blueprint, built piece by piece while the game
  imports, then a working factory drawn from the sprites in your copy.

## Building

```sh
git submodule update --init --recursive              # the sources: Termux:X11, and the runtime's (glibc, Mesa, SDL...)
tools/setup.sh                                       # Termux:X11 with Pocket Foundry's patches (stashing changes)
runtime/build.sh all                                 # the Linux runtime, in an arm64 Docker container
runtime/build.sh --here all                          # or on this Debian 13 machine, after runtime/deps.sh as root
tools/build.sh                                       # the debug APK (on a Mac, with GNU patch: brew install gpatch)
tools/build.sh :app:assembleRelease                  # the release APK
```

Every source comes from this repository: the runtime's are submodules in its pieces' folders (`runtime/mesa/src`
and so on), pinned to a commit, and the build downloads none. Debian's packages come from one snapshot of Debian,
`SNAPSHOT` in [runtime/deps.sh](../runtime/deps.sh), so the same commit builds the same bytes later, here and on
F-Droid's build server: `runtime/deps.sh --sources` prints its apt sources and pin, which both the Docker image and
F-Droid's recipe use.

Builds are signed with Pocket Foundry's key when `../pocketfoundry-keys/keystore.properties` exists (or
`$POCKETFOUNDRY_SIGNING` points at one; relative paths start at the repo root), otherwise with the usual debug
key. `tools/release.sh check` checks a release APK's signature against the certificate in `tools/props.sh`.

The runtime also needs the Android NDK the app is built with. Its shader compiler turns the texture converter's
source into what the GPU runs ([runtime/hybris/shaders.sh](../runtime/hybris/shaders.sh)), so a patch to it only has
the source.

## Releasing

Changes go to `dev` first. There, `tools/release.sh 0.8.17-beta.1` bumps the version and pushes a tag; GitHub
builds it from source as F-Droid's build server does ([release.yml](../.github/workflows/release.yml): the tests,
then [tools/fdroid-build.sh](../tools/fdroid-build.sh) in F-Droid's image with the recipe from
[tools/fdroid-recipe.sh](../tools/fdroid-recipe.sh)), signs it with Pocket Foundry's key and publishes a
pre-release, which Obtainium skips unless Include prereleases is on. Once the betas work, merge `dev` into `main`
and run `tools/release.sh 0.8.17` there for the release. A release needs its news for F-Droid first, in
`fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` (500 characters at most); release.sh says which.

Every APK carries a build attestation: `gh attestation verify pocket-foundry-0.8.17.apk -R JulioFerrero/pocket-foundry`
shows the commit and the run that built it. The build signs with Pocket Foundry's key from the repository's Actions
secrets: `POCKETFOUNDRY_KEYSTORE` (the keystore, base64) and `POCKETFOUNDRY_STORE_PASSWORD`, `_KEY_ALIAS`,
`_KEY_PASSWORD`.

## Helping

Open fronts, beyond testing on your phone:

- **GPUs nobody has reported yet:** Adreno 5xx, PowerVR other than the Pixel 10's, and the newest Malis (G1).
- **Slower Malis:** a few play at 17-46 FPS, like the Galaxy S10 and the Redmi Note 9; their Logs help find why.
- **Other screens:** foldables, 4:3, tablets, and the on-screen controls on them.
- **Other Android skins:** how each treats a game running in the background.
