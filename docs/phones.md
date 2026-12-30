# Phones and drivers

Pocket Foundry picks a graphics driver for your phone's GPU by itself and checks it before the first game, so most
phones need nothing from you. **Settings -> Driver** shows the one in use and lets you pick another.

![Settings -> Driver](../fastlane/metadata/android/en-US/images/phoneScreenshots/5-driver.jpg)

## What each GPU gets

| GPU | Picked first |
|---|---|
| Adreno 6xx and newer (Snapdragon) | Turnip |
| Mali-G615 | PanVK-kbase 26.3.1 |
| Mali-G77, G78 | PanVK-kbase RC3 |
| Mali-G76 | PanVK 1.2.9 |
| Xclipse (Samsung Exynos) | RADV for Xclipse |
| Mali-G52, G57, G610, G710 | Phone's OpenGL ES |
| Other Malis, PowerVR and other GPUs with Vulkan 1.1 | Phone's Vulkan |
| GPUs without Vulkan 1.1 (Adreno 5xx and older) | Phone's OpenGL ES |

If the first one can't play, the app moves on by itself: the next one for your GPU, then Phone's Vulkan, then
Phone's OpenGL ES (the other way round on the Malis above that get it first), then the CPU. A game that Android
closes for memory, or that ends while its sprites load (the driver loses the GPU, or Android closes the app without
saying why), is short of memory more than the driver's fault: the next one loads its sprites a step lower on the same
driver, Medium after High and Low after Medium. Only a game already on Low moves on to the next driver. Whatever the
app changes this way, the launcher shows when you're back, from what to what and why, and **Put back** gives you what
you had.

Where it comes down to Phone's Vulkan and Phone's OpenGL ES, the first start times both, in about 15 seconds, and
the one that drew faster plays.

## The check

Before the first game on a driver, and after each update, Pocket Foundry draws test pictures and the game's textures
with it. From what it sees, not from which GPU it is, it:

- turns off the driver features that draw wrong;
- keeps the textures compressed, a quarter of the memory (a driver that can't, fails);
- turns fast start off where the driver gives the textures back wrong;
- picks High or Medium sprites by the driver's free memory.

**Logs** says what it found.

## The drivers

- **Turnip:** Mesa's open Vulkan driver for Adreno, under Zink. Pocket Foundry is tested on it. **Freedreno**
  (OpenGL straight on the GPU) comes next: try it if the text looks garbled, as on the Adreno 642L.
- **PanVK:** Mesa's open Vulkan driver for Mali, in community builds by
  [zenithblue](https://github.com/zenithblue-oss/panvk-kbase-android) and
  [soulexit](https://github.com/soulexit/panvk-kirin990). Malis they weren't made for find them under **To try**.
- **RADV for Xclipse:** [JimVulkan](https://github.com/JimVulkan/radv-xclipse)'s driver for Samsung's GPUs.
- **Phone's Vulkan:** the Vulkan driver your phone already has, under Zink, loaded through
  [libhybris](https://github.com/taowen/libhybris), with [MaliBridge](https://github.com/ASEbrahim/MaliBridge)'s
  fixes for Mali. Malis from the G52 to the G925 and the Pixel 10's PowerVR play on it.
- **Phone's OpenGL ES:** the OpenGL ES driver your phone already has.
  [MobileGlues](https://github.com/MobileGL-Dev/MobileGlues) turns the game's OpenGL into it, without Zink or Vulkan.
  It needs nothing more than that, so every phone falls back on it before the CPU, and it comes with the app: it plays
  without downloads. It plays on Malis from the G52 to the G925, many at 60 FPS, and on Adreno. **Wait for each
  frame** in its settings can look smoother on a phone that already reaches 60 FPS. **Check** times it.
- **CPU:** draws on the processor, no GPU needed. Slow and hard on the battery; it sets Medium sprites, Light
  graphics and the lowest resolution.

They all come from [pocket-foundry-drivers](https://github.com/JulioFerrero/pocket-foundry-drivers), where CI builds
each one from source. With **Settings -> Driver downloads** on (the app asks once, after the import), it downloads
the one it picks, and a newer build when there is one; they come from outside F-Droid's checks. Without them it plays
on Phone's Vulkan, Phone's OpenGL ES (the app's own build) or an imported one. The community drivers are made and tested by others, and their bugs belong
to their developers.

## Picking a driver yourself

- **Use** switches to another driver. Using the one the app picked hands the choice back to it.
- **Options** pass `NAME=value` settings to a driver (`PANVK_DEBUG=…`, `TU_DEBUG=…`).
- **Import** takes a Linux (glibc) build: a `.tar.gz`, `.tar.xz`, `.zip` or the `.so` alone, or a MobileGlues
  package (`libmobileglues.so` and `libmgx11.so`). Android builds (AdrenoTools, Winlator) can't load in the game.
- **Slow?** If it says CPU, no GPU driver started on your phone:
  [open an issue](https://github.com/JulioFerrero/pocket-foundry/issues) with the Logs.

## Reported working

From players' reports, the game results players share, and tests on the vivo and on remote test phones. [pocketfoundry.dev/phones](https://pocketfoundry.dev/phones/) has them with a search and filters by brand and GPU; [phones.json](phones.json) is where they're kept.

### By brand

#### Anbernic

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Anbernic RG Slide | Mali-G57 | Phone's OpenGL ES | 60, Medium sprites |

#### AYN

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| AYN Thor | Adreno 740 | Freedreno | 60, High sprites |
|  |  | Turnip | 60 on a big factory |

#### Blackview

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Blackview BL9000 Pro | Mali-G77 | Phone's OpenGL ES | 30, its 30 FPS setting |

#### BQ

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| BQ 6861L Core | Mali-G57 | Phone's OpenGL ES | 31–54, Low sprites |

#### Cubot

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Cubot KingKong 9 | Mali-G57 | PanVK-kbase | 24–32, Medium sprites |
|  |  | Phone's OpenGL ES | 30–60, Medium sprites |

#### Fairphone

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Fairphone 5 | Adreno 643 | Phone's OpenGL ES | 30, Medium sprites |
| Fairphone 6 | Adreno 810 | Turnip | 60, High sprites |

#### Google

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Pixel 6 | Mali-G78 | PanVK-kbase 26.3.1 | 41–49, High sprites |
|  |  | PanVK-kbase RC3 | [Medium sprites](https://github.com/JulioFerrero/pocket-foundry/issues/11) |
| Pixel 6a | Mali-G78 | Phone's OpenGL ES | 58–60, Medium sprites |
| Pixel 7 | Mali-G710 | Phone's OpenGL ES | 60, High sprites |
|  |  | Phone's Vulkan | 55, Medium sprites |
| Pixel 8 | Mali-G715 | Phone's OpenGL ES | 60, Medium sprites |
|  |  | Phone's Vulkan | [60, Medium sprites](https://github.com/JulioFerrero/pocket-foundry/issues/13) |
| Pixel 8 Pro | Mali-G715 | Phone's OpenGL ES | 60, High sprites |
|  |  | PanVK-kbase 26.3.1 | [60](https://github.com/JulioFerrero/pocket-foundry/issues/113) |
| Pixel 9 Pro | Mali-G715 | Phone's OpenGL ES | 58–60 |
| Pixel 9 Pro XL | Mali-G715 | Phone's OpenGL ES | 42–60 |
| Pixel 9a | Mali-G715 | Phone's OpenGL ES | 60, Medium sprites |
| Pixel 10 | PowerVR | Phone's OpenGL ES | 53–55, Medium sprites |
| Pixel 10 Pro | PowerVR | Phone's Vulkan | 58–60, High sprites |
| Pixel 10 Pro Fold | PowerVR | Phone's Vulkan | 48–49, High sprites |
| Pixel 10 Pro XL | PowerVR | Phone's OpenGL ES | 20–39 |
| Pixel 10a | Mali-G715 | Phone's Vulkan | 60, Low sprites |
|  |  | Phone's OpenGL ES | 60, Medium sprites |
| Pixel 11 | PowerVR | Phone's Vulkan | [50–60](https://github.com/JulioFerrero/pocket-foundry/issues/65#issuecomment-7220899075) |

#### Honor

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| HONOR 90 | Adreno 644 | Turnip | 60 |
| HONOR 100 | Adreno 720 | Turnip | 43–45, High sprites |
| HONOR 200 | Adreno 720 | Freedreno | 43–60, Medium sprites |
|  |  | Turnip | 59–60, Medium sprites |
| HONOR 400 | Adreno 720 | Turnip | 60, High sprites |
| HONOR 400 Lite | PowerVR BXM-8-256 | Phone's OpenGL ES | 39, Medium sprites |
| HONOR 600 Lite | Mali-G610 | Phone's Vulkan | 60, Medium sprites; stopped after 8 min |
| HONOR Magic7 Lite | Adreno 710 | Turnip | 60, Medium sprites |
|  |  | Freedreno | 35, Medium sprites |
| HONOR WIN | Adreno 840 | Turnip | 60, High sprites |
| HONOR X6d 5G | Mali-G57 | Phone's OpenGL ES | 60, Medium sprites |
| HONOR X9a 5G | Adreno 619 | Turnip | 60, High sprites |

#### Huawei

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| HUAWEI Mate 30 | Mali-G76 | Phone's OpenGL ES | 60, Medium sprites |
| HUAWEI MatePad Pro (2019) | Mali-G76 | PanVK 1.2.9 | 17, its 30 FPS setting |
| HUAWEI nova 5T | Mali-G76 | Phone's OpenGL ES | 53–60 |
| HUAWEI nova 7 SE | Mali-G57 | Phone's OpenGL ES | 60, Medium sprites |
| HUAWEI nova 9 | Adreno 642L | Turnip | 59, Low sprites |
| HUAWEI nova 12i | Adreno 610 | Phone's OpenGL ES | 20–54, Medium sprites |
| HUAWEI P30 | Mali-G76 | PanVK 1.2.9 | [60](https://github.com/JulioFerrero/pocket-foundry/issues/56) |
| HUAWEI P50 | Adreno 660 | Turnip | Plays |

#### IIIF150

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| IIIF150 Raptor 5G | Mali-G68 | Phone's Vulkan | 30, its 30 FPS setting |

#### Infinix

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Infinix GT 20 Pro | Mali-G610 | Phone's OpenGL ES | 60, Medium sprites |
| Infinix GT 30 | Mali-G615 | PanVK-kbase 26.3.1 | 59, Medium sprites |
| Infinix GT 30 Pro | Mali-G615 | Phone's OpenGL ES | 57 |
| Infinix HOT 20S | Mali-G57 | PanVK-kbase 26.3.1 | 39–50, Low sprites |
| Infinix HOT 50 Pro | Mali-G57 | Phone's OpenGL ES | 36–60 |
| Infinix Hot 60i | Mali-G52 | Phone's Vulkan | [35–52, Medium sprites](https://github.com/JulioFerrero/pocket-foundry/issues/1) |
| Infinix NOTE 12 Pro | Mali-G57 | Phone's OpenGL ES | 60, Medium sprites |
| Infinix NOTE 30 | Mali-G57 | Phone's OpenGL ES | 52–60 |
| Infinix XPAD 20 | Mali-G52 | Phone's Vulkan | 19–27, Low sprites |

#### Lava

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Lava Blaze 2 5G | Mali-G57 | Phone's OpenGL ES | 59–60, Low sprites |

#### Lenovo

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Lenovo Idea Tab | Mali-G57 | Phone's OpenGL ES | 40–51, Medium sprites |
| Lenovo Legion Tab Gen 3 | Adreno 750 | Turnip | 60, High sprites |
| Lenovo Legion Tab Gen 5 | Adreno 840 | Turnip | 60, Medium sprites |
| Lenovo Tab P11 (2nd Gen) | Mali-G57 | Phone's OpenGL ES | 60, Medium sprites |
| Lenovo Tab P11 Pro (2nd Gen) | Mali-G77 | Phone's OpenGL ES | 59, Medium sprites |
| Lenovo Yoga Tab | Adreno 750 | Turnip | 60, High sprites |
| Lenovo Zhaoyang K11 | Mali-G57 | Phone's OpenGL ES | 24–55, High sprites |

#### Meta

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Meta Quest 3S | Adreno 740 | Phone's OpenGL ES | 60, Medium sprites |

#### Motorola

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| moto e32 | Mali-G57 | Phone's OpenGL ES | 30, Low sprites |
| moto g04s | Mali-G57 | Phone's OpenGL ES | 26–60, Low sprites |
| moto g34 5G | Adreno 619 | Turnip | 60, High sprites |
| moto g54 5G | PowerVR BXM-8-256 | Phone's OpenGL ES | [60, Medium sprites](https://github.com/JulioFerrero/pocket-foundry/issues/112) |
| moto g57 power | Adreno 710 | Turnip | 60, High sprites |
| moto g60 | Adreno 618 | Phone's OpenGL ES | 58, Medium sprites |
| Motorola Edge 30 | Adreno 642L | Turnip | 47–60, Medium sprites |
| Motorola Edge 30 Fusion | Adreno 660 | Turnip | 60, High sprites |
| Motorola Edge 40 Neo | Mali-G610 | Phone's OpenGL ES | 60, Medium sprites |
| Motorola Edge 60 Pro | Mali-G615 | PanVK-kbase 26.3.1 | 50–59 |
|  |  | Phone's OpenGL ES | 58 |
| Motorola Edge 70 Fusion | Adreno 810 | Turnip | 60, Low sprites |
| Motorola Signature 27 | Adreno 850 | Turnip | 60, High sprites |

#### Nothing

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| CMF Phone 2 Pro | Mali-G615 | Phone's Vulkan | 44–50, Medium sprites |
|  |  | Phone's OpenGL ES | 60, Low sprites |
| Nothing Phone (1) | Adreno 642L | Freedreno |  |
| Nothing Phone (2) | Adreno 730 | Turnip | 60, High sprites |
| Nothing Phone (2a) | Mali-G610 | Phone's OpenGL ES | 60, Medium sprites |
| Nothing Phone (3) | Adreno 825 | Phone's OpenGL ES | 60, Medium sprites |
|  |  | Freedreno | 58–59, High sprites |

#### nubia, REDMAGIC

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| nubia Neo 2 5G | Mali-G57 | Phone's OpenGL ES | 60 |
| REDMAGIC 9 Pro | Adreno 750 | Phone's OpenGL ES | 30, its 30 FPS setting |
| REDMAGIC 10 Pro | Adreno 830 | Turnip | 60, High sprites |
| REDMAGIC 12 Pro | Adreno 850 | Turnip | 60 at 1553×702, High sprites |

#### OnePlus

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| OnePlus 8 | Adreno 650 | Turnip | 55–57, Low sprites |
| OnePlus 8 Pro | Adreno 650 | Turnip | 30, Low sprites |
| OnePlus 12 | Adreno 750 | Turnip | 59–60, High sprites |
| OnePlus 15 | Adreno 840 | Turnip | 60, High sprites |
| OnePlus 15R | Adreno 829 | Turnip | 60, Medium sprites |
| OnePlus 16 | Adreno 850 | Turnip | 60, High sprites |
| OnePlus Ace 3 | Adreno 740 | Turnip | 59, High sprites |
| OnePlus Ace 3 Pro | Adreno 750 | Turnip | 45, High sprites |
| OnePlus Ace 6 | Adreno 830 | Turnip | Plays |
| OnePlus Nord 3 5G | Mali-G710 | Phone's OpenGL ES | [60, highest settings](https://github.com/JulioFerrero/pocket-foundry/issues/30) |
| OnePlus Nord 5 | Adreno 735 | Phone's OpenGL ES | 53–60, High sprites |
|  |  | Turnip | 46–60, High sprites |

#### OPPO

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| OPPO A5 2020 | Adreno 610 | Turnip | 26–30, Medium sprites |
| OPPO A5 Pro 5G | Mali-G615 | PanVK-kbase 26.3.1 | 54, High sprites |
|  |  | Phone's OpenGL ES | 46, Low sprites |
| OPPO A6t | Mali-G57 | Phone's OpenGL ES | 59–60, Medium sprites |
|  |  | Phone's Vulkan | 30–31, Low sprites |
| OPPO A53 | Adreno 610 | Phone's OpenGL ES | 58–59, Low sprites |
| OPPO A58 5G | Mali-G57 | Phone's OpenGL ES | 49–60, Medium sprites |
| OPPO K13 Turbo Pro | Adreno 825 | Turnip | 30–60, Medium sprites |
|  |  | Phone's OpenGL ES | 57–59 |
| OPPO Pad 5 Pro | Adreno 840 | Turnip | 60, High sprites |
| OPPO Pad SE | Mali-G57 | Phone's OpenGL ES | 59 at 960×600, 30 at 1920×1200, Medium sprites |
| OPPO Reno12 F 5G | Mali-G57 | Phone's OpenGL ES | 25–53, Medium sprites |

#### Oukitel

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Oukitel WP19 Pro | Mali-G57 | Phone's OpenGL ES | 40–58, Medium sprites |

#### realme

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| realme 7 | Mali-G76 | Phone's OpenGL ES | 59, Low sprites |
| realme 8 | Mali-G76 | Phone's OpenGL ES | 58–59, Medium sprites |
| realme 10 Pro+ | Mali-G68 | Phone's OpenGL ES | 23–59, Medium sprites |
| realme 11 | Mali-G57 | Phone's OpenGL ES | 30, its 30 FPS setting |
| realme 13+ 5G | Mali-G615 | Phone's OpenGL ES | 30, its 30 FPS setting |
| realme 14T 5G | Mali-G57 | Phone's OpenGL ES | 59, Medium sprites |
| realme 16 Pro | Mali-G615 | PanVK-kbase 26.3.1 | [60, High sprites](https://github.com/JulioFerrero/pocket-foundry/issues/35) |
| realme C25s | Mali-G52 | Phone's OpenGL ES | 59, Low sprites |
| realme C53 | Mali-G57 | Phone's OpenGL ES | 28–31, Low sprites |
| realme C61 | Mali-G57 | Phone's OpenGL ES | 52–57 |
| realme C71 | Mali-G57 | Phone's OpenGL ES | 59 |
| realme C85 Pro | Adreno 610 | Turnip | 58, Medium sprites |
| realme GT | Adreno 660 | Turnip | 59–60, High sprites |
| realme GT 2 Pro | Adreno 730 | Freedreno | 58–60 |
| realme GT Master Edition | Adreno 642L | Turnip | [15–60, crDroid ROM](https://github.com/JulioFerrero/pocket-foundry/issues/81) |
| realme GT Neo 3 | Mali-G610 | Phone's OpenGL ES | 60, Medium sprites |
| realme GT Neo 3T | Adreno 650 | Phone's OpenGL ES | 51–60 |
|  |  | Freedreno | 55–60, Low sprites |
| realme narzo 50A | Mali-G52 | Phone's OpenGL ES | 60, Low sprites; crashed after 39 min |
| realme P3 5G | Adreno 810 | Turnip | 56–60, Low sprites |
| realme P4 5G | Mali-G615 | Phone's OpenGL ES | 58–59 |
| realme P4 Power 5G | Mali-G615 | PanVK-kbase 26.3.1 | 59–60, High sprites |

#### Retroid

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Retroid Pocket 6 | Adreno 740 | Turnip | 60, High sprites |
| Retroid Pocket Duo | Adreno 722 | Phone's Vulkan | 58–60, High sprites |
| Retroid Pocket Duo Lite Plus | Adreno 722 | Freedreno | 60, High sprites |
| Retroid Pocket Flip 2 | Adreno 650 | Turnip |  |

#### Samsung

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Galaxy A05 | Mali-G52 | Phone's Vulkan | 41, Low sprites |
|  |  | Phone's OpenGL ES | 47–58, Low sprites |
| Galaxy A07 | Mali-G57 | Phone's Vulkan | 34–35, Medium sprites |
| Galaxy A14 | Mali-G52 | Phone's OpenGL ES | 30 |
| Galaxy A14 5G | Mali-G68 | Phone's OpenGL ES | 20–60 |
| Galaxy A15 | Mali-G57 | Phone's OpenGL ES | 60 |
| Galaxy A16 | Mali-G57 | Phone's Vulkan | 42, Medium sprites |
|  |  | PanVK-kbase 26.3.1 | 40, Low sprites |
| Galaxy A16 5G | Mali-G68 | Phone's OpenGL ES | 59, Medium sprites |
| Galaxy A22 5G | Mali-G57 | Phone's OpenGL ES | 46, Medium sprites |
|  |  | PanVK-kbase 26.3.1 | 39, Low sprites |
| Galaxy A22s 5G | Mali-G57 | Phone's OpenGL ES | 46, Medium sprites |
| Galaxy A24 | Mali-G57 | Phone's OpenGL ES | 52–60, Medium sprites |
| Galaxy A32 5G | Mali-G57 | Phone's OpenGL ES | 30, Low sprites |
| Galaxy A34 5G | Mali-G68 | Phone's Vulkan | 57–60 |
|  |  | Phone's OpenGL ES | [22–60, Medium sprites, Space Age](https://github.com/JulioFerrero/pocket-foundry/issues/53) |
| Galaxy A36 5G | Adreno 710 | Turnip | 60, Medium sprites |
| Galaxy A37 5G | Xclipse 530 | RADV for Xclipse | 30, its 30 FPS setting |
| Galaxy A51 | Mali-G72 | Phone's OpenGL ES | 51–59, Medium sprites |
| Galaxy A52s 5G | Adreno 642L | Turnip | 60, Low sprites; out of memory after 40 min |
| Galaxy A54 | Mali-G68 | Phone's Vulkan | [60](https://github.com/JulioFerrero/pocket-foundry/issues/64) |
| Galaxy A55 5G | Xclipse 530 | RADV for Xclipse | 26–30 |
| Galaxy A56 | Xclipse 540 | RADV for Xclipse | [54–59](https://github.com/JulioFerrero/pocket-foundry/issues/62) |
| Galaxy A71 | Adreno 618 | Turnip | 15–60, Medium sprites |
|  |  | Phone's OpenGL ES | 56–60, Medium sprites |
| Galaxy M32 | Mali-G52 | Phone's OpenGL ES | 30–39, Medium sprites |
| Galaxy S9+ | Mali-G72 | PanVK | 49, Low sprites |
|  |  | Phone's OpenGL ES | 60, Medium sprites |
| Galaxy S10 | Mali-G76 | PanVK 1.2.9 | 17–37 |
| Galaxy S10e | Mali-G76 | Phone's OpenGL ES | 60 |
| Galaxy S20 | Mali-G77 | Phone's Vulkan | [40–60, 60 on low settings](https://github.com/JulioFerrero/pocket-foundry/issues/101) |
|  |  | PanVK-kbase RC3 | 37–45 |
| Galaxy S20 FE | Adreno 650 | Phone's OpenGL ES | 59–60, High sprites |
|  |  | Turnip | 60, High sprites |
| Galaxy S21 5G | Adreno 660 | Turnip | 60, Medium sprites |
| Galaxy S21 FE | Adreno 660 | Turnip | 60, High sprites |
|  |  | Freedreno | 59–60, Low sprites |
|  |  | Phone's OpenGL ES | 60, Medium sprites |
| Galaxy S22 | Adreno 730 | Turnip | 60 |
| Galaxy S23 | Adreno 740 | Turnip | 60 |
| Galaxy S23 FE | Adreno 730 | Turnip | 60, Low sprites |
| Galaxy S23 Ultra | Adreno 740 | Turnip | 60 |
| Galaxy S23+ | Adreno 740 | Turnip | 30, its 30 FPS setting |
| Galaxy S24 | Adreno 750 | Turnip | 60, High sprites |
| Galaxy S24 (Exynos) | Xclipse 940 | RADV for Xclipse | 30–60, Medium sprites |
| Galaxy S24 FE | Xclipse 940 | Phone's OpenGL ES | [53–55](https://github.com/JulioFerrero/pocket-foundry/issues/102) |
|  |  | RADV for Xclipse | [60, maximum graphics](https://github.com/JulioFerrero/pocket-foundry/issues/94) |
| Galaxy S24 Ultra | Adreno 750 | Turnip | 60, Medium sprites |
| Galaxy S25 | Adreno 830 | Phone's Vulkan | 59–60, High sprites |
|  |  | Turnip | 60 |
| Galaxy S25 FE | Xclipse 940 | RADV for Xclipse | [60](https://github.com/JulioFerrero/pocket-foundry/issues/18) |
| Galaxy S25 Ultra | Adreno 830 | Turnip | [60](https://github.com/JulioFerrero/pocket-foundry/issues/69) |
| Galaxy S26 | Xclipse 960 | Phone's OpenGL ES | 60, Medium sprites |
|  |  | RADV for Xclipse | 60, High sprites |
| Galaxy S26 Ultra | Adreno 840 | Phone's Vulkan | 30, its 30 FPS setting |
|  |  | Turnip | 60, High sprites |
| Galaxy Tab A9 | Mali-G57 | Phone's OpenGL ES | 60, Medium sprites |
| Galaxy Tab A9+ | Adreno 619 | Phone's OpenGL ES | 60, Medium sprites |
|  |  | Turnip | 60, Medium sprites |
| Galaxy Tab A11+ | Mali-G615 | PanVK-kbase 26.3.1 | 60, Medium sprites |
| Galaxy Tab S6 Lite | Mali-G72 | Phone's Vulkan | [29–60, Medium sprites](https://github.com/JulioFerrero/pocket-foundry/issues/59) |
| Galaxy Tab S7 FE | Adreno 642L | Turnip | 42 at 2560×1600, Medium sprites; out of memory after 20 min |
| Galaxy Tab S8 | Adreno 730 | Turnip | 60, Medium sprites |
| Galaxy Tab S9 | Adreno 740 | Turnip | 60, Medium sprites |
| Galaxy Tab S9 FE+ | Mali-G68 | Phone's Vulkan | 22 at 2560×1600, High sprites; stopped after 23 min |
| Galaxy Tab S10 FE | Xclipse 540 | Phone's Vulkan | 59, Medium sprites |
|  |  | RADV for Xclipse | 23–60, High sprites |
| Galaxy Tab S10 Ultra | Mali-G720 | Phone's OpenGL ES | Plays |
| Galaxy XCover7 | Mali-G57 | Phone's OpenGL ES | 55–60 |
| Galaxy Z Flip5 | Adreno 740 | Freedreno | 60, Medium sprites |
| Galaxy Z Fold7 | Adreno 830 | Turnip | 60, High sprites |
|  |  | Phone's OpenGL ES | 60, Medium sprites |
| Galaxy Z Fold8 | Adreno 840 | Turnip | 60 |
| Galaxy Z Fold8 Ultra | Adreno 840 | Turnip | 60 |
|  |  | Turnip | Folded and unfolded |

#### Sony

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Xperia 5 IV | Adreno 730 | Phone's OpenGL ES | 30, its 30 FPS setting |
| Xperia 10 III | Adreno 619 | Turnip | 60, Medium sprites |

#### Tecno

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Tecno Camon 19 | Mali-G52 | Phone's OpenGL ES | 22–60, Low sprites |
|  |  | Phone's Vulkan | 21, Low sprites |
| Tecno Camon 19 Neo | Mali-G52 | Phone's OpenGL ES | 56, Low sprites |
| Tecno Camon 20 Pro | Mali-G57 | Phone's OpenGL ES | 28–30, its 30 FPS setting |
| Tecno Camon 40 Pro 5G | Mali-G615 | Phone's OpenGL ES | 58, Medium sprites |
| Tecno Camon 50 Ultra | Mali-G615 | Phone's OpenGL ES | [60](https://github.com/JulioFerrero/pocket-foundry/issues/76) |
| Tecno Pova 4 Pro | Mali-G57 | Phone's OpenGL ES | 60, Medium sprites |
| Tecno Pova 6 Neo | Mali-G57 | Phone's OpenGL ES | 60 |
| Tecno Pova 6 Pro 5G | Mali-G57 | Phone's OpenGL ES | 44–60, Medium sprites |
| Tecno Pova 7 Ultra 5G | Mali-G615 | PanVK-kbase 26.3.1 | 57–58, Medium sprites |
|  |  | Phone's OpenGL ES | [60, Medium sprites](https://github.com/JulioFerrero/pocket-foundry/issues/77) |
| Tecno Spark 30 | Mali-G52 | Phone's Vulkan | 36–45, Medium sprites |
|  |  | Phone's OpenGL ES | 59 |
| Tecno Spark Go 1 | Mali-G57 | Phone's OpenGL ES | 33–47, Low sprites |
| Tecno Spark Go 2024 | Mali-G57 | Phone's OpenGL ES | 34–60, Low sprites |

#### Ulefone

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Ulefone Armor 33 | Mali-G57 | Phone's OpenGL ES | 47–60 |

#### vivo, iQOO

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| iQOO Neo10 Pro | Mali-G925 | Phone's Vulkan | 51–55, Medium sprites |
| iQOO Neo10 Pro+ | Adreno 830 | Turnip | 54–60, High sprites |
| iQOO Neo11 | Adreno 830 | Turnip | 60, High sprites |
| iQOO Neo 10 | Adreno 825 | Phone's OpenGL ES | 60, Medium sprites |
| iQOO Z10 5G | Adreno 810 | Turnip | 55–58 |
| iQOO Z10 Lite 5G | Mali-G57 | Phone's OpenGL ES | 60, Medium sprites |
| iQOO Z10 Turbo+ | Mali-G925 | Phone's OpenGL ES | 57–60, Medium sprites |
| vivo V50 Lite 5G | Mali-G57 | Phone's Vulkan | 43–45, High sprites |
| vivo X200 Pro | Mali-G925 | Phone's OpenGL ES | 60, Medium sprites |
| vivo X200 Ultra | Adreno 830 | Phone's OpenGL ES | 60, High sprites |
|  |  | Turnip | 60 |
| vivo Y33s | Mali-G52 | Phone's OpenGL ES | 15–23, its 30 FPS setting |

#### Wacom

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| Wacom MovinkPad 11 | Mali-G57 | Phone's OpenGL ES | 52, Medium sprites |

#### WIKO

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| WIKO Hi Enjoy 80 Plus | Adreno 613 | Turnip | 30, its 30 FPS setting |

#### Xiaomi, Redmi, POCO

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| POCO C65 | Mali-G52 | Phone's Vulkan | 32, Low sprites |
|  |  | Phone's OpenGL ES | 29–58, Low sprites |
|  |  | PanVK | 28–30, Low sprites |
| POCO C71 | Mali-G57 | Phone's OpenGL ES | 60, Low sprites |
| POCO C85 | Mali-G52 | Phone's OpenGL ES | 40, Medium sprites |
| POCO F1 | Adreno 630 | Turnip | 59–60, Medium sprites |
| POCO F3 | Adreno 650 | Turnip | [30–60, High sprites](https://github.com/JulioFerrero/pocket-foundry/issues/92) |
| POCO F5 | Adreno 725 | Turnip | 60, High sprites |
| POCO F5 Pro | Adreno 730 | Turnip | [60](https://github.com/JulioFerrero/pocket-foundry/issues/20) |
| POCO F6 | Adreno 735 | Turnip | 58–60, High sprites |
| POCO F6 Pro | Adreno 740 | Turnip | 60, Low sprites |
| POCO F7 | Adreno 825 | Turnip | 60, High sprites |
| POCO F7 Pro | Adreno 750 | Turnip | 60, High sprites |
| POCO F8 Pro | Adreno 830 | Turnip | 60, High sprites |
| POCO F8 Ultra | Adreno 840 | Turnip | 60, Medium sprites |
| POCO F9 Ultra | Adreno 840 | Phone's OpenGL ES | 60 |
|  |  | Phone's OpenGL ES | 60 |
| POCO M3 Pro 5G | Mali-G57 | Phone's OpenGL ES | 30, its 30 FPS setting |
| POCO M6 Pro 4G | Mali-G57 | Phone's OpenGL ES | 22–39, Low sprites |
|  |  | Phone's Vulkan | [50–60](https://github.com/JulioFerrero/pocket-foundry/issues/51) |
| POCO M8 5G | Adreno 710 | Phone's OpenGL ES | 59–60, Medium sprites |
|  |  | Turnip | 34–60 |
| POCO M8 Pro 5G | Adreno 810 | Turnip | 60, High sprites |
| POCO Pad | Adreno 710 | Phone's OpenGL ES | 60, Medium sprites |
|  |  | Freedreno | 30–36, Medium sprites |
| POCO X5 5G | Adreno 619 | Turnip | 30, its 30 FPS setting |
| POCO X5 Pro 5G | Adreno 642L | Turnip | 34–60, Low sprites |
|  |  | Freedreno | [Plays](https://github.com/JulioFerrero/pocket-foundry/issues/36) |
| POCO X6 | Adreno 710 | Freedreno | 30, its 30 FPS setting |
|  |  | Turnip | 60 |
| POCO X6 Pro | Mali-G615 | Phone's OpenGL ES | 58–60, Medium sprites |
|  |  | PanVK-kbase 26.3.1 | 60, High sprites |
|  |  | Phone's Vulkan | [60](https://github.com/JulioFerrero/pocket-foundry/issues/10) |
| POCO X7 | Mali-G615 | Phone's OpenGL ES | 58–60, High sprites |
| POCO X7 Pro | Mali-G720 | Phone's Vulkan | 58–60 at 1567×705, 43 at 2712×1220, Low sprites |
|  |  | Phone's OpenGL ES | 60, Medium sprites |
| POCO X8 | Adreno 710 | Turnip | 59–60, High sprites |
| POCO X8 Pro | Mali-G720 | Phone's OpenGL ES | 60, Medium sprites |
| Redmi 9 | Mali-G52 | Phone's OpenGL ES | 35–45, Low sprites |
| Redmi 9 Prime | Mali-G52 | Phone's OpenGL ES | 59 |
| Redmi 10C | Adreno 610 | Turnip | 55–60, Medium sprites |
| Redmi 10X 4G | Mali-G52 | Phone's OpenGL ES | 30, its 30 FPS setting |
| Redmi 12 | Mali-G52 | Phone's OpenGL ES | 45–60 |
| Redmi 12C | Mali-G52 | Phone's OpenGL ES | [30–45](https://github.com/JulioFerrero/pocket-foundry/issues/118) |
|  |  | Phone's OpenGL ES | [50–60](https://github.com/JulioFerrero/pocket-foundry/issues/71) |
| Redmi 13C | Mali-G52 | Phone's OpenGL ES | [60](https://github.com/JulioFerrero/pocket-foundry/issues/78) |
| Redmi 13x | Mali-G52 | Phone's OpenGL ES | 49–59, Medium sprites |
| Redmi 14C | Mali-G52 | Phone's Vulkan | 26–29, Low sprites |
|  |  | Phone's OpenGL ES | 30, Medium sprites |
| Redmi 15 | Adreno 610 | Turnip | 52, Medium sprites |
| Redmi 15C | Mali-G52 | Phone's OpenGL ES | 44, Low sprites |
| Redmi A5 | Mali-G57 | Phone's OpenGL ES | 41–48, Low sprites |
| Redmi K50 | Mali-G610 | Phone's OpenGL ES | 58–59 |
| Redmi K50G | Adreno 730 | Turnip | 60, Low sprites |
| Redmi K50i | Mali-G610 | Phone's OpenGL ES | 60, Medium sprites |
|  |  | Phone's Vulkan | 30, its 30 FPS setting |
| Redmi K60 | Adreno 730 | Turnip | 60, Medium sprites |
| Redmi K70 Ultra | Mali-G720 | Phone's OpenGL ES | 60, Medium sprites |
| Redmi K80 | Adreno 750 | Turnip | 60, High sprites |
| Redmi K80 Ultra | Mali-G925 | Phone's OpenGL ES | 60 |
| Redmi Note 9 | Mali-G52 | Phone's OpenGL ES | 29, Medium sprites |
|  |  | PanVK 1.2.9 | [25–32](https://github.com/JulioFerrero/pocket-foundry/issues/21) |
| Redmi Note 9 Pro | Adreno 618 | Phone's OpenGL ES | 60, Low sprites |
| Redmi Note 10 Pro | Adreno 618 | Phone's OpenGL ES | 60, Medium sprites |
|  |  | Turnip | [Plays](https://github.com/JulioFerrero/pocket-foundry/issues/17) |
| Redmi Note 10S | Mali-G76 | Phone's OpenGL ES | [54–60](https://github.com/JulioFerrero/pocket-foundry/issues/85) |
| Redmi Note 10T 5G | Mali-G57 | Phone's OpenGL ES | [50–60](https://github.com/JulioFerrero/pocket-foundry/issues/86) |
| Redmi Note 11 Pro | Mali-G57 | Phone's OpenGL ES | 37–38, Low sprites |
|  |  | PanVK-kbase 26.3.1 | 25, High sprites |
| Redmi Note 11S | Mali-G57 | Phone's Vulkan | 44 |
| Redmi Note 11T 5G | Mali-G57 | Phone's OpenGL ES | 19–50 |
| Redmi Note 12 | Adreno 610 | Turnip | 60, Medium sprites |
| Redmi Note 12 Pro 4G | Adreno 618 | Turnip | 58–60 |
| Redmi Note 12 Pro 5G | Mali-G68 | Phone's OpenGL ES | 59, Low sprites |
| Redmi Note 12 Turbo | Adreno 725 | Turnip | 60, High sprites |
| Redmi Note 12R | Adreno 613 | Turnip | 25–37; crashed once after 91 min |
| Redmi Note 12S | Mali-G57 | Phone's OpenGL ES |  |
| Redmi Note 13 4G | Adreno 610 | Turnip | 41–59, High sprites |
|  |  | Phone's OpenGL ES | 44, Low sprites |
| Redmi Note 13 Pro 5G | Adreno 710 | Freedreno | 60, High sprites |
| Redmi Note 13 Pro+ | Mali-G610 | Phone's OpenGL ES | 44–59 |
|  |  | Phone's Vulkan | [30–46, Medium sprites](https://github.com/JulioFerrero/pocket-foundry/issues/27) |
| Redmi Note 14 4G | Mali-G57 | Phone's OpenGL ES | 24–30, its 30 FPS setting |
| Redmi Note 14S | Mali-G57 | Phone's OpenGL ES | 60, Low sprites |
| Redmi Note 17 Pro 5G | Adreno 710 | Phone's OpenGL ES | 30, its 30 FPS setting |
| Redmi Pad | Mali-G57 | Phone's OpenGL ES | 30 |
|  |  | PanVK-kbase 26.3.1 | 28 |
| Redmi Pad 2 | Mali-G57 | Phone's OpenGL ES | 58–60 |
| Redmi Pad SE | Adreno 610 | Turnip | 60, Medium sprites |
| Redmi Turbo 3 | Adreno 735 | Turnip | 60, High sprites |
| Redmi Turbo 4 | Mali-G720 | Phone's OpenGL ES | 60 |
| Xiaomi 11T | Mali-G77 | Phone's OpenGL ES | 48, Medium sprites |
|  |  | PanVK-kbase RC3 | [60, High sprites](https://github.com/JulioFerrero/pocket-foundry/issues/55) |
| Xiaomi 12T | Mali-G610 | Phone's Vulkan | 58–60 at 1600×720, Low sprites |
|  |  | Phone's OpenGL ES | 60, Medium sprites |
| Xiaomi 13 | Adreno 740 | Turnip |  |
| Xiaomi 13T | Mali-G610 | Phone's OpenGL ES | 60 |
| Xiaomi 14T | Mali-G615 | PanVK-kbase 26.3.1 | 46–59, High sprites |
| Xiaomi 15 | Adreno 830 | Phone's OpenGL ES | 59–60, High sprites |
|  |  | Turnip | 60, High sprites |
| Xiaomi 15T | Mali-G720 | Phone's OpenGL ES | 60, Low sprites |
| Xiaomi 15T Pro | Mali-G925 | Phone's OpenGL ES | 57–60 |
|  |  | Phone's Vulkan | [60, Medium sprites](https://github.com/JulioFerrero/pocket-foundry/issues/2) |
| Xiaomi 17 Ultra | Adreno 840 | Turnip | 60, Medium sprites |
| Xiaomi 17T | Mali-G720 | Phone's OpenGL ES | 60, Low sprites |
| Xiaomi Mi 9T Pro | Adreno 640 | Phone's OpenGL ES | 60, Medium sprites |
| Xiaomi Mi 10T Pro | Adreno 650 | Turnip | 60, High sprites |
| Xiaomi Mi Note 10 | Adreno 618 | Turnip | 30, its 30 FPS setting |
| Xiaomi Pad 6 | Adreno 650 | Phone's OpenGL ES | 60 |
|  |  | Turnip | 60 |
| Xiaomi Pad 6 Pro | Adreno 730 | Turnip | 60, Low sprites |
| Xiaomi Pad 7 | Adreno 732 | Turnip | 60, High sprites |
| Xiaomi Pad 8 | Adreno 825 | Turnip | 60, Medium sprites |

#### XREAL

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| XREAL Android XR Puck | Adreno 831 | Turnip | 60, High sprites |

#### ZTE

| Phone | GPU | Driver | FPS |
|---|---|---|---|
| ZTE Blade V50 Design | Mali-G57 | Phone's Vulkan | 12–25, Low sprites |

### By GPU

| GPU | Phones |
|---|---|
| Adreno 610 | HUAWEI nova 12i, OPPO A5 2020, OPPO A53, realme C85 Pro, Redmi 10C, Redmi 15, Redmi Note 12, Redmi Note 13 4G, Redmi Pad SE |
| Adreno 613 | Redmi Note 12R, WIKO Hi Enjoy 80 Plus |
| Adreno 618 | Galaxy A71, moto g60, Redmi Note 9 Pro, Redmi Note 10 Pro, Redmi Note 12 Pro 4G, Xiaomi Mi Note 10 |
| Adreno 619 | Galaxy Tab A9+, HONOR X9a 5G, moto g34 5G, POCO X5 5G, Xperia 10 III |
| Adreno 630 | POCO F1 |
| Adreno 640 | Xiaomi Mi 9T Pro |
| Adreno 642L | Galaxy A52s 5G, Galaxy Tab S7 FE, HUAWEI nova 9, Motorola Edge 30, Nothing Phone (1), POCO X5 Pro 5G, realme GT Master Edition |
| Adreno 643 | Fairphone 5 |
| Adreno 644 | HONOR 90 |
| Adreno 650 | Galaxy S20 FE, OnePlus 8, OnePlus 8 Pro, POCO F3, realme GT Neo 3T, Retroid Pocket Flip 2, Xiaomi Mi 10T Pro, Xiaomi Pad 6 |
| Adreno 660 | Galaxy S21 5G, Galaxy S21 FE, HUAWEI P50, Motorola Edge 30 Fusion, realme GT |
| Adreno 710 | Galaxy A36 5G, HONOR Magic7 Lite, moto g57 power, POCO M8 5G, POCO Pad, POCO X6, POCO X8, Redmi Note 13 Pro 5G, Redmi Note 17 Pro 5G |
| Adreno 720 | HONOR 100, HONOR 200, HONOR 400 |
| Adreno 722 | Retroid Pocket Duo, Retroid Pocket Duo Lite Plus |
| Adreno 725 | POCO F5, Redmi Note 12 Turbo |
| Adreno 730 | Galaxy S22, Galaxy S23 FE, Galaxy Tab S8, Nothing Phone (2), POCO F5 Pro, realme GT 2 Pro, Redmi K50G, Redmi K60, Xiaomi Pad 6 Pro, Xperia 5 IV |
| Adreno 732 | Xiaomi Pad 7 |
| Adreno 735 | OnePlus Nord 5, POCO F6, Redmi Turbo 3 |
| Adreno 740 | AYN Thor, Galaxy S23, Galaxy S23 Ultra, Galaxy S23+, Galaxy Tab S9, Galaxy Z Flip5, Meta Quest 3S, OnePlus Ace 3, POCO F6 Pro, Retroid Pocket 6, Xiaomi 13 |
| Adreno 750 | Galaxy S24, Galaxy S24 Ultra, Lenovo Legion Tab Gen 3, Lenovo Yoga Tab, OnePlus 12, OnePlus Ace 3 Pro, POCO F7 Pro, REDMAGIC 9 Pro, Redmi K80 |
| Adreno 810 | Fairphone 6, iQOO Z10 5G, Motorola Edge 70 Fusion, POCO M8 Pro 5G, realme P3 5G |
| Adreno 825 | iQOO Neo 10, Nothing Phone (3), OPPO K13 Turbo Pro, POCO F7, Xiaomi Pad 8 |
| Adreno 829 | OnePlus 15R |
| Adreno 830 | Galaxy S25, Galaxy S25 Ultra, Galaxy Z Fold7, iQOO Neo10 Pro+, iQOO Neo11, OnePlus Ace 6, POCO F8 Pro, REDMAGIC 10 Pro, vivo X200 Ultra, Xiaomi 15 |
| Adreno 831 | XREAL Android XR Puck |
| Adreno 840 | Galaxy S26 Ultra, Galaxy Z Fold8, Galaxy Z Fold8 Ultra, HONOR WIN, Lenovo Legion Tab Gen 5, OnePlus 15, OPPO Pad 5 Pro, POCO F8 Ultra, POCO F9 Ultra, Xiaomi 17 Ultra |
| Adreno 850 | Motorola Signature 27, OnePlus 16, REDMAGIC 12 Pro |
| Mali-G52 | Galaxy A05, Galaxy A14, Galaxy M32, Infinix Hot 60i, Infinix XPAD 20, POCO C65, POCO C85, realme C25s, realme narzo 50A, Redmi 9, Redmi 9 Prime, Redmi 10X 4G, Redmi 12, Redmi 12C, Redmi 13C, Redmi 13x, Redmi 14C, Redmi 15C, Redmi Note 9, Tecno Camon 19, Tecno Camon 19 Neo, Tecno Spark 30, vivo Y33s |
| Mali-G57 | Anbernic RG Slide, BQ 6861L Core, Cubot KingKong 9, Galaxy A07, Galaxy A15, Galaxy A16, Galaxy A22 5G, Galaxy A22s 5G, Galaxy A24, Galaxy A32 5G, Galaxy Tab A9, Galaxy XCover7, HONOR X6d 5G, HUAWEI nova 7 SE, Infinix HOT 20S, Infinix HOT 50 Pro, Infinix NOTE 12 Pro, Infinix NOTE 30, iQOO Z10 Lite 5G, Lava Blaze 2 5G, Lenovo Idea Tab, Lenovo Tab P11 (2nd Gen), Lenovo Zhaoyang K11, moto e32, moto g04s, nubia Neo 2 5G, OPPO A6t, OPPO A58 5G, OPPO Pad SE, OPPO Reno12 F 5G, Oukitel WP19 Pro, POCO C71, POCO M3 Pro 5G, POCO M6 Pro 4G, realme 11, realme 14T 5G, realme C53, realme C61, realme C71, Redmi A5, Redmi Note 10T 5G, Redmi Note 11 Pro, Redmi Note 11S, Redmi Note 11T 5G, Redmi Note 12S, Redmi Note 14 4G, Redmi Note 14S, Redmi Pad, Redmi Pad 2, Tecno Camon 20 Pro, Tecno Pova 4 Pro, Tecno Pova 6 Neo, Tecno Pova 6 Pro 5G, Tecno Spark Go 1, Tecno Spark Go 2024, Ulefone Armor 33, vivo V50 Lite 5G, Wacom MovinkPad 11, ZTE Blade V50 Design |
| Mali-G68 | Galaxy A14 5G, Galaxy A16 5G, Galaxy A34 5G, Galaxy A54, Galaxy Tab S9 FE+, IIIF150 Raptor 5G, realme 10 Pro+, Redmi Note 12 Pro 5G |
| Mali-G72 | Galaxy A51, Galaxy S9+, Galaxy Tab S6 Lite |
| Mali-G76 | Galaxy S10, Galaxy S10e, HUAWEI Mate 30, HUAWEI MatePad Pro (2019), HUAWEI nova 5T, HUAWEI P30, realme 7, realme 8, Redmi Note 10S |
| Mali-G77 | Blackview BL9000 Pro, Galaxy S20, Lenovo Tab P11 Pro (2nd Gen), Xiaomi 11T |
| Mali-G78 | Pixel 6, Pixel 6a |
| Mali-G610 | HONOR 600 Lite, Infinix GT 20 Pro, Motorola Edge 40 Neo, Nothing Phone (2a), realme GT Neo 3, Redmi K50, Redmi K50i, Redmi Note 13 Pro+, Xiaomi 12T, Xiaomi 13T |
| Mali-G615 | CMF Phone 2 Pro, Galaxy Tab A11+, Infinix GT 30, Infinix GT 30 Pro, Motorola Edge 60 Pro, OPPO A5 Pro 5G, POCO X6 Pro, POCO X7, realme 13+ 5G, realme 16 Pro, realme P4 5G, realme P4 Power 5G, Tecno Camon 40 Pro 5G, Tecno Camon 50 Ultra, Tecno Pova 7 Ultra 5G, Xiaomi 14T |
| Mali-G710 | OnePlus Nord 3 5G, Pixel 7 |
| Mali-G715 | Pixel 8, Pixel 8 Pro, Pixel 9 Pro, Pixel 9 Pro XL, Pixel 9a, Pixel 10a |
| Mali-G720 | Galaxy Tab S10 Ultra, POCO X7 Pro, POCO X8 Pro, Redmi K70 Ultra, Redmi Turbo 4, Xiaomi 15T, Xiaomi 17T |
| Mali-G925 | iQOO Neo10 Pro, iQOO Z10 Turbo+, Redmi K80 Ultra, vivo X200 Pro, Xiaomi 15T Pro |
| PowerVR | Pixel 10, Pixel 10 Pro, Pixel 10 Pro Fold, Pixel 10 Pro XL, Pixel 11 |
| PowerVR BXM-8-256 | HONOR 400 Lite, moto g54 5G |
| Xclipse 530 | Galaxy A37 5G, Galaxy A55 5G |
| Xclipse 540 | Galaxy A56, Galaxy Tab S10 FE |
| Xclipse 940 | Galaxy S24 (Exynos), Galaxy S24 FE, Galaxy S25 FE |
| Xclipse 960 | Galaxy S26 |

Yours works, or doesn't? [Open an issue](https://github.com/JulioFerrero/pocket-foundry/issues) with the Logs
screen's Copy.
