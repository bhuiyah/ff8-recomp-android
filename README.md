<p align="center"><img src="docs/images/banner.png" alt="FF8Recomp: FINAL FANTASY VIII, native Android recomp. The app icon, a gunblade crossed over a white feather on a deep crimson night"></p>

# FF8Recomp

FINAL FANTASY VIII (PC: the 2013 Steam release or the Remastered) statically recompiled to native
ARM64 Android, rendered by [FFNx](https://github.com/julianxhokaxhiu/FFNx) on Vulkan (or OpenGL ES). Built for
the AYN Thor, and meant to run on other Android handhelds and phones. A sibling of
[FF7Recomp](https://github.com/bhuiyah/ff7-recomp-android) and FF9Recomp.

> **This repository and the APK contain no game code or data.** You need your own copy of FINAL
> FANTASY VIII from Steam (either edition). The app recompiles **your** copy of the game's program
> on your device, once; nothing derived from the game is ever published here.
> Not affiliated with or endorsed by Square Enix. FINAL FANTASY is a trademark of Square Enix.

**Status: 0.1, the first public build.** Both editions play from the title screen through fields,
the world map, menus, battles, GF summons and movies, with their music, and with mods. Some of
FF7Recomp's launcher features are not there for FF8 yet (see [Known limitations](#known-limitations)).

<p align="center"><img src="docs/images/dual-screen-battle.jpg" width="640" alt="A battle on the AYN Thor: the game on the top screen, and on the bottom screen the companion showing the party's HP and ATB and the enemy's HP and weaknesses"></p>

## Screenshots

Taken on an AYN Thor running the Remastered, with two mods on. The top screen is the game; the
bottom screen is the companion.

| | |
|:-:|:-:|
| ![A field on the train: the game on top, the party's GFs and junctions below](docs/images/dual-screen-field.jpg) | ![A battle: the game on top, party HP and ATB and the enemy's weaknesses below](docs/images/dual-screen-battle.jpg) |
| **Field**: the companion shows the party, their GFs and junctions | **Battle**: HP and ATB, and the enemy's HP and weaknesses |
| ![The world map: the Ragnarok on the Lenown Plains, the party below](docs/images/dual-screen-world-map.jpg) | ![The load screen with the Remastered's HD portraits](docs/images/game-load-menu.jpg) |
| **World map** | **Load screen**: the Remastered's HD portraits |
| ![The launcher's Get mods page, browsing the Junction VIII catalog](docs/images/launcher-get-mods.jpg) | ![The launcher's Mods page with two mods on](docs/images/launcher-mods.jpg) |
| **Get mods**: browse and install from the Junction VIII catalogs | **Mods**: turn mods on and off, set their order and options |
| ![The launcher's Settings: seven groups, each with what it is set to](docs/images/0.4.28/launcher-settings-groups.jpg) | ![The launcher's Controls: every button combination on one page](docs/images/0.4.28/launcher-shortcuts.jpg) |
| **Settings**: seven groups, each showing what it is set to, and search | **Controls**: every button combination in one place |

<p align="center"><img src="docs/images/0.4.25/ds-view-battle.jpg" width="760" alt="The DS view in battle: Zell's and a Fastitocalon's Triple Triad cards on the bottom screen, with the commands between them"><br>
<b>DS view</b> (Settings > Screen > Second screen style): the bottom screen as if FF8 had come out on DS, drawn with your own copy's art. Your party is a Triple Triad hand (a card turns red in danger), the area lies on the card table, the world is a globe, and battles are fought between your card and the enemy's, with what hurts it and what it carries to draw</p>

<p align="center"><img src="docs/images/0.4.21/area-map-tomb.jpg" width="520" alt="The bottom screen's Map tab in the Tomb of the Unknown King: the walkable floor, an exit, a draw point, a save point and the party's marker"><br>
<b>Area map</b> (bottom screen, Map tab; Auto shows it while you walk): drawn from your own copy's field files each time you enter a field: where you can walk, the exits (named where they lead to a differently named place), draw points and save points, and where you are and which way you face</p>

<p align="center"><img src="docs/images/0.4.24/hidden-find.jpg" width="760" alt="A magazine on a laboratory floor, and the bottom screen's map with a gold dot where it lies"><br>
<b>What there is to find</b> (on the area map): a gold dot for anything that would give you something now, hidden or not, gone once you have it; a green card for a Triple Triad player; small dots for whatever else you can talk to or look at; a hollow draw point is empty</p>

<p align="center"><img src="docs/images/0.4.23/world-map-close-up.jpg" width="520" alt="The bottom screen's Map tab on the world map: a close-up of Centra with the party's marker and the way it faces"><br>
<b>World map</b> (bottom screen, Map tab; Auto shows it on the world map): drawn from your own copy's world files, with where the party is and which way it faces; tap it for the whole world</p>

<p align="center"><img src="docs/images/crt-filter.jpg" alt="The CRT filter on the Balamb Garden hall: scanlines and a phosphor mask over the game"><br>
<b>CRT filter</b> (Settings, Display) in four styles: Classic (light scanlines and a stripe mask), Curved TV, Sharp monitor and Soft TV (beams on 240 lines, a shadow mask or aperture grille, after Timothy Lottes' public-domain CRT shader); shown here at full size so the lines show</p>

## Made with AI

**This project was built with AI, start to finish.** As with FF7Recomp, I directed an AI coding
agent (Anthropic's Claude, in Claude Code) to build it: the recompilation pipeline, the Android
port of FFNx for FF8, the DirectMusic player, the launcher and these docs were written by the AI.
My part was deciding what to build, testing every step on the Thor, and saying what worked and
what did not. Commits are credited to Claude for that reason.

- **It has not been reviewed line by line by an experienced human developer.** It works on my
  Thor, but expect rough edges and bugs.
- **The hard parts were built by people.** FFNx, pcrecomp and nfsu2-recompiled, bgfx and the
  other projects listed under [Credits](#credits-and-licenses) are human work this project stands
  on. Please support them.
- **I am making it public to improve it,** and so people can play it. Bug reports, testing on
  other devices, reviews and fixes are all welcome.

If AI-made software is not something you want to run or contribute to, that is a fair choice,
and I would rather you know before you install it.

## What you get

- Either edition you own on Steam: the 2013 release, or the Remastered with its HD models,
  portraits and menus, its own recording of the music, and five languages (English, French,
  German, Spanish, Italian).
- The game running natively (no emulation, no Wine/FEX), at the game's own speed (battles
  at 15 FPS, the rest at 30), and up to 60 FPS with frame generation if you own Lossless Scaling.
- Its music: Android has no DirectMusic, so FF8Recomp carries a small DirectMusic player that
  plays the game's own segments with its own instrument set (`FF8.dls`), through FFNx's audio
  engine (crossfades, battle music, resume after battles).
- Movies (FFmpeg), 16:9 widescreen, controller support, keyboard support, on-screen touch
  controls for devices without a controller (the D-pad as a ring, a cross or four buttons).
- Save states (Select+L1 saves, Select+R1 loads; the buttons can be changed), on top of the game's own saves.
- Mods: Junction VIII's catalogs (the Tsunamods catalog is subscribed to by default) and
  `.iro`/`.iroj` files, installed and switched on in the launcher. Mods that patch the game's
  code (`.hext`) work; mods that carry Windows DLLs are skipped. The mods can live in a folder of
  their own, for example on the SD card (Settings > Storage > Mods folder).
  The mod cache (unpacked mod files) can be kept under a size limit, or emptied each time the game
  closes (Settings > Mod cache).
- Dual-screen devices (the Thor's lower screen): the party's HP, junctions, magic, GFs, items
  and Triple Triad cards, enemy HP in battles, and buttons for 2x speed, random battles off,
  save states and the menu. In battle the HP goes on the top screen, over the battle, and the
  lower screen is a touch battle menu (commands, lists and targets; More shows the panels).
  The HP shown drops with the hit, as the game's own battle window shows it, not when the action starts.
  The commands are laid out like the game's own menu (one column, the Limit to the right of Attack),
  so the D-pad moves the highlight the way the buttons look; "Always the full view" starts battles
  with the panels shown. Each command keeps its place from character to character, the side an action is for gets the
  big target buttons, and the D-pad moves through the lists and targets in the lower screen's order.
- One screen: the same panels below or beside the game, or over part of it with a small button
  over the game or a controller button (Start, L3 or R3).
- EXP from battles: none (for low-level play), normal, 2x, 5x or 10x (Settings > Battles).
- Chocobo World, the PocketStation game the 2013 release has as Chocobo_EN.exe: its own program
  run by FF8Recomp's x86 interpreter, with touch or controller buttons and its sound, sharing
  Boko's save with FF8 as on PC (launcher > Chocobo World).
- A launcher: import or download your game files, build the game for your device, settings,
  save states, problem reports. Quick Launch (opening the app starts the game), a home-screen
  shortcut per mod profile, and a portrait layout for devices held upright.
- Frame skipping to keep normal speed when a device can't draw every frame (Settings > Performance).
- RetroArch shader presets (Settings > Display > RetroArch shaders, Vulkan and OpenGL ES): any `.slangp`
  (CRT-Royale, Guest's CRT shaders, handheld LCDs, upscalers...), run by
  [librashader](https://github.com/SnowflakePowered/librashader). The launcher downloads RetroArch's
  shader pack, lists its presets with a search, and has a slider for each preset parameter; your own
  presets go in `Android/data/com.ff8recomp/files/shaders`.
- Sharpen (Settings > Display): contrast-adaptive sharpening, off to 100%, Vulkan and OpenGL ES.
- RetroAchievements (Achievements): sign in with your RetroAchievements account to earn their
  FINAL FANTASY VIII (PlayStation) set, in Casual mode (RetroAchievements allows recompiled ports in
  Casual only). The set reads PlayStation memory; this port fills in the save data, the current
  field, the battle and the game mode at their PlayStation addresses, so 81 of the 155 can unlock
  here; the rest are marked "not in this port yet". Unlocks are sent when the game closes.
- Game files copied from a PC over USB into `Android/data/com.ff8recomp/files/game` are found by
  themselves (Android's folder picker can't open Android/data): Game files offers "Use the copied
  game files".

## Playing

1. Download the APK from [Releases](../../releases/latest) and install it (allow installing from
   your browser or file manager when Android asks).
2. Open FF8Recomp → **Game files**:
   - **Connect to Steam…**: sign in once by scanning a QR code with the Steam app on your phone
     (you never type your Steam password into FF8Recomp), then choose which FINAL FANTASY VIII to
     play: the Remastered (about 2.8 GB) or the 2013 release (about 1.7 GB), whichever your
     account has. The launcher downloads it straight from Steam and checks each file.
   - or **Find my FF8 folder…**: pick the game's install folder if you already have it on the
     device: `steamapps/common/FINAL FANTASY VIII` (the 2013 release: `FF8_EN.exe` and `Data`) or
     `steamapps/common/FINAL FANTASY VIII Remastered` (`FFVIII_EN.exe.dat`, `main.zzz`,
     `other.zzz`).
3. The launcher builds the game for your device: it translates the game's program to C, compiles
   it with the clang it carries and links it with the engine (FFNx, the renderer, the runtime).
   This happens once (about 15 minutes on an AYN Thor) and carries on in the background (a
   notification shows the progress).
4. Press **Play**.

FINAL FANTASY VIII as Steam installs it (English, unpatched) has everything FF8Recomp uses:
- **The 2013 release**: its SteamStub DRM wrapper is removed on the device when the files are
  imported.
- **The Remastered**: it carries the original PC program inside `FFVIII_EN.exe.dat`; the launcher
  takes it out and runs it the way FFNx runs the Remastered on the PC, with the Remastered's own
  data (HD textures, music, movies) read from `main.zzz` and `other.zzz`. Dotemu's engine
  (`FFVIII_EFIGS.dll`) is not used.

Game files can switch to the other edition later, from Steam or from a folder (your saves stay).
Patched game files are not supported.

**Your PC saves:** copy `slot1_save01.ff8`… from `Documents\Square Enix\FINAL FANTASY VIII
Steam\user_<id>` into `Android/data/com.ff8recomp/files/game/save/user_0/`; they appear under
**Continue**.

## Building the APK

The APK is built on **Windows** (Git Bash) and needs no game files.

### 1. Install the tools

| Tool | Notes |
|---|---|
| [Git for Windows](https://git-scm.com/download/win) | provides Git Bash |
| [Python 3](https://www.python.org/downloads/) | |
| [Android Studio](https://developer.android.com/studio) or the command-line SDK | SDK Manager → SDK Tools: **NDK (Side by side) 28.2.13676358**, **CMake 3.30.5**, Android SDK Platform-Tools |
| JDK 17 | Android Studio's bundled JBR works, or [Microsoft OpenJDK 17](https://learn.microsoft.com/java/openjdk/download) |
| [LLVM for Windows](https://github.com/llvm/llvm-project/releases) | clang for build-time host tools |
| [Visual Studio 2022 Build Tools](https://visualstudio.microsoft.com/downloads/) | "Desktop development with C++" (bgfx's shader compiler, LLVM's tablegen) |

`tools/env.sh` finds these in their standard install locations. If yours are elsewhere, set
`ANDROID_SDK_ROOT`, `JAVA_HOME`, `LLVM_DIR` or `MSBUILD`.

### 2. Build

In Git Bash:

```bash
git clone <this repository> FF8Recomp
cd FF8Recomp
bash tools/build_all.sh
```

`build_all.sh` runs every step in order: the pinned toolkits (pcrecomp, FFNx, bgfx) and their
patches, the libraries, FFmpeg, shaders, the on-device build kit (clang and lld built for Android,
about 40 minutes the first time; Python for Android; the lifter; the engine's prebuilt archives)
and the APK. If a step fails, fix the cause and run it again; finished steps are skipped.

`config/catalog.json.gz` (the function boundaries of the game's exe: addresses only) and
`config/ffnx_manifests/` (FFNx's patch sites) come from the game's exe and are made on a PC that
has it (`tools/import_game.py`, `tools/run_lift.py catalog`, `tools/ff8_manifest.sh`).
`docs/NOTES.md` is the engineering log; `docs/ROADMAP.md` the plan.

## Reporting problems

Please open an issue with your device, Android version and what happened. **Report a problem** in
the launcher collects the logs (`ff8.log`, `build.log`, `game/FFNx.log` under
`Android/data/com.ff8recomp/files/`).

## Known limitations

- Languages: the Remastered in English, French, German, Spanish or Italian (Settings); the 2013
  release in English. Japanese is not supported yet.
- The Remastered runs through FFNx's Remastered mode, so the Remastered's own additions to the
  game (its booster menu, its new options) are not there.
- Not yet for FF8: Steam cloud saves, importing PlayStation saves.
- The music player covers what FF8's segments use (sequence, tempo and band tracks, DLS level 1
  instruments); DirectMusic's reverb and chorus are not reproduced.
- Movies decode on the CPU.

## Credits and licenses

FF8Recomp is GPL-3.0 (it links FFNx). It builds on:
[pcrecomp](https://github.com/sp00nznet/pcrecomp) (MIT),
[nfsu2-recompiled](https://github.com/codepdbh/nfsu2-recompiled) (MIT; Android host),
[FFNx](https://github.com/julianxhokaxhiu/FFNx) (GPL-3.0),
[bgfx/bx/bimg](https://github.com/bkaradzic/bgfx) (BSD-2),
[SoLoud](https://github.com/jarikomppa/soloud) (zlib) and [vgmstream](https://github.com/vgmstream/vgmstream) (ISC),
[rcheevos](https://github.com/RetroAchievements/rcheevos) (MIT),
the [LZMA SDK](https://www.7-zip.org/sdk.html) (public domain),
[librashader](https://github.com/SnowflakePowered/librashader) (MPL-2.0; RetroArch shader presets),
[FFmpeg](https://ffmpeg.org/) (LGPL).
The APK also carries, for the on-device build: [LLVM/clang and lld](https://llvm.org/) (Apache-2.0
with LLVM exceptions), [Python for Android](https://www.python.org/downloads/android/) (PSF),
[Capstone](https://www.capstone-engine.org/) (BSD-3) and [pefile](https://github.com/erocarrera/pefile) (MIT).
For Steam downloads: [JavaSteam](https://github.com/Longi94/JavaSteam) (MIT) with its libraries
(protobuf, BSD-3; OkHttp, Ktor, Kotlin and kotlinx.coroutines, Apache-2.0; Commons Lang,
Apache-2.0; [Bouncy Castle](https://www.bouncycastle.org/), MIT;
[XZ for Java](https://tukaani.org/xz/java.html), public domain;
[zstd-jni](https://github.com/luben/zstd-jni), BSD-2) and
[ZXing](https://github.com/zxing/zxing) (Apache-2.0) for the QR code.
