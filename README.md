# Pocket Foundry

[![Release](https://img.shields.io/github/v/release/JulioFerrero/pocket-foundry)](https://github.com/JulioFerrero/pocket-foundry/releases/latest)
[![F-Droid](https://img.shields.io/f-droid/v/dev.pocketfoundry)](https://f-droid.org/packages/dev.pocketfoundry/)
[![Downloads](https://img.shields.io/github/downloads/JulioFerrero/pocket-foundry/total)](https://github.com/JulioFerrero/pocket-foundry/releases)
[![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)](#getting-started)
[![License](https://img.shields.io/github/license/JulioFerrero/pocket-foundry)](LICENSE)
[![Website](https://img.shields.io/badge/website-pocketfoundry.dev-1f6feb)](https://pocketfoundry.dev)
[![StandWithUkraine](https://raw.githubusercontent.com/vshymanskyy/StandWithUkraine/main/badges/StandWithUkraine.svg)](https://github.com/vshymanskyy/StandWithUkraine/blob/main/docs/README.md)

**Play your own copy of Factorio on Android.** The official Linux ARM64 build runs on the phone itself: no
emulation, no streaming, no game files in the app.

| | |
|---|---|
| ![Welcome: Pocket Foundry's blueprint](fastlane/metadata/android/en-US/images/phoneScreenshots/7-welcome.jpg) | ![Importing: the blueprint built as the import goes](fastlane/metadata/android/en-US/images/phoneScreenshots/3-importing.jpg) |
| ![Home over a factory drawn from your own copy](fastlane/metadata/android/en-US/images/phoneScreenshots/2-home.jpg) | ![Playing with the on-screen controller](fastlane/metadata/android/en-US/images/phoneScreenshots/1-playing.jpg) |

## Getting started

1. Install Pocket Foundry from [F-Droid](https://f-droid.org/packages/dev.pocketfoundry/) or with
   [Obtainium](https://github.com/ImranR98/Obtainium), which both bring each new version, or the APK from
   [Releases](https://github.com/JulioFerrero/pocket-foundry/releases).

   <a href="https://f-droid.org/packages/dev.pocketfoundry/"><img src="docs/badges/f-droid.png" alt="Get it on F-Droid" width="161" height="48"></a>
   <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.pocketfoundry%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FJulioFerrero%2Fpocket-foundry%22%2C%22author%22%3A%22JulioFerrero%22%2C%22name%22%3A%22Pocket%20Foundry%22%7D"><img src="docs/badges/obtainium.png" alt="Get it on Obtainium" width="161" height="48"></a>

2. Buy Factorio on [factorio.com](https://factorio.com/buy) or Steam.
3. Open Pocket Foundry and tap **Download**, then sign in on factorio.com's own page, through Steam if you bought it
   there: the game downloads and imports itself. Or download the **Linux (arm64) .tar.xz** from
   [factorio.com/download](https://factorio.com/download) yourself (the game, not the headless server), tap **Import**
   and pick the file.
4. **Continue** your newest save or open the **Main menu**.

Needs Android 10 or later. Pocket Foundry doesn't check for updates itself: F-Droid or Obtainium does. F-Droid builds
each release from the source a few days after GitHub, the betas aside, and publishes the same APK, so you can move
between them without reinstalling. Coming from 0.8? 0.9 is a new app: remove the old Pocket Foundry in Obtainium and
add it again.

Releases, on GitHub and on F-Droid, are signed with the certificate whose SHA-256 is
`0e301617d64bc294bcc2d1dbee71a8c83f8fcc7b7c3616edc26e9b2e89c7e35f`.

## Phones

252 phones play so far, and more than half of them have a Mali GPU. Pocket Foundry picks the driver for the phone's
GPU by itself. If it doesn't start, the next game uses the next one.

| GPU | Found in | Plays on | Runs with |
|---|---|---|---|
| Mali | MediaTek, Google Tensor, older Exynos | 129 phones, G52 to G925 | The phone's own Vulkan or OpenGL ES, or a community PanVK |
| Adreno 6xx and newer | Snapdragon | 111 phones, 610 to 850 | Turnip, or Freedreno |
| Xclipse | Exynos (Galaxy S24, S25, A56) | 7 phones | RADV for Xclipse |
| PowerVR | Pixel 10, 11 | Pixel 10 Pro, Pixel 10 Pro XL, Pixel 11 | The phone's own Vulkan or OpenGL ES |
| Adreno 5xx and older | Older Snapdragon | Not tested yet | The phone's own driver, then the CPU |

**Loads, but slow?** It may be on the CPU, where the game ends up when no GPU driver starts, not even Phone's OpenGL ES.
**Settings -> Driver** shows which one is in use and how the last game with each went.
[Phones and drivers](docs/phones.md) has every phone, its driver and FPS.

## More

- [Playing](docs/playing.md): controls, controllers, settings, saves and game files
- [Phones and drivers](docs/phones.md)
- [Building and how it works](docs/building.md)

Something wrong, or it works on your phone? Tap Report on the Logs screen to send the logs privately, or
[open an issue](https://github.com/JulioFerrero/pocket-foundry/issues) with what the Logs screen shows (its Copy button
takes it all). Nothing leaves the phone on its own: reports go only when you tap Send, and the game results Pocket
Foundry asks to share after your first game only once you say yes ([what they hold](docs/playing.md#settings),
[privacy](https://pocketfoundry.dev/privacy/)).

## Licence

GPL-3.0-only, as Termux:X11 is. Also bundled: glibc (LGPL-2.1), Mesa (MIT), SDL (zlib), liblzma (0BSD), libzstd (BSD-3-Clause),
Titillium Web (OFL-1.1), Apache Commons Compress, AndroidX and OkHttp (Apache-2.0), and for Steam Cloud, JavaSteam (MIT)
with Protocol Buffers (BSD-3-Clause). The phone's own drivers load through
[libhybris](https://github.com/taowen/libhybris) (Apache-2.0), whose Vulkan libraries (GPL-3.0) include
[MaliBridge by ASEbrahim](https://github.com/ASEbrahim/MaliBridge), and older phones' drivers get Khronos's timeline
semaphore layer from [Vulkan-ExtensionLayer](https://github.com/KhronosGroup/Vulkan-ExtensionLayer) (Apache-2.0).

Factorio is © Wube Software. Pocket Foundry isn't affiliated with Wube and includes none of its files; the game
screenshots, the launcher's panels and buttons and the Home screen show art from the player's own copy.
