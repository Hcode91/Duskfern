# Duskfern

A PS4 emulator for Android phones and handhelds, built on [shadPS4](https://github.com/shadps4-emu/shadPS4).

> **Early alpha.** Many games don't boot yet, and most that do run slowly.

## Requirements

- Android 12 or later, 64-bit ARM.
- A Vulkan 1.3 GPU. On Snapdragon, use a Turnip driver: **Settings → Graphics → Download drivers**.
- 12 GB of RAM or more recommended. A PS4 game can use about 5 GB by itself.
- Your own PS4 games.

Duskfern includes no games, firmware or Sony keys. It isn't affiliated with Sony Interactive
Entertainment or the shadPS4 project. Please don't report problems you find here to shadPS4 or
Bachata S4 unless they happen there too.

## Adding games

- **Game folders:** copy each game's folder (with `eboot.bin` and `sce_sys/`) into `Duskfern` on
  internal storage, or add the folder you already keep them in.
- **Fake PKGs:** press **+** and pick the `.pkg`. It's unpacked into your library.
- **Updates:** install the update's `.pkg` too. It goes beside the game as `<title ID>-patch`.

## Game options

- **Trophies:** a Trophies tab lists every game you have started, with its earned and locked trophies,
  and a message shows when you earn one. The names and grades inside a game are encrypted, so they
  come from lists: see [trophy names](docs/trophy-names.md). For other games, **Add names**
  copies them from a PSNProfiles page that you open in your browser. Games without a platinum
  can get one of your own.
- **Image mods:** replace the pictures of some Unreal Engine 5 games with your own. The mod goes into a
  `-mods` folder beside the game, and the game's files stay as they are.
- **Texture quality:** half or quarter leaves out the largest version of big textures, which saves
  a lot of memory. Automatic uses half on devices with 12 GB of RAM or less.
- **Memory for the game:** tells the game the PS4 has less memory, so some games ask for less.
- **Translate ahead of time:** turns the game's x86-64 code into ARM64 once, before you play,
  instead of while you play.
- **Edit controls** (in the in-game menu): move and resize every on-screen button, for all games
  or just one.

Each run writes a log to the `logs` folder of your library. **Settings → System → Show FPS and
memory** shows both while you play.

## Starting a game from another app

Send the action `com.hcode91.duskfern.PLAY` to `com.hcode91.duskfern/.MainActivity` with the string
extra `game_id` set to the title ID (`CUSA…`) or the game's title.

## How it works

- `android/` is the app: library, settings, touch controls, an X11 server and the Vulkan bridge.
- The [`core` branch](../../tree/core) is the emulator: shadPS4 with ARM64 support, which uses FEX to
  run the game's x86-64 code. It runs as a separate Linux process on the device.
- `CORE_REF` names the core commit the app is built with.

## Building

GitHub Actions does it. **Build core** compiles the core when `CORE_REF` changes and publishes it as
a release, then **Build APK** bundles it. The APK is in that run's artifacts.

## Credits and licences

The app is GPL-2.0-only (see `LICENSE`). Components keep their own licences:

| Part | From | Licence |
|---|---|---|
| Emulator core | [shadPS4](https://github.com/shadps4-emu/shadPS4) | GPL-2.0-or-later |
| ARM64 support in the core | [Bachata S4](https://github.com/JICA98/Bachata-S4) ([source](https://github.com/zenithblue-oss/shadps4-arm64)) | GPL-2.0-or-later |
| Texture quality and memory-aware texture cache | adapted from [Bloodborne-Android](https://github.com/ducvd89/Bloodborne-Android)'s copy of shadPS4 | GPL-2.0-or-later |
| x86-64 translation | [FEX](https://github.com/FEX-Emu/FEX) | MIT |
| Launcher, controls and settings | [PocketOberon](https://github.com/Hcode91/PocketOberon) and [CapyPS5](https://git.capyps5.org/CapyPS5/CapyPS5) | GPL-2.0-only |
| X11 server | [Bachata X server](https://github.com/JICA98/bachata-xserver), from Winlator | LGPL-2.1 |
| Vulkan bridge | [Vortek](https://github.com/JICA98/vortek), from Winlator | LGPL-2.1 |
| Custom GPU drivers | [libadrenotools](https://github.com/bylaws/libadrenotools) | BSD-2-Clause |
| Menu font | [Alegreya Sans](https://github.com/huertatipografica/Alegreya-Sans) by Juan Pablo del Peral ([licence](docs/licenses/AlegreyaSans-OFL.txt)) | OFL-1.1 |
