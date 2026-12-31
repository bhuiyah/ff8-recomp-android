# FF8Recomp notes

A dated log of findings: cause, change, how it was tested. FF7Recomp's own log stays in its
repository.

## 2026-11-21 Start

- Forked FF7Recomp at `54897c5` (v1.1.37) with fresh history. Renamed the app to
  `com.ff8recomp` (package, JNI names, test intents, label, update repository, keystore path).
  Source file names (`ff7_*.c`, `libff7.so`) kept FF7Recomp's names until 2026-11-22 (now `ff8_*`, `libff8.so`). Not built yet.
- The user owns both Steam editions and wants both supported. Remastered route: lift its own DLL
  (not Remastered assets on FFNx). See `ROADMAP.md`.
- Both editions carry the same original 2000 game program: `FF8_EN.exe` and the header of
  `FFVIII_EN.exe.dat` share timestamp 955151253 and SizeOfCode `0x768000`. Found by reading the
  PE/COFF headers; the encrypted body of the `.dat` is not decoded yet.
- `FF8_EN.exe` is SteamStub-wrapped (entry point in `.bind`). `FFVIII_EFIGS.dll` is not; it
  imports OPENGL32, DSOUND, DINPUT8, XINPUT9_1_0, steam_api, zlibwapi and libvgmstream.

## 2026-11-21 M0: inputs, catalog, FFNx's FF8 half
- `FF8_EN.exe` (buildid 296320) is SteamStub 3.0, flags 0x26: 0x04 = no code encryption, so
  `tools/unwrap_steamstub.py` only restores the entry point 0x55ADB7 (MSVC mainCRTStartup;
  FFNx's `ff8_externals.start` for VERSION_FF8_12_US_NV). Version bytes 0x3885048D / 0x1597C8.
- Imports: like FF7's plus binkw32 (9), EAX.DLL (ordinal), ADVAPI32 registry (5), and 8
  `dotemu*` file/registry functions from AF3DN.P.
- Image is 40 MB (0x400000-0x282B000; .data 28 MB of mostly .bss), so game memory now
  starts at 0x03000000 (`src/host/game_image.h`).
- Catalog: 57,654 functions in 257 s, seeds = entry only (FFNx walks every FF8 address from
  the entry, so recursive descent reaches them).
- FFNx's FF8 half had only had its header converted: all four rewrite passes in
  `tools/ffnx_edit_android.py` and the `calls` pass skipped `ff8*` files. Turned on, they
  rewrote 167 casted game calls, 17 patch values, 6 function-pointer variables, 24 casts.
- `-fms-extensions -Wno-microsoft` let 126 pointer-to-uint32 truncations compile silently
  in FF8 code. FF8 files now build with `-Werror=pointer-to-int-cast`; each site goes
  through `ffnx_va()` (checked: guest pointers pass, native functions become thunks, host
  pointers stop the run by name).
- Left out for now (they relocate game tables into FFNx memory): kernel_ability/command/
  item/magic, battle/monsters, menu/volume, vibration, remaster. Vanilla stand-ins in
  `src/ffnx_port/ff8_later_android.cpp`.
- Probe: the 25 FF8 core files compile with 0 errors. Not linked or run yet.

## 2026-11-21 M1: FF8 on the Thor (release APK, FFNx, Vulkan)
- Headless: CRT, registry and DirectDraw setup pass; it stops where FF8 starts its own
  Direct3D renderer (FFNx replaces that). Needed: pcrecomp 0022 (SSE register file in
  win32hle), 0023 (lift `smsw`: FF8's CRT tests CR0.EM for an FPU), 0024 (ordinal imports
  by "DLL#N": EAX.DLL#5 was bound to 0), `src/hle/ff8_win32.c` (FF8's extra imports).
- APK: FFNx attaches (FF8 1.2 US NV, Steam 2013), creates the window and renderer, the game
  draws the Squaresoft logo, the title screen, and plays the opening movie (FFmpeg).
  Confirm is XInput B (4096) on the test API; the logo waits for a button.
- Bugs found on the way, each now stopped by name if it comes back:
  - `_O_BINARY` was 0 in our io.h; FFNx passes it to the *game's* CRT `_open`, which then
    opened archives in text mode and stopped at the first Ctrl-Z (menu.fi, offset 217).
    io.h keeps MSVC's values; host-side opens translate them.
  - win32hle's GetFileType said FILE_TYPE_CHAR for files (pcrecomp 0025).
  - FFNx data the game reads: AI pair tables, font widths (guest block), movie camera
    data (guest heap), fake DirectDraw objects (guest COM objects, fake_dd_guest.cpp).
  - Metadata::init read past a missing `user_<id>`; user data is now `<game>/save`.
  - `(void *)fn` replacements (55) and the variadic `ff8_open` needed typed thunks.
- Open: a fault in the game's CRT (0x55E0F9, pointer 1) when the first field loads after
  the opening movie. Music: the game's DirectMusic fails (FFNx external music not set up).

## 2026-11-21 M2 (in progress): field, save states, first battles
- Field: the infirmary, naming, Quistis's FMV and the classroom play. The CRT fault was
  FFNx's mid-function `texture_reload_fix` hooks (0x46545F, 0x4657DD): `replace_function`
  at a non-entry site now writes a jmp and is recorded as a code write; manifest
  `config/ffnx_manifests/ffnx_manifest_ff8_l1.json` (293 hooks, 109 code writes).
- Save states (Select+L1 / Select+R1) and quickboot `resume N`: a state loads only in the
  field at the depth it was saved at, so resume goes New Game → skip the movie → load.
  States belong to the build that made them.
- Battles: tested from a 2000-PC save set (17 saves across discs 1-3; `game/test_saves/`,
  git-ignored, source savegame.pro). The 2000 saves are the same format as the 2013 ones:
  rename `Save/SlotN/saveNN` to `slotN_saveNN.ff8`, push to `game/save/user_0/`, then
  Continue → Slot 1 (`tools/ff8_load_block.sh`). Random battles on the world map run to
  victory and the EXP screen (Esthar plains, Lv 65 party; a Grendel fight on disc 2).
- Battle bugs, all FFNx code using 32-bit habits (tools/ffnx_edit_ff8.py):
  - guest pointer cells read as 8-byte `T *`: `ff8_battle_get_monster_name` (it replaces
    sub_495100, so every battle opened with "host pointer given to the guest"), the battle
    text voice hooks, card names, draw-point messages, field question windows
    (dword_1D76608), the world-map Selphie model patch (dword_24FEE48).
  - game addresses cast to native function types and called from the host (the host
    jumped to 0x571900 / 0x502270): magic effect loading (`load_magic_data_sub_571900`),
    the anim-set binder (`ff8_set_com_file_data` typedef), the esc menu icon draw.
    rewrite_game_fn_casts only sees direct `((T(*)(..))addr)(..)` calls; `auto x = (cast)`
    and typedef'd forms are edited by hand.
- Note: voice.cpp still truncates `&execute_opcode_table[..]` with `(uint32_t)` in its
  voice-acting setup (warnings, only with voice mods); the shared files are not built with
  -Werror=pointer-to-int-cast yet.

## 2026-11-21 Toward a public 0.1: music, FF8 game files, launcher
- Music. The 2013 release plays DirectMusic segments (Data/Music/dmusic/*.sgt) with one DLS
  collection (FF8.dls, DLS1, mostly 8-bit 22 kHz samples). Android has none of it, so FFNx's
  external-music path is on for the 2013 release too: FFNx already replaces every FF8 music call
  (play, crossfade, battle swap, resume, Eyes On Me, the FH concert segments) and only asks for a
  file by name. src/ffnx_port/dmusic resolves the name ("battle" -> 005s-battle.sgt; "s" over
  "xg" variants; Data/Music/stream/*.wav go to vgmstream) and plays segments: sequence track
  (evtl 20-byte items, curl 28-byte DX6 curves), tempo (tetr), band (bins: patch, pchannel,
  flags), segh DX6 = repeats, length, play start, loop start, loop end. DLS ptbl offsets count
  from after the wvpl form type. Units: wsmp gain 1/655360 dB, EG times timecents*65536, sustain
  0.1 % * 65536, EG1 decay = time for the full 96 dB. All 92 segments render on the PC
  (tools/sgt_render.cpp); on the Thor intro, world map and battle music play and switch.
- An audit of FF7-only native paths found FFNx's override/call-site tables sized to FF7's .text
  (0x7B6000): FF8 hooks above it were refused (the "six call sites that could not be hooked").
  Now GAME_TEXT_HI; two former mid-function jmps (0xB664A0, 0xB66560) are plain entry overrides.
- Game files: FF8_EN.exe (wrapped, SHA-1 03230c11...) is unwrapped on import in Java
  (SteamStub.java, flags 0x26: only the entry point changes) to ff8_en.exe (d0f2ae94...).
  Steam download: app 39150, Windows English depots, FF8_EN.exe + Data. The kit carries
  config/catalog.json.gz (addresses only) and the FF8 manifest.
- Launcher: FF8 text; achievements, cloud saves, boosters, mods, save import and the second
  screen are hidden until they are made for FF8. New icon (tools/make_icon.py).
- M3 on the Thor: the public APK (103 MB, no game code; kit 1d33859641f71923) built the game from
  the imported ff8_en.exe in 875 s (634 MB of C, 4 compiles at once at ~80 C) and played it:
  world map, battles to the EXP screen, music. An APK update with the same kit keeps the build.
  (Building the kit needs config/clang-device.profdata.gz, git-ignored, copied from FF7Recomp:
  without it build_device_clang.sh rebuilds clang for ~40 minutes.)

## 2026-11-21 The Remastered edition, through FFNx's Remastered mode
- FFVIII_EN.exe.dat is Dotemu's serialized image, zlib per section, not encrypted
  (tools/remaster_extract.py; RemasterExe.java on the device, same bytes: SHA-1 cebb705a...).
  It is the same 1.2 US NV program as the 2013 FF8_EN.exe: .rdata/.data identical, .text 261
  bytes apart (58 call operands through Dotemu's AF3DN.P wrappers in 2013, one 30-byte patch
  at 0x5699B7). FFVIII_EFIGS.dll is Dotemu's own static recompile of it: not needed.
- FFNx runs the Remastered as on the PC (FFNx-FF8_2000 + the Remastered's data): the original
  program, FFVIII.exe beside it as the marker, main.zzz / other.zzz read by ff8/zzz_archive.cpp
  through its file hooks. remaster.cpp is built now (archives opened at FFNx's host basedir; a
  model pointer read as a guest cell). The 2013 exe cannot stand in: its startup path code is
  where the two differ (it spun in 0x401200's drive search); the Remastered's program is lifted.
- Its code patches differ (232 more code writes, the file hooks' replace_function sites):
  config/ffnx_manifests/ffnx_manifest_ff8_remaster.json, recorded in Remastered mode
  (tools/ff8_manifest.sh remaster). The lift takes every manifest, so one kit serves both.
- Steam redirection (dotemuCreateFileA) is skipped in Remastered mode (the 2000 program opens
  files itself; FFNx's hooks map them into the archives).
- Import: a folder with main.zzz (or FFVIII.exe / FFVIII_EFIGS.dll) imports as the Remastered:
  FFVIII_EN.exe.dat rebuilt into ff8_en.exe, the two archives copied, the marker written. Steam:
  the 2013 release when the account has it, else the Remastered (app 1026680).

## 2026-11-21 Device tests of the 2013 edition, test points, mods
- Tested on the Thor: in-game save (slot1_save27.ff8 + metadata.xml), OpenGL ES renderer,
  60 FPS (ff8_fps_limiter 3), Report a problem, folder import through Android's picker.
- The test API's pad in FF8 (FFNx's Steam layout): 0x1000 confirm, 0x2000 menu, 0x8000 cancel.
- Test points (Hyne's location table names the saves): save 01 B-Garden Hall (Triple Triad,
  Balamb plains battles), 03 Laguna dream 1 at the Galbadia Hotel (Julia's Eyes On Me), 09
  Deling Gateway (disc 1 -> 2 in ~15 min), 10 MD Level (FH concert ~1 h on), 11 Garden deck
  (disc 2 -> 3), 28/30 disc 3 with the Ragnarok, Slot2-02 Lunar Base (FMVs, vocal Eyes On Me).
- Mods: Junction VIII's catalog is 7th Heaven's format with iroj:// links and .iroj archives
  (same IRO container): the launcher's catalog/download code takes both; the overlay (src/mods)
  is unchanged. Default subscription: Tsunamods Catalog (Junction-VIII-Catalogs canary).

## 2026-11-21 Remastered boot: the drive search, and hooks above FF7's .text
- The 2000 program's game paths (0x401200) ask GetDriveTypeA for its DataDrive ("CD:"), and if
  that is not the drive type it wants, try c:, d:, ... until one is. FFNx's Remastered mode
  patches the wanted type to DRIVE_NO_ROOT_DIR (+0x1F0), which "CD:" is on a PC, so the search
  never runs. The CRT shim answered DRIVE_FIXED for everything: an endless loop (the watchdog's
  0x401200 + sprintf). src/hle/ff8_win32.c answers as Windows does (c: fixed, the rest
  no root). The 2013 exe asks AF3DN.P (dotemuGetDriveTypeA) instead and is unaffected.
- src/host/portable_guest.h and src/interp/x86_interp.c still bounded entry overrides and
  call-site hooks by FF7's .text end (0x7B6000): FFNx hooks above it were installed but never
  ran. FF8's .text runs to 0xB69000 (its CRT at the end): 8 hooks in the 2013 manifest
  (0x8DDD87.., 0xB664A0, 0xB66560, 0x84F958) and 11 in the Remastered's, among them
  _filelength (0xB67C00), so every file read from main.zzz got size -1. Both now use
  game_image.h (the kit carries it for the generated code; a new lift version).
- files/ffnx_debug.toml: key = value lines over the launcher's FFNx.toml (trace_files etc.);
  files/env.txt FF7_FFNX_MANIFEST=<path> now writes each hook's "installed".
- FFNx calls the game's CRT through gfn<int(int, long, int)> (_lseek, _lseek_lk). Android's
  long is 64 bits: the offset went over as two stack words and whence (SEEK_END) landed in
  the high one, so every "seek to the end" was a seek to 0 and every file size 0. guest_abi.h
  now passes a long / unsigned long as one word and takes it back from eax alone, as
  Windows' 32-bit long is. (The Remastered's save list: LZS decompressing an empty buffer.)
- The Remastered's archive files went to the game as host descriptors (59, ...). The world
  map's file layer (0x51BF50) takes any descriptor as an index into its own 20-entry table at
  0xB8D480 and freed the "file" of "file_system.cpp" that follows it. On Windows FFNx's own
  CRT numbers them from 3, like the game's: zzz_archive now hands the game small numbers
  (19 down to 10, away from the game's own from 3), the host descriptor kept inside.

## 2026-11-21 The Remastered plays; mods on it; the field opcode table
- The Remastered on the Thor: HD title, block list with the new portraits, fields with the
  HD models, the world map, a battle (Ruby Dragon), its own OGG music from other.zzz.
- Mods (Junction VIII's catalog): SkipIntro (5 .hext files) applies after FFNx now, as FFNx's
  hextPatcher does on the PC: applied before it, FFNx followed a patched call (0x52F327) while
  finding its addresses and crashed. "Force high res models" has one ModFolder with
  ActiveWhen="1", which Junction VIII evaluates as false (IsConfigActive wants an operator),
  so the mod's root serves: Wrap.Run maps the root when no folder is *active*, and the
  overlay had asked whether any was *declared*. 7th Heaven's FF7 catalogs (left by early
  builds) are dropped from the subscriptions.
- STOP: ICALL to unlifted VA 0x00523030 (the Lunatic Pandora field): the field script's
  opcode table (0xB8DE4C, 394 handlers) had two handlers the catalog never made functions:
  data-scan false starts a few bytes before them (0x523012, 0x522000) decoded across them.
  tools/table_seeds.py seeds every uncatalogued entry of a .rdata/.data run of code pointers
  that is 80% catalogued (7: the two field opcodes, 5 in other tables); pcrecomp patch 0026
  keeps seeds over a straddling decode. Not tools/ffnx_seeds.py: it makes FFNx's
  mid-function sites entries (0x46545F, 0x4657DD, inside 0x4653B0/0x465720, which FFNx
  patches into a tail jump and which run interpreted); split there, the intro crashed in
  FFNx's replacement. Catalog: py -I tools/table_seeds.py game/ff8_en.exe <a catalog built
  with no seeds>; py -I tools/run_lift.py catalog game/ff8_en.exe analysis/seeds.json
  analysis/catalog.json (gzip to config/). 57,645 functions.
- The bottom screen in FF8 battles: battle slots (0x1D27B10, 0xD0 each: 3 party, 5 enemies),
  current/max HP and ATB as u32 at +0x10..+0x1C, element defense u16[8] at +0x44, status at
  +0x08/+0x80, level +0xBC; the enemy name is the first dword of the info at +0x00 (FFNx
  voice.cpp). The play clock is the savemap's game_time (the header's is the last save's).
- Bottom screen portraits: Portraits.java cuts the faces from the player's files: the 2013
  release's Data/lang-en/menu.fs (menu/hires/Face_b00/b01.TEX, LZSS, 256 x 256 16-bit), the
  Remastered's main.zzz (textures/hires/face_b00/b01.tex.png, its HD sheets). Both sheets are
  4 x 2 faces of 64 x 96 (b00: Squall, Zell, Irvine, Quistis / Laguna, Kiros, Ward; b01:
  Rinoa, Selphie, Seifer, Edea). The bottom screen is drawn in the launcher's orange.
- Frame rate: the game counts frames and FFNx's FF8 limiter scales nothing. ff8_fps_limiter 2
  ("30 FPS battles", the default until 0.1.2) runs battles at twice their speed and 3 (60 FPS) at
  four times. The default is 1 (battles 15, the rest 30); smooth motion comes from frame generation
  (src/ffnx_port/framegen.cpp).
- The 2013 edition after all of the above: SkipIntro, Force high res models (d000/d009/d024/
  d027 from the mod), a battle, the bottom screen. A folder import of the 2013 release deletes
  the Remastered's copies (main.zzz, other.zzz, FFVIII_EN.exe.dat; 2.8 GB).
- Known: in the Remastered, Down does not move the cursor in the Continue block list (it does
  on the title menu, and in the 2013 edition); the game sees it (engine mapped 0x4000).
- Steam on the Thor: QR sign-in, ownership (app 39150), Repair from Steam (every file checked),
  and a full download (347 files, 1.66 GB in 309 s; FF8_EN.exe 03230c11..., the wrapped one).
  The test API's REPORT/SCREEN/STEAM_DOWNLOAD/STEAM_CLOUD actions were never in the manifest.
- Place names: menu/areames.dc1 (u16 count, u16 offsets, FF8 text) by the savemap header's
  location_id, read from menu.fs (or the Remastered's main.zzz). Text code 0x0E nn is a region
  name: 0x20-0x27 Galbadia, Esthar, Balamb, Dollet, Timber, Trabia, Centra, Horizon (Deling),
  0x2D Deling City and 0x3E Garden as the save list shows them; the rest are left out.
- Not a bug: Down in the Continue block list wraps inside its page of three (Left/Right turn
  pages); three presses come back to the same block.
- Remastered: HD portraits from main.zzz, the opening movie (New Game), a GF summon in battle.
- Steam, both editions on the account: the launcher asks which to play (a first download),
  Game files can switch to the other edition from Steam, Repair keeps the installed one. The
  account check found both (39150, 1026680). SteamLink.open() threw for an account without the
  2013 release (ownedApp); it takes the Remastered now. 2013 -> Remastered from Steam: 3 files,
  2.8 GB (depot 1152240 AccessDenied, not one of them).
- Languages: the Remastered's main.zzz has data/lang-{en,fr,de,es,it,jp}; FFNx's Remastered
  mode runs the English program in any of them (game_language). The launcher offers English,
  French, German, Spanish, Italian with the Remastered (not Japanese: its own program and
  fonts); the 2013 release stays English (one exe per language).
- Place-name prefixes: text code 0x0E nn is entry nn - 0x20 of main's namedic.bin (32 names:
  Galbadia ... Fishermans Horizon, East Academy, Desert Prison, Trabia Garden, Lunar Base,
  Shumi Village, Deling City, Balamb Garden, ..., Ultimecia Castle, Garden, Deling), read from
  the player's files, in the game's language.
- Steam account, read only (as asked): the 2013 cloud has no FF8 files for this account; the
  stats read at sign-in works (schema 28973 bytes, 0 stats). Cloud saves and achievements stay
  off in 0.1.
- The Remastered from Steam, tested end to end: a 503 from a busy content server stopped it
  (a chunk had 6 tries over ~10 s; now 10 with pauses up to 30 s, ~3 min), and after 2.8 GB
  RemasterExe ran out of the launcher's heap (growing streams and copies, several times the
  37 MB program): it writes one array of the exact size now, and the app has a large heap.
- French on the Remastered (game_language 2): the game's menus and text, and the bottom
  screen's place names and spell names (Brasier, Foudre ...: the kernel's), no fault.

## 2026-11-22 Steam achievements; 60 FPS
- FFNx's FF8 achievement code (SteamAchievementsFF8: 45 achievements, the 2013 release's
  counters nmy_kill / mag_draw / mag_stck / won_card) installs its hooks only with
  enable_steam_achievements on, and both manifests were recorded with it off.
- Fixed in 0.2.0 (the sixth copy of the "breaks apart" effect, tools/ffnx_edit_ff8.py; the overwrite
  was reproduced at the same place by forcing that effect): battles sometimes stopped on "ICALL to unlifted VA 0x008D0017 from func 0x00508420"
  (0x508420 walks the battle task list and calls each task's [esi+8]). The STOP report now dumps
  guest memory at the registers: the list head [ebp] points at 0x02643E30, and what is there is
  not a task but model-like data (FD15FFE2, FD2AFFEF: pairs of small negative shorts), so
  something wrote over the list or the head points into the wrong buffer. Measured with
  scripted battles (world map, block 27, 30 FPS battles): achievements on with FFNx's
  achievement hooks 5 of 10, with every hook group skipped (temporary switch) 2 of 21; with
  "Force high res models" off still 1 of 6. Not the in-game Steam sync (it is gone, below,
  and the stops stayed). Achievements off: 0 of 3 so far, too few to call.
- The game's process makes no Steam connection now: unlocks wait in pending.txt (the companion
  shows them at once) and the launcher sends them when the game has closed, and at Play.
- The Remastered manifest is recorded again with achievements on (files/ffnx_debug.toml
  enable_steam_achievements = true, tools/ff8_manifest.sh remaster): 353 hooks, 26 of them the
  achievement hooks (Triple Triad, GF unlock, SeeD rank, Gil, level, kills, junk shop, Chocobo
  World, magazines, Obel Lake...), 339 code writes, 0 lift failures. The two programs share the
  hooked code, and the lift takes every manifest, so it serves the 2013 release too.
- manage_time_engine (FFNx finds it at WinMain+0x23) is not hooked on the Remastered: Dotemu's
  patch at 0x5699B7 puts NOPs over that call, so FFNx resolves junk (0x90E72A62, installed 0).
  The 2013 manifest keeps the hook at 0x569971. Expected, not a fault.
- Each edition is its own Steam app with its own list: 39150 (UNLOCK_GF_QUEZACOTL, ...) and
  1026680 (NEW_ACHIEVEMENT_1_x). The sync now uses the edition installed (SteamLink
  installedApp), not the first the account owns, and the game only uses a cached state of that
  app. Stats: steam_android.cpp keeps them (state.txt "stat", pending.txt "stat\t<name>\t<value>"),
  SteamLink sends the larger of the game's and Steam's value with the unlocks; the in-game sync
  only connects for unlocks (stats go with the next unlock or Play).
- files/steam/dry-run: the sync logs what it would send and sends nothing (testing with saves
  that are not the player's: the 100% test set would unlock achievements nobody earned).
- 60 FPS (ff8_fps_limiter 3, FFNx's frame limiter at 60 in fields, the world map, battles and
  swirls; no interpolation): measured on the Thor with SurfaceFlinger, 59.6-59.7 fps in the
  field and in battle. Walking covers the same ground in the same time as at 30 (the field
  moves by elapsed time), and a GF summon plays.
- Files named after FF7 (kept from the FF7Recomp fork) are renamed: src/{host,hle,android}/ff7_*
  -> ff8_*, cmake/ff7core.cmake -> ff8core.cmake, the run log ff7.log -> ff8.log (and
  ff8.prev.log), the game library libff7.so -> libff8.so (GameBuild renames a 0.1.0 build once,
  so no rebuild), libff7launcher.so -> libff8launcher.so, the ff7_core / ff7_rcheevos archives.
  Function and macro names (ff7_*, FF7_*) are unchanged; FFNx's own ff7/ code is FFNx's.

## 2026-11-24 Mod textures of different sizes on one page (#8; 0.2.2)
- octom6 (Remastered, 0.2.1): Lunar Cry Plus closed at the start of a battle, Horizon Pack Plus in Dollet.
  Both faults at the same address, the load in ModdedTexture::drawImage's unequal-scale branch:
  scaleRatio = targetScale / sourceScale was cut to a whole number, so a 7x texture on an 8x page
  read rows past its image (FFNx's own code; fixed in tools/ffnx_edit_ff8.py).
- Test: tests/texture_scale/run.sh (every pair of scales 1..16; 86 pairs fail with the old code).
  On the Thor: solid PNGs game/mods/Textures/world/esk/chara_one/model0-0 (20x64) at 7x and
  model0-1 (44x64) at 8x, _00.png, crash 0.2.1 on loading a world map save with the reporter's
  backtrace; 0.2.2 loads it. The sizes come from FFNx's "must be scaled" warnings with 1x1 PNGs.

## 2026-11-24 A mod's field backgrounds (#13; 0.2.3)
- AxlRose's WIP (field/mapdata/<field>/<field>.dds, BC7): its menu textures loaded, none of its 303
  backgrounds. FFNx looks for that layout only when dirExists("<mods/Textures>/field/mapdata/<field>"),
  else it falls back to Tonberry's names; the overlay resolves files, so the folder was missing.
  Both editions. ff7_mods_has_dir (src/mods) answers for folders; asked only there (ffnx_edit_ff8.py).
- Not in ffnx_stat: FFNx then finds a mod's hext/ folder and lists it with std::filesystem, which
  throws (the game stopped at boot).
- Test: a folder mod with the mod's mod.xml and a magenta BC7 bvtr_3.dds (2752x1024, block 02 Train),
  Remastered: 0.2.2 logs "Directory does not exist, fallback" and draws the game's own, 0.2.3 draws it.

## 2026-11-25 Demaster texture pages; the save-state buttons (#14)
- src/ffnx_port/demaster.cpp. Thor, Remastered, a mod of numbered pages (PNG and DXT5 DDS): world map (texl 11, 12;
  wmset 13, 14, 28), a battle's stage (a0stg pages 16, 18, 20) and the train (field_bg bvtr_3) all draw from it; the
  minimap stays the game's own. Water is 28 and sky 14, as Demaster's comments say. wmset_013 covers the Garden,
  where Demaster's comment says "moon texture + fx": open. Not tried: a real Demaster mod, the 2013 release.
- Save-state buttons: ButtonMap.STATE_*, nativeStateButtons, ff7_platform_state_buttons (L2/R2 are triggers).
  Thor: the defaults, save on R1 with load on L2, Select+L1 then does nothing; the swap and a choice in Settings.

## 2026-11-25 Shops in 16:9 (#19); music mods (#17; 0.2.6)
- 16:9, both editions: opening a shop closed the game (host pc 0x4ED5B0). FFNx's widescreen shop panels kept three
  game functions as native pointers (`using X = int (*)(...)` with reinterpret_cast, which the casts pass does not
  see). tools/ffnx_edit_ff8.py makes them guest::gfn. The other FF8 files have no more of these in what is built
  (kernel_command and kernel_magic do, and are not built).
- Junction VIII sets external_music_path to data/music (FFNxConfigManager.OverrideInternalKeys); FFNx's default is
  data/music/dmusic/ogg, so OST-RF's music/<name>.ogg was never asked for. GameInstall sets it; audio.cpp tries FFNx's
  own folder after it.
- Thor, 16:9: Remastered, Call Shop (a save edited to have it): Buy and Sell draw, no fault; a field's menu. Music: a
  folder mod with OST-RF's mod.xml and layout, data/music/field.ogg loaded in both editions, the Remastered's own
  058s-garbadia.ogg where the mod has none. The full OST-RF was not run.
- Seen in #19's log, not looked into: a fault while leaving the game after a save state was loaded
  (0x4A28C0 -> free -> 0x561169).
- Save checksum: CRC-16 0x1021, 255-entry table (entry 255 is 0), 0x1350 bytes from 0x1D0, inverted; at 0x180 and 0x1520.

## 2026-11-25 Panels over the game on one screen; on-screen buttons can be hidden (0.2.8)
- From FF7Recomp 1.1.50, 1.1.51 and 1.1.54 (its #87, #88): PanelButton, GameActivity.panelKey, "panel_button", "panel_key",
  "touch_hidden". Start is FF8's pause, L3 starts FFNx's shortcuts (both lost to the panels when chosen), R3 is free.
- FF8 only: before a game is loaded the panels are black; the hide arrow is drawn there too (also in Side by side).
- Thor, `wm size 1600x2560`, Remastered: button tap, drag (opens on its half), arrow at the title screen, tap beside, drag and
  on-screen X beside do not close; R3 and Start toggle, Select+R3 passes, Select+Start asks to leave; Side by side; with the
  second screen on no button and Start pauses. L2 and the D-pad hidden: not drawn, not pressed. Not tested: the Buttons shown
  list on the Thor, the kept place after a restart, L3, a bar that stays visible. Java only: no kit change.
- 0.2.7 was a test build of the local branch fix/catalog-race, never released.

## 2026-11-26 EXP from battles, 0x to 10x (#20, 0.2.9)
- When a battle is won, 0x494D40 (called at 0x486370 and 0x486566) adds up the EXP: each party member's share at
  0x1CFF574 (3 u16), the killing-blow bonus at 0x1CFF57A (3 u16), each capped at 60,000; the GFs' shares are worked out
  there from the same total (0x1CFF580). The results screen shows share + bonus and pays it (0x4A4461 -> 0x496CB0).
  boosters.cpp hooks both calls and multiplies the six values afterwards, so the screen shows what is paid; GF EXP is
  not changed. Read once from boosters.txt `exp=` (FF8: ff8_boosters_frame from companion.cpp, which never called
  ff7_boosters_frame); hooked only when it is not 1. Settings > Battles (FF8, BOOSTERS off).
- Thor, Remastered, Esthar world map (Slot 1 block 11): x0 239+0 -> 0, "EXP Acquired 0P" and the game's own "Didn't
  receive EXP"; x2 92+13 -> 184+26, paid (41155 + 210 = 41365); x5 92 -> 460, paid; x10 92+11 -> 920+110, all three
  level up (42->43, 47->48, 25->26). x0: the GFs still gain (bottom screen: Shiva +92, Ifrit +46, Quezacotl +23).
  The 2013 release, x0: 0 and "Didn't receive EXP".

## 2026-11-27 Save states: FFNx's blocks in the game heap (#20, 0.2.10)
- #20's report zip (Remastered, 60 FPS, 4:3): fresh launch, load slot 1 (saved in an earlier launch), soon after
  `[guest_alloc] FATAL: free of a corrupt or foreign guest block`, a texture page's image freed in the game's reload
  (0x464BD0 -> FFNx read_vram_to_buffer_parent_call2 -> 0x4653B0 -> free); a screenshot after a load shows flat textures.
- Same cause as FF7Recomp #77, never ported here: a load replaces the whole game heap, but FFNx kept host pointers to
  blocks it had allocated there (driver_malloc is guest_malloc on Android) and went on writing and freeing them, now in
  the restored game's memory: the texture decode picture (every upload, the load's own included), the key array (every
  frame), the texture reload fix's copies (written and freed inside 0x4653B0), texture mods' decoded images, the field
  model VRAM arrays (each field), the movie camera data, the battle swirl's framebuffer texture.
- FFNx-only buffers are host memory now (common.cpp image_data_cache, ff8_opengl.cpp reload_buffer, TextureRawImage).
  The ones the game reads live in ffnx_kept[] (ffnx_guest.h) and travel with the state (savestate_ffnx.cpp "ffnx-kept");
  a state without the record gets new ones on next use. ffnx_guest_scratch starts again after a load (ffnx_ss_loads).
- Not done: TexturePacker's maps (VRAM regions and image pointers -> textures, host state) still describe the running
  launch after a load until the game uploads VRAM again (next field or battle).

## 2026-11-30 FF7Recomp 1.1.64 parity
- Ported from FF7Recomp 6c86217 / 2e04467 / e71b16d (its #94, #95, #98):
  - Touch controls (Settings > On-screen controls > Size and layout): an optional analog left stick above the D-pad
    (GameActivity sends it as the pad's left stick when the real one is centred: nativePad lx/ly, the same path a
    controller's stick takes), floating sticks with a sized area per side (shown blue while editing), buttons moved and
    sized one by one ("Put it back in its group"), snap grid Off / Fine / Medium / Coarse. TouchControls,
    TouchLayoutActivity, PanelButton taken from FF7Recomp with FF8's button names (OK / BACK / CARD / MENU) kept.
  - Settings > On-screen controls: Vibrate when pressed (System / Always / Off, Haptics.java; also the panels' buttons in
    CompanionView, PanelButton and the guide tab) and Hide them after Never / 3 / 5 / 10 s.
  - Mods > Options shows each mod.xml Option's PreviewFile (modinfo value_previews, ff8_launcher_jni nativeModFile);
    a gold dot beside Mods / Get mods when installed mods have catalog updates; Get mods > Latest (newest ReleaseDate
    first, the date leading each row; the Junction VIII catalogs give plain yyyy-mm-dd) and Updates (only when > 0).
- Skipped: hold-confirm auto-fire following Confirm's button (FF7Recomp #98): FF8Recomp has no auto-fire to fix, the
  setting is behind FF7_CONTROLLER_EXTRAS (false), so boosters.txt never says autofire=on.
- Skipped: Advanced lighting (FF7Recomp #96) and the GLES IBL cube fix (#92): FFNx has no lighting for FF8 (cfg.cpp
  forces GAME_LIGHTING_ORIGINAL for ff8; lighting.init / draw, the shadow map and gl_draw_with_lighting are all behind
  !ff8), so enable_lighting does nothing here and Renderer::drawWithLighting is never reached. Chibi heads (#97): FF7 only.
- Settings as a page of its own (user request, 2026-11-30): the menu says "Settings ›"; opening it swaps the left menu
  for a window with "‹ Back" (also B / Back: onBackPressed, to the page before) and the page's table of contents.
  heading() records the headings while settingsPage() runs; buildSettingsToc lists them (a heading used twice is listed
  once). A tap scrolls the page to that heading; scrolling highlights the section being read (the last heading passed;
  the last one at the very end) and the list scrolls to keep it in view.
- Thor, Remastered, 0.2.10 with all of the above: the save-state fix (8+ loads: world map, mid-battle, after a game
  over, a normal save loaded after state loads, restart + resume, into the Garden cockpit field; 60 FPS 4:3 too: load
  mid-battle then the cockpit) with no guest_alloc FATAL and correct textures. A state saved with other graphics
  settings is refused by design (resume then starts the game). Touch: left stick walked Squall into a battle; floating
  area drawn blue; one-by-one moved A alone onto the coarse grid and back; Hide after 3 s hid them and a touch brought
  them back. Mods: option pictures switch with the choice (a test folder mod, removed after); Latest sorts by date.
  Settings page: arrow, contents tap and scroll-follow, Back entry and B back to the launcher (Mods page). Not tested: Always vibration (felt), the gold update dot (no installed mod
  has an update), floating stick play, Updates category.
- 0.2.11 (from FF7Recomp 1.1.65): the contents scrolled the left side (sideScroll) along, so Back / B showed the main
  menu scrolled down with the title cut off. refresh() puts sideScroll back at the top when the two windows swap.
  Thor: Settings scrolled to Mod cache, B, menu at the top.
- Tested later on 0.2.11 (Thor, 2026-11-30): touch_haptic Always vibrates through Vibrator (EFFECT_CLICK, Usage TOUCH,
  displayId -1 in `dumpsys vibrator_manager`), System through View.performHapticFeedback (displayId 0), Off none; every
  app's vibrations there read "scale: 0.00", so that is not a muted vibration. The update dot: catalog_installed.json
  with SkipIntro's version set to 0.1 gave the gold dots on Mods / Get mods, "Mod updates: 1", Update all (1), and
  Updates 1 listing SkipIntro with Update (file restored after). 2013: title, Continue into the world map (Garden), save
  state saved and loaded 3 times, then the cockpit field; correct textures, no FATAL. Still not tested: the second
  screen's buttons vibrating (Cocoon was on the bottom screen) and floating-stick play.

## 2026-11-30 Magic from Draw (#21) and a 1.5x Speed button (#18), 0.2.12
- Draw > Stock: 0x48D554 calls 0x48FD20(attacker slot, target slot, spell id), the game's draw formula
  (rand 1..32 + (caster byte 0x1D27BCC - target's + 10)/2 - the spell's draw resist (0x1CF4070) + caster byte
  0x1D27BCF) / 5, minus 1 unless the target's draw list overrides it, 0..9, then adds the spell one at a
  time through 0x486A10 (battle magic at 0x1CFF082 + char*0x1D0 + slot*5, stops at 100) and shows "received N" from the
  same byte. boosters.cpp hooks that call (only when draw != 1) and multiplies the answer, capped at 100. 0x48D706
  (Draw > Cast) uses the same function only as a hit check, so it is left alone; field draw points are other code.
  Settings > Battles > Magic from Draw 1x/2x/3x/5x/10x, boosters.txt draw=N.
- Speed button (Settings > Battles): speedsteps=0 2x on/off (as before), 1 1.5x -> 2x -> 3x -> 1x, 2 1.5x on/off.
  companion.cpp command 1 now goes to ff8_boosters_speed_button (boosters.cpp); the snapshot adds "speedx" ("1.5") for
  the bottom screen's label and the top-right badge (CompanionView.speedText). FFNx's popup says "Speed: 1.5x" (%g).
- Thor, Remastered, 0.2.12: Draw x5 on the world map (Esthar plains): Firaga 6 -> 30 twice; Zell's Blizzaga (none
  before) 30 + 15 + 40 + 30 drawn, then Stock greyed out (the game's "already 100"). Speed button on 1.5x/2x/3x:
  1 -> 1.5 -> 2 -> 3 -> 1, the panel says "Speed 1.5×" and the top-right badge "1.5×"; on the default (2x on/off)
  1 -> 2 -> 1. boosters.txt read: "magic from Draw x5, Speed button 1". Not tested: 2013 with these, "1.5x on/off".

## 2026-11-30 4:3 with battles at full height (#14); the rest of #20; profiles and setups (FF7Recomp 2.0)
- Settings > Display > "4:3, battles at full height" (aspect 4): FFNx renders 4:3 (aspect_ratio 0) with
  ff8_fill_height = true, a new FFNx option (tools/ffnx_edit_ff8.py): FFNx's widescreen code runs with a view as wide as
  the 4:3 frame (wide_viewport_x 0, width 640, wide_game_width 640), so battles, the world map and the swirl use the whole
  height (FFNx stretches the battle's 216 lines to 240, as in 16:9) and fields keep their bars. The menu viewport
  widening (scale_x 2, offset -64) is skipped for a 640 view. GameActivity shows aspect 4 as 4:3.
- Running tools/ffnx_edit_android.py on the working tree to apply that showed the tree never got several #20 edits: the
  0.2.10 commit changed existing edits' replacement text (keys, blend modes, movie camera, vram arrays: kept with save
  states) and added new ones (texture reload copies, texture_packer and mod images, image_data_cache: host memory), but
  the shipped objects still called guest_malloc (llvm-nm). The re-run nested or doubled the changed ones (blend modes
  defined twice, the keys block nested; input.cpp's include and `if (0)` doubled because of its mixed line endings);
  fixed by hand to what a pristine run gives, and input.cpp made CRLF throughout. Don't re-run the applier on the tree.
- Thor, Remastered, with all of that: world map and battles fill the 4:3 height; save state mid-battle loaded 4 times,
  then after winning, loaded again from the world map; a state on the world map loaded 3 times, then the menu and the
  Garden's cockpit field: no FATAL, textures right.
- Profiles, ready-made setups, community setups (FF7Recomp 2.0 parity; ModLibrary, Setups, Community, setups/setups.json,
  TestControl PROFILES / test_profile / test_setup): a new profile starts with mods off and profile.xml follows it,
  switching back restores profile.xml byte for byte; Get mods has Setups (none yet) and Community ("open soon" until
  setups.json has a server address).

## 2026-11-30 Missable warnings (FF9Recomp 1.0 parity), for 0.3.0
- companion_ff8.cpp sends "sc": savemap field.game_moment (field var 256, "Main Story quest progress", u16 at savemap
  0x0E60). Missables.java: stretches {from <= sc < to, place, things}, values from the game's own writes to var 256 in
  field.fs (a decoder over every JSM script; matches brofar/ff8-memory storyId.md), things from Jegged / rpgsite checked
  against the scripts' story checks. No bosses named, no reasons, only the current stretch. Kept to well-sourced
  stretches; the Disc 3 "before the end" stretch starts at 3700 (Ragnarok with Laguna), not at each item's first chance.
- CompanionView: FF8's Auto tab (not in battle) gets a gold "Can be missed here: N" strip; a tap opens the list (V_MISS);
  a new stretch opens it once with a flash (companion prefs miss_seen). Settings > Second screen > Missable warnings
  (launcher pref "missables", read by the panels at start). Test only: TestControl SET miss_test_sc N fakes the value.
- Anchor gotcha (as FF9 warned): 750 is set when the Garden heads for Balamb, so a save on the Centra plains reads 750;
  that stretch's heading is "Before you finish in Balamb".
- Thor: faked 382 -> "Before you leave Deling City" with 2 things, the flash, tap closes/opens; the real value of
  Slot 1's newest save -> the Balamb stretch (Pandemona not yet drawn: right); the setting off -> no strip.

## 2026-11-30 0.3.0 (joint launch with FF7Recomp 2.0 and FF9Recomp 1.0)
- FF7Recomp #99 parity (605e569): floating sticks drawn only while held, Haptics as USAGE_PHYSICAL_EMULATION on API 33+
  (Thor: dumpsys vibrator_manager shows it), floating areas to 400%, Extra fine grid on a sideways-scrolling row.
- Community share tested live: "TEST ff8 (take down)" shared from the Thor, published by the user on /admin, shown under
  Get mods > Community 1 with its mods; taken down afterwards by the user.
- Release smoke test on the Thor: 0.3.0 installed, kit unchanged ("Ready"), Continue -> world map at aspect 4 fills the
  height; a 16:9 state refuses to load at 4:3 (expected); the missables list's footer said "Settings > Screens", the
  page is "Screen": fixed. Ready-made setups: none yet (setups.json "setups": []), they can come without a release.
- Still open: #20 textures after a state load (TexturePacker host state; design in the issue-check pending file).

## 2026-11-30 #20 textures after a state load: the TexturePacker map travels with states, 0.3.1
- Cause confirmed on the Thor (0.3.0, Remastered): a battle state saved, the app restarted, loaded at the title ->
  Squall's head drawn with another texture. FFNx's TexturePacker (_tiledTexs: image data pointer -> VRAM rect,
  _vramTextureIds, _textures with their HD mods) is host state of the launch; the state's guest pointers were matched
  against the current launch's map.
- Fix: TexturePacker::ssSave/ssLoad (tools/ffnx_edit_ff8.py, "GitHub #20 (0.3.1)", applied by hand) + the
  "ffnx-texpacker" hook in savestate_ffnx.cpp, registered before "ffnx-textures". Saved: _tiledTexs (guest VAs),
  _vramTextureIds run-length, each texture's recipe (setTexture args: names, rects, textureCount, rgbaModifier;
  setTextureBackground args: rect, maxW, tiles, extension) and animation frame state. On load: clear both maps, make
  each texture again (HD images loaded again), then the VRAM ids as saved. World map redirections are not rebuilt.
  States without the record (0.3.0 and older) load as before.
- Thor, Remastered: battle state after a restart -> right faces and command box; the same state twice in one launch;
  a 0.3.0 state still loads. Log: "texture map made again: 15 textures (9 with images), 17 image data blocks".
- Not fixed, separate: a state saved in the Garden's cockpit field (Garden flying) loads with a huge zoomed-in view,
  with or without a restart, on 0.3.0 too. Not tested: 2013 with this.

## 2026-11-30 Field states loaded from another scene came out zoomed in (Remastered), 0.3.2
- Repro (Thor, Remastered, 16:9): state saved in bgsido_7 (the Garden deck while flying), loaded from the world map
  or the title -> huge flat shapes; saved and loaded in the same field -> fine.
- Causes, both FFNx host state set when a scene starts: (1) remaster.cpp field_model_divisor_map (per-model divisor
  for the HD field models, keyed by the game's model addresses) kept the other scene's table -> models unscaled;
  (2) the renderer viewport (common_setviewport: current_state.viewport, d3dviewport_matrix, scissor) kept the world
  map's wide view -> the field spilled past its 4:3 frame.
- Fix: savestate_ffnx.cpp hooks "ffnx-field-models" (the divisor table) and "ffnx-viewport" (common_setviewport with
  the saved viewport after load). No FFNx source edits (field_model_divisor_map is a global).
- Thor: bgsido_7 state from the world map and from the title -> as saved; a world-map state from the field -> right;
  a battle state from the field after a restart -> right. World map loaded from elsewhere still shows the plainer
  ground (TexturePacker redirections are not rebuilt).

## Touch battle menu (FF7Recomp 2.0.1/2.0.2 parity)
- battle_menu_ff8.cpp reads the menu and steers the game's own cursor (D-pad steps, measured; OK retried while an
  attack plays and the game drops presses). Its header has the memory map: the menu state 0x1D7685B (7 commands,
  0x16 a window of its own), the slot 0x1D76844, the command row 0x1D76843, Right-held-on-Attack 0x1D7684A (the
  Limit: hold Right ~10 frames, then OK with Right still held), battle records 0x1CFF000 + 0x1D0 * slot.
- Lists share the slot 0x1D768D0: Magic 0x4C8820, Item 0x4C8540 (the battle's item list 0x1D28E78, 32 x 5 bytes,
  blank places kept), GF 0x4C8250 (junctioned GFs in GF order, savemap HP); Draw puts 0xE (spells at +0x24) then
  0x17 (Stock/Cast) there. Cursor +0x1C (absolute, 4 a page), +0x14 is 4 while a list takes input, 9 while its
  choice is targeted.
- Targets: window 0x1D76878 + 0x2C * [0x1D76A78], +0xC the targets the hand is on (bit per slot: 0-2 party,
  3-7 enemies). The window keeps its last values: choosing is when the game draws its hand (48x32, uv 0.8125,0,
  rhw 1) above y 316, or a list waits (+0x14 9). A KO'd member's hand is drawn low, near the windows.
- Hiding the game's windows: only flat 2D draws (rhw 1) below y 316 of 480; FF8 draws the battle ground
  pre-transformed too (rhw near 0), which must stay. FFNx gl.cpp routes FF8 battle 2D draws (ffnx_edit_ff8.py).
  Between turns the windows stay (a Limit's own prompts, such as Duel's, are drawn there).
- Fixed in 0.4.3: a battle state resumed from the launcher had no command menu and every turn took Attack. Not the
  menu's: quickboot's FF8 resume waited for the field to see the load finish, so after a battle state it kept
  pressing OK (its logo press) every 1.5 s. See docs/SAVESTATES.md for the crash that came with it.

## 2026-12-01 Steam connections fixed (0.4.4; FF7Recomp 2.0.8 parity)
- Every Steam connection failed from 0.3.0 to 0.4.3 (sign-in, Sync achievements, Download/Repair from Steam,
  Lossless.dll from Steam), shown only as "disconnected from Steam". Cause: 0.3.0's network security config
  added a loopback `<domain-config>` (cleartext to a community server through adb reverse). With any
  domain-config, Android's trust manager refuses the 2-argument checkServerTrusted that JavaSteam's WebSocket
  client (Ktor CIO) calls: CertificateException "Domain specific configurations require that hostname aware
  checkServerTrusted(X509Certificate[], String, String) is used". Found and reproduced by FF7Recomp; reproduced
  on the Thor with FF8 too (that config: 8 of 8 attempts fail with it; without it: connected, signed in, stats
  read). The domain-config is gone: a community server for testing has to be HTTPS.
- Also from FF7 2.0.8: files/steam/steam.log (SteamLog.java: JavaSteam's connection-level log lines, no
  message contents or tokens) goes into problem reports; the error message names the real cause; FF8 never had
  FF7's retry on another server, and now tries up to 8 servers within 90 s (sign-in, sync, open()).
- Not in 0.4.4: the touch menu's target picker change; it shipped in 0.4.5 (below).

## 2026-12-01 Touch menu: party members as targets (0.4.5; FF7Recomp 2.0.7 parity)
- Tapping a party member while the game's hand was on the enemies (Attack, or a spell that starts there) did
  nothing: the picker pressed Right, the hand crossed to the party, and the picker stopped. It checks it is still
  targeting by the game's hand quad (48x32 at uv 0.8125,0, drawn above y 316), and the hand the game draws over
  the party side is not that quad: last seen 11 frames before, over the enemy (logged: state 0x16, window 0:
  +2 F, +C 2, +E 7). Lists waiting for a target (+0x14 9, e.g. Curaga) skip the hand test, so heals were fine.
  While steering, targeting(..., steering=true) now trusts the target window alone.
- From FF7 2.0.7: a direction is kept while it takes the hand somewhere new and given up when it changes nothing
  twice or brings the hand back where it has been (lists that wrap, Right/Left between the sides, a back attack
  turning the sides around); Down, Up, Right, Left in turn, stopping after 8 such give-ups.
- ff8.log: "[bm] target N reached after K steps", "not reached (the hand is on 0x..)", or "the target window
  closed" with the state, hand and window values.
- Tested on the Thor (Remastered, Jelleye on the Centra plains, one state): Squall's Attack on Zell, Squall,
  Rinoa and the Jelleye all reached (8, 4, 7, 1 steps); Squall seen hitting Rinoa; Curaga from the Magic list on
  Rinoa healed her (531 -> 1969). Not tested: a real back attack (none could be forced), the 2013 release.
- FF7's other 2.0.7 fix (a command tap while the cursor is on Change row/Defend) has no FF8 counterpart.

## 2026-12-01 Lossless.dll without the Vulkan shaders (0.4.6; GitHub #26)
- A player importing a current Lossless.dll got "this Lossless.dll has no Vulkan shaders". Lossless Scaling's
  Steam depots, read on the Thor (all Windows, app 993090): public 993091 Lossless.dll 7,521,280 bytes with
  SPIR-V RCDATA 303-400 (98; framegen.cpp uses 353-400), the same file as the one installed since 0.2.0;
  branch "beta" Lossless.dll 5,435,904 bytes with RCDATA 101-302 only, no SPIR-V; depot 993092 (realm
  steamchina, public and lsfg-vk) the same kind without SPIR-V; branch "lsfg-vk" the public Lossless.dll plus
  lsfg-vk.dll (2,143,232 bytes: 98 SPIR-V at RCDATA 1-98 and one named resource) and README.txt. Branches
  legacy_3.1, legacy_3.0, ..., legacy_1.6 too. So the beta (likely the next public release) moves the shaders
  out of Lossless.dll into lsfg-vk.dll, made for lsfg-vk 2: none is byte-equal to the old ones, and they are
  a new design (16x16 groups, image arrays, bindings 0-23 with a constant buffer at 0), not usable by the
  lsfg-vk 1 engine here (LSFG_3_1P). lsfg-vk 2's source (git.lsfg-vk.dev) was not reachable.
- FrameGen.fromSteam tries Steam's public, then lsfg-vk, then legacy_3.1 branch and keeps the first
  Lossless.dll that has the shaders (SteamFiles.losslessBranch; only Lossless.dll is fetched). Depots of realm
  steamchina are skipped. FrameGen.check names a picked lsfg-vk.dll (90+ resources at 1-98, none at 101-400)
  and, for a Lossless.dll without the shaders, says where to get one (this button, or Betas > lsfg-vk on a PC).
- Also fixed: since 0.4.4 every Steam connection shares SteamLink.Session.CONFIG, and SteamFiles closed its
  cdn.Client, whose close() shuts down that configuration's OkHttp dispatcher: the next download in the same
  run failed with "executor rejected" (pressing Get Lossless.dll from Steam twice, or a Repair after it). The
  cdn.Client is no longer closed. FF7Recomp 2.0.8 has the same shared configuration.
- Tested on the Thor: TestControl STEAM_DOWNLOAD edition lossless with branches beta,lsfg-vk: beta refused
  with the new message, lsfg-vk added (same SHA-256 as the installed one), then again in the same run; the
  launcher's "Get Lossless.dll from Steam again" twice in one run: added both times. Not tested: picking a
  file (the system picker) with the new messages; frame generation itself (the dll is byte-identical).
- Still open: lsfg-vk 2's engine, for when no branch has the old Lossless.dll any more.

## 2026-12-02 Mod Trimmer (0.4.9, FF7Recomp 2.0.12 / FF7Recomp #106 parity)
- Options > Trim… deletes a mod's files that its chosen options never use (src/android/mod_trim.cpp, launcher
  only, in libff8launcher; the game and the kit are unchanged). Same rules as FF7Recomp: removable = under a
  declared ModFolder/Conditional that is inactive and under no active one (src/mods/mods.cpp reads active folders
  only, hext included). Always kept: files outside declared folders, mods with no declared folders, a root folder,
  PreviewFile pictures, folders whose ActiveWhen depends on ffnx_* keys, GameLanguage, options tied to
  ff7_fps_limiter or ff8_fps_limiter in FFNxConfig (FF8's launcher does not set them, kept to be safe) or set by
  another installed mod's <Compatibility> Setting. Unknown = keep.
- .iro: kept entries copied as stored into <mod>.trimming (version 0x10001), read back and hashed, then renamed
  over the mod. Folder mods: files unlinked, emptied folders removed.
- Trimmed mods: files/mods/trimmed.json {file: stamp, options}; options locked in every profile/setup while the
  stamp matches; reinstalling frees them. ✂ on the Mods row.
- Tested on the Thor (Remastered): device unit test (synthetic folder mod + v0x10000 .iro with every rule kind,
  incl. an ff8_fps_limiter-bound option and another mod's Compatibility Setting: 7 of 20 files dropped, kept .iro
  entries byte-identical, emptied folders removed); in the app with an adb-pushed .iro (shell-owned; the .iro
  path replaced it fine): plan 8 files, trim, trimmed.json written, ✂ on the row, options locked and no Trim…,
  Remove cleared trimmed.json.

## 2026-12-03 Frame rate switch during play (0.4.11; GitHub #25)
- FFNx's FF8 limiter (ff8_limit_fps, ff8_opengl.cpp) reads ff8_fps_limiter every frame, and Original speed (1)
  and Fast battles (2) differ only in the battle rate (15 or 30). boosters.cpp ff8_boosters_frame_rate_toggle
  flips 1 <-> 2 and shows a popup. As shipped (0) installs no limiter and 60 FPS (3) sets up at start: in those
  it only says to use the launcher. The switch lasts until the game closes; the launcher's setting is unchanged.
- Controller: L3 then A (FF7Recomp's battle enhancement slot, unused in FF8; gamehacks.cpp edit in
  tools/ffnx_edit_ff8.py, applied by hand). Bottom screen: "Battle FPS" in Battle+'s place (companion command 6),
  shown when the snapshot's fpsmode is 1 or 2, lit at 30.
- Not done: a Thor test (Thor flat on 2026-12-03); FF7/FF9 parity.

## 2026-12-04 Field movie end soft-lock (0.4.14; GitHub #29)
- Report (2013, Retroid Pocket 6, with and without mods): disc 2, Balamb Garden, leaving the classroom after saving
  the students: the movie plays, then no control and the NPCs stop. bg2f_21's director plays MOVIE 30 (disc01_30,
  Galbadia Garden ramming; camera data 119 frames) and polls field var 80 (savemap field header current_frame, which
  update_field_entities 0x529FF0 copies from get_movie_frame while flag 0x1D9CEC9 bit 2 is set) for >= 1, 30 and 118
  before MOVIESYNC / UCON. The movie's stop (sub_5304B0 -> sub_51F470) clears the flag, so var 80 keeps the last
  value copied before the stop.
- The original player counted every frame, so the scripts always saw the camera frame count. FFNx's FFmpeg player
  follows the clock (and the port's catch-up skips late frames), so the frame number jumps: on the Thor (Remastered)
  this movie stopped with the scripts at frame 116 of 119, the script never reached 118 and control stayed off.
- Fix (FFNx movies.cpp ff8_update_movie_sample, tools/ffnx_edit_ff8.py "GitHub #29", applied by hand): when a field
  movie stops, the scripts' frame is raised to the movie's last frame (movie_total_frames) if lower; FFNx.log
  "movie: ended with field scripts at frame X of Y". Same idea as FFNx's own skip-movie path (0xFFFF).
- Tested on the Thor (Remastered) with the reporter's save (classroom, bgroom_3): the movie ended at 116 of 119,
  raised to 119, control came back and Squall walked on. 2013 not run (same movie camera data, same FFNx path).

## 2026-12-07 Launcher menu sounds (0.4.15; GitHub #30)
- The launcher's Sfx.java was FF7's and switched off (MENU_SOUNDS false): FF7's audio.fmt layout and IDs. FF8's
  audio.fmt: a u16 count, entries from ID 0 of 20 bytes (length, offset, loop flag, count, 2 bytes, loop start/end),
  a WAVEFORMATEX and its cbSize extra; an empty entry is 38 bytes. 2791 entries; the Remastered's other.zzz holds
  the same two files (data\sound\audio.fmt / audio.dat, byte-identical fmt).
- Menu IDs from the game's menu sound function 0x4B92A0 (FFNx menu_play_sound_sub_4B92A0), 507 calls: 1 cursor
  (FFNx trace on the title menu), 2 after tests of 0x40 (Cross, confirm; 57 sites), 3 after 0x10 (Triangle, back;
  78), 5 the buzzer. All 0.18 s except 5 (1.34 s).
- Testing note: FFNx use_external_sfx = true (only set for the trace) stalls the game's logic after the first
  sound on Android while rendering goes on. Not used in releases; not investigated.

## 2026-12-07 Chocobo World (GitHub #28): plan
- Chocobo_EN.exe (2013 release only): 1.7 MB, SteamStub 3.0 not encrypted (tools/unwrap_steamstub.py: original
  entry 0x409105, base 0x400000). .text 0xE000 (~19,800 instructions, integer only: no FPU/SSE to speak of),
  .rsrc 1 MB (its pictures). Imports: KERNEL32 (57: CRT, heap, files), USER32 (22: one window, message loop,
  BeginPaint/InvalidateRect), GDI32 (6: CreateBitmap + StretchBlt: one picture scaled to the window), WINMM
  (midiStream* music, PlaySoundA, timeGetTime), DINPUT (DirectInputCreateA), AF4DN.P (dotemuCreateFileA/Mutex).
- Its link with FF8: SAVE\CHOCORPG in the game folder ("%s\SAVE"), the file FF8's menu sends Boko through.
- Approach: interpret it, nothing lifted (so no on-device build and no game code in the APK): src/interp/
  x86_interp.c already covers every instruction class it uses (string ops, rcl/rcr, div). A small libchocobo.so
  (interpreter + pcrecomp image_loader + its own HLE: window/GDI -> an Android Bitmap, DirectInput -> the pad,
  midiStream -> MIDI, PlaySound -> SoundPool, files -> game/) in its own process (ChocoboActivity,
  android:process=":chocobo"), started from the launcher for the 2013 edition. recomp_lookup/-manual return NULL,
  recomp_lookup_import maps its IAT thunks to the HLE.
- Steps: PC/headless prototype to the first drawn frame -> Android activity, controls, sound -> launcher entry ->
  Thor test with a save that has Boko -> release, reply on #28.

## 2026-12-07 Chocobo World shipped (0.4.16; GitHub #28)
- Built as planned: src/chocobo (chocobo_host.c: the program's USER32/GDI32/WINMM/DINPUT and the
  KERNEL32 bits win32hle lacks; chocobo_jni.c: screen polling, AAudio mixer + square/triangle synth
  for its MIDI; chocobo_headless.c: bring-up runner). pcrecomp patch 0029 (hle_guest_interp).
- What running it whole in the interpreter needed:
  - GetCommandLineA / GetEnvironmentStrings: win32hle returns host statics (64-bit addresses): guest copies.
  - MSVC's _alloca probe (0x40DC40) moves its return address: the interpreter ended the run there.
    Native, via the (otherwise empty) dispatch table.
  - 0x40208D formats the packed date and time (0x4073C1, every frame) by repeated subtraction:
    ~150,000 loops a frame, 99 % of the time. Native, same result: 40 M -> 0.23 M instructions/s,
    ~7 % of a core on the Thor.
  - timeGetTime busy-wait (20 ms ticks, 0x406323): a short sleep after 4 unchanged reads.
  - Quitting: WM_CLOSE first (it saves Boko in its close path, then PostQuitMessage); a WM_QUIT of
    ours ahead of it skipped the save. WM_QUIT only after 3 s. The app waits up to 4 s for it.
  - MIDI buffers come back (MOM_DONE through its callback) from midiStreamStop and timeGetTime too:
    it waited for them while closing.
  - Button presses latched until it has read them once (adb taps are shorter than its frame).
- Save: FFNx redirects FF8's save\chocorpg to <game>/save/user_0/chocorpg.ff8 (file.cpp, lower case,
  \ -> _, + .ff8). Chocobo World's SAVE\* paths map the same way (hle_host_path), so both use one file.
- Tested on the Thor: launcher page, Play, screens, controller and touch buttons, B / Exit, its save
  written on leaving (the user's test save backed up and put back). Audio stream starts (not listened
  to remotely). Not tested: Boko sent from FF8's own menu and back; a 2013-only install via Steam download.

## 2026-12-08 FF7Recomp parity (2.0.22-2.0.27) in 0.4.17
- Launcher (FF7 #117-#120): Settings > Display > Launcher rotation (portrait: the menu as a row
  across the top, scrolling sideways); Settings > Start > Quick Launch (only when the app is opened
  from the home screen, once per app process); Mods > Home shortcut... per profile
  (requestPinShortcut, "play_profile" extra: switch profile, then Play); Storage.probe (4 MB write,
  read back, delete) before a storage move, and a "Write test" line in problem reports.
- Catch-up frame skip at 1x (FF7 #123/#124): FFNx's ff8_limit_fps banks lost time while catch-up is
  on (at most 3 periods; a stall of 8+ paces from now), reports its rate and what it still owes
  (ffnx_catch_up_bank / _owed, tools/ffnx_edit_ff8.py); boosters.cpp skips the next draw after two
  frames owing over a period, at most 3 in a row, and pauses 30 s when skipping does not win.
  The music fade timer (time_volume_change_related) keeps the real frame time. Undrawn frames skip
  Renderer::draw's work and gl.cpp's vertex copies. Off under "As shipped" (no FFNx limiter), when
  sped up and in movies; never aims above the measured screen rate (GameActivity nativeDisplayHz).
  Settings > Performance > "Skip frames to keep normal speed" (boosters.txt catchup=on|off).
- Bottom-screen battle menu (FF7 2.0.22/2.0.24/2.0.25):
  - D-pad (ff8_bm_filter_pad): in Magic / Item / GF lists and a one-target choice it moves in the
    bottom screen's order (lists: only the entries shown, one or two to a row; targets: enemies, then
    the party, Up / Down; Left / Right stay the game's). Lists are steered by presses without the OK;
    targets are written into the target window's hand (+0xC); if the game puts it back, it falls
    back to steering by presses (logged "[bm] D-pad: the game put the hand back").
  - Commands keep their cells: the game's rows 2-4 always in the same places, an empty row a faint
    outline; Attack takes the fourth cell when the Limit is ready.
  - Targets: the side the hand started on when targeting opened ("tgt.side") gets the big rows.
- Thor test (Remastered, Esthar world map, Jelleye battles): fixed cells (Rinoa with Limit: Combine on
  top, Attack in the 4th cell; Zell: the 4th cell empty); Attack -> the enemy big, Hi-Potion / Potion ->
  the party big; Item list Down / Right follow the bottom screen; target Down writes the hand and the
  game uses it (Potion on Squall after Down from Zell: Squall 611 -> 811). First build counted empty
  enemy slots (the window's mask has them): now only slots the panels list (enemy_here). Catch-up: 4 of
  545 frames undrawn at a battle start, none otherwise. Quick Launch (MAIN intent -> GameActivity), the
  profile shortcut intent (cold and warm with NEW_TASK|CLEAR_TOP; a missing profile says so), report
  "Write test: OK". Not tested: the portrait launcher (needs the device turned), pinning a real shortcut,
  an SD-card move.

## 2026-12-08: 0.4.18 -- FF7Recomp 2.0.18/2.0.28/2.0.29 parity
- RetroArch shader presets (FF7 #114 Vulkan, #125 OpenGL ES): FF7's src/ffnx_port/slang.cpp as is
  (names keep the ff7_ prefix), bgfx patches 0008 (Vulkan) and 0009 (GL) = FF7's 0010/0011 (0008 with
  FF8's ff8_fg_ context), FFNx renderFrame edit in tools/ffnx_edit_ff8.py (applied by hand),
  librashader.so in the kit (not in the lift hash; tools/build_librashader.sh, built copy taken from
  FF7's build/librashader), SlangShaders.java + Settings > RetroArch shaders.
  Thor (Remastered): crt-geom on Vulkan and crt-royale on OpenGL ES draw, status "on"; chooser
  (2663 presets from FF7's downloaded pack, copied on the device) and parameter sliders open.
- Mods folder (FF7 #120): Storage.modsRoot/modsCustom/moveMods/exportEnv as FF7; the game gets
  FF7_MODS_DIR (profile.xml, hext_status.txt: ff8_boot.c, ff8_hext.cpp) and FF7_FILES_DIR
  (game/FFNx.toml in mods.cpp files_dir). Thor: Settings > Storage > Mods folder shows, and Choose
  asks for All files access; the move itself was NOT run (All files access is not granted to
  FF8Recomp on the Thor and was left so).
- HP at impact (FF7 2.0.29, user request): traced on the Thor (Esthar, Jelleye). The battle slots'
  HP (+0x18) drops when the damage is worked out: Jelleye on Rinoa 2.7 s before the "80", Zell's
  punch 1.65 s before its "230" (Squall's gunblade about at once). The game's own HP window keeps
  the HP it shows at u16 0x1D76946 + 0x6C per party member (copies at 0x1CFF172 + 0x1D0 per member)
  and changes it with the damage number (Rinoa: +2.67 s, number at +2.75 s). companion_ff8.cpp
  hp_as_shown: party = that value once it has matched the slot in this battle (else, or after 8 s
  of disagreement, the slot); enemies (no shown HP in FF8; no clean damage-number signal found in
  0x1800000-0x1E00000 by value or in 0x1D70000-0x1D80000 by byte flips) = drops held 1.8 s, rises at
  once; a KO'd enemy stays listed until its held HP reaches 0. Thor video: Squall 2101 -> 1697 and
  Rinoa 64 -> 264 change with the game's window (for an enemy spell ~0.75 s before its "404", as the
  game's own window does).

## 2026-12-08: 0.4.19 -- FF7Recomp 2.0.30 parity (Reddit)
- Bottom-screen battle commands in the game's own layout: FF8's command menu is one column of four
  rows (Up / Down; 0x1D76843 the row) and holding Right on Attack shows the Limit. CompanionView
  drawCommands drew Attack (or the Limit) across the top and rows 2-4 two to a row, so the D-pad
  moved the highlight across the buttons in a different order. Now: Attack on the first row with the
  Limit to its right when ready, rows 2-4 one to a row below, empty places kept. Taps unchanged
  (BM_CMD row / BM_LIMIT; battle_menu_ff8.cpp steers by Up / Down and holds Right for the Limit).
- Settings > Screen > Battle menu "Always the full view" (battle_menu_full, TestControl key too):
  battles start with More already pressed (bmMore = bmFull outside battles).
- Thor (Remastered, Centra, Jelleye): the commands draw as one column (Rinoa: Attack, GF, Magic,
  Item); D-pad Down three times moved the gold outline GF -> Magic -> Item, row by row. With
  battle_menu_full on, the battle opened in the full view (header, tabs, enemy, party, deck, Close).
  Not tested: the Limit button beside Attack (no Limit was ready).

## 2026-12-31: 0.4.39 -- the Ultimecia fight closed the game on the Remastered (#43)

- Report (Retroid Pocket Duo, Remastered, no mods on): FAULT at 0x20000 in 0x8DCC00 (a memory clear) <- 0x797A20 <- 0x7979E0 <-
  0x797840, twice, in the first fight with Ultimecia. That is battle effect 82 (0x7976C0 in the table at 0xC81774).
- Cause: FFNx moves the Remastered's battle effects to a bigger buffer (patch_ff8_remastered_battle_effect_layout). For effect 82
  it writes the dword at 0x797774, which is not an operand: its last byte turns "mov eax, [0x25C9F70]" at 0x797777 into "mov eax,
  imm32". run_lift.py took every patch_code_dword for a live operand, and the run-time check (verify_code_writes) trusts
  that list, so the load stayed: 0 from the empty buffer + 0x10000 + 0x10000 = 0x20000.
- Fix (run_lift.py manifest_patches): a dword write is a live value only where it is exactly an instruction's imm32 or disp32; else
  the bytes it changes are lifted as a patched-code variant. Of 251 dword sites in the Remastered's manifest, 4 are not
  operands: 0x797774; 0x6626FC and 0x663827 ("mov word [esi+4], 0x8000" stored 0); 0x40F583 (inside a variant already).
- The lift version changes: devices build the game again (several minutes), not only the link. The 2013 edition does not have these
  effect patches (its C changes only in 0x40F579's byte check), but it is built again too.
- Effect 82 is the angel that takes a knocked-out member away ("Absorbed into time...") before a replacement joins: an unnamed
  enemy attack only (kernel.bin enemy attack 336). So the crash came whenever someone had stayed down for a while.
- Thor (Remastered, a save at the Master Room): 0.4.38 crashed there at the same address as the report; 0.4.39 played the fight on,
  Irvine -> Selphie -> Quistis, both absorbed, to the end of her first form. Not played: the later forms, the 2013 edition, and
  whatever 0x6626FC / 0x663827 draw.
- Testing trick: a hext mod that points other entries of 0xC81774 (code) and 0xC81DB8 (textures) at an effect (index = kernel id - 1)
  plays it from any spell; Curaga showed the angel. files/steam/dry-run kept the save's achievement off Steam.

## 2026-12-30: 0.4.38 -- FF7Recomp 2.0.80 parity: auto escape, the guide app, the updater's window, the ARM64 message

- Auto escape (FF7 #166): companion command 8 flips battle_menu_ff8.cpp's g_auto_escape ("esc" in the snapshot, off at each
  start). While on, ff7_platform_pad_state holds both triggers (L2 + R2) in a battle the party may run from. The game: 0x4A85CC
  sets 0x1D74E98 while its pad has [pad + 0x10] & 3 (L2 + R2) and counts the frames in 0x1D6D638; 0x486130 refuses (0x1D27B0D = 1)
  while bit 0 of the battle's flags 0x1CFF6E2 is set. That bit is the encounter's (scene.out byte 1, OR'd at 0x47D554: 135
  of 1024 encounters have it, the bosses and scripted ones) or a battle script's (0x48992F sets, 0x48993B clears). Run:
  0x486313 sets 0x1CFF6E7 = 2. The DS view's More page (right column, now eight rows of 112) and the panels' button row
  (Escape, before Leave; with eight buttons Battle FPS reads "15 FPS") have it; FF8 has no hotkeys page.
- Guide app (FF7 #168): GuideApp.java and GuideInstaller.java as FF7Recomp's (Game Twin com.twinlore.app or Pixel Guide; the
  download checked against GitHub's SHA-256); Settings > Screen > Guide app ("guide_app", read by CompanionView from the prefs).
- Updater (FF9's find, FF7 2.0.80): Android's install window starts with CLEAR_TASK.
- A build on an Android that can't run ARM64 programs (FF7 #169): GameBuild.NOT_ARM's plain message.
- Not ported: full EXP for the bench (FF7 #171). FF8 gives members outside the party no EXP at all and scales enemies by
  level, so it would be a change to the game's balance, not a fix.
- Thor (Remastered, save30 on the Great Plains of Esthar): Auto escape from the DS view's More page ("[boosters] auto escape
  on"), a battle with two Mesmerize, nothing pressed: the party turned and ran, 0 EXP with both enemies up. The panels' row
  with Escape lit. Not seen: a boss with it on (no save before one), the guide app choice, the updater and the ARM64 message.

## 2026-12-28: 0.4.37 -- a mod's own code in the moved memory and the header page (#41); enemy HP over the game (#40)

- PSX Triad HD Restoration on: the 2013 game closed about 4 s after Play. Second zip (made right after the crash): native
  backtrace common_create_window -> the game's enter_main 0x470310 -> ff7_interp_run. The mod's hext patches 0x470313; the
  log stops in the middle of the crash report.
- Cause: from 0x01F9DC40 up the game's memory lives higher (ff8_tail.c). ff8_hext.cpp writes a patch's bytes there, but
  added code keeps the program's addresses: the interpreter followed its jump to the old, unmapped place. The report then
  read the bytes at that address and faulted again, so the process died by signal 11 with no FAULT line.
- Fix (x86_interp.c, INTERP_MOVED_TAIL, FF8's core only, not Chocobo World's): eip and return addresses keep the program's
  addresses, every access goes to where the memory is, and an address constant in added code (outside .text) is moved as it
  is read, so translated code gets the right pointer. The crash report has the kernel copy the code bytes.
- Symbolizing a stripped backtrace: link the APK's kit without the game (link.args minus @GUEST@, --unresolved-symbols=
  ignore-all) and align on on_fault's return address; the runtime's functions line up.
- Tested: tools/tail_code_test.sh (emulator, x86_64 and arm64; the old interpreter fails it the way the report does), and
  2999 runs of real code against the lift, none different. The mod itself was not run (no copy here).
- Not covered: translated code calling a pointer to added code up there (a table patched to point at it).
- Thor (2026-12-30, the mod itself, 1.7 from the Tsunamods catalog, 2013 edition): the title screen came up (the old crash
  point), then the first field load crashed: FAULT in 0x462AD0, eip 0x400740 reading zeros. The mod also writes 34 bytes into
  the exe's header page (0x4611B3 jumps to 0x400740), and ff8_hext.cpp skipped header writes (FF7Recomp #134's rule, where
  that page is unmapped). FF8's page is mapped (ff8_tail.c reserves from 0x400000), so the writes now land and the code
  runs in the interpreter. After that: Balamb Garden's hall loaded and walked about, 18 hext files applied, no fault. Not
  played: a card match with the mod.
- #40 Enemy HP over the game (Settings > Screen, `hp_over_game`, off): BattleHud's enemy part, each name with its HP and
  bar, drawn whenever the second screen's battle menu isn't (BattleHud(ctx, enemiesAlways)); no party part, as the game's
  own list is on screen. Thor: battle menu off, two Mesmerize with their HP top left, the game's party list as before.

## 2026-12-29: 0.4.36 -- the Steam sign-in goes on when Steam closes the connection (FF7Recomp 2.0.76, its #170)

- Steam closes a connection that has not logged on after about 60 s. JavaSteam's pollingWaitForResult then ends with a
  CancellationException, which looked like the player cancelling: the QR window closed without a word. Seen in 0.4.35 on
  the emulator: dropped 60.6 s after connecting, the window gone.
- SteamLink.java: awaitApproval polls itself, reconnects (Session.reconnect, the same SteamClient) and goes on with the same
  sign-in for up to 15 minutes; a QR code Steam has forgotten (Expired / FileNotFound) is replaced by a new one in the window.
- FF7's reconnect could fail for good (the sixth one in a run here: all 8 tries gone in 20 ms). JavaSteam can report one lost
  connection twice, the second time when the next poll is sent. That report ended the new attempt; connecting again
  cancelled it, whose report ended the next one, and so on. Session.settle closes the connection and waits for a quiet second
  before every attempt. A report injected just after an attempt began: before 0 of 4 reconnects, now 4 of 4 (second try).
- Tested: the emulator with real Steam, the window left open for 11 minutes (8 drops, 8 reconnects, the code still shown);
  approval, a drop before the approval, a connection that keeps dropping and Cancel against a local stand-in for Steam.
  Not seen: Steam expiring a code (it did not in those 11 minutes), so the new code in the window; and a real account
  approving one. FF8 has no password sign-in (FF7 2.0.73).
- Only Java changed: the kit is 0.4.35's, so devices do not build anything again.

## 2026-12-20: 0.4.33 -- the Boost counter is back (#39); Draw by touch, the command window and a GF's box (#38)
- #39: with the bottom-screen battle menu leaving the game's windows off the top screen, a GF's Boost counter (the
  hand, its X and the number, x 496-574, y 372-420) was left off too: it lies in the HP list's place. While Select
  is held the game draws none of its windows (from the frame after the press), so what it draws there then is the
  counter and nothing is left off (companion_render.cpp g_select_frames; held buttons: [0x1D6D490] + 0x10, 0x0100 =
  Select). Same in both modes (a menu open on the bottom screen, or only the HP list hidden).
- #38, Draw by touch took the first spell and Stock by itself, and the command window came back on the top screen:
  both from guessing "a target is being chosen" by the game's hand. The hand is not drawn while some actions play
  and can sit low, over the windows; and after the choice the target window still names the enemy while Draw's
  spells come up (states 0xB, 0xC), so the steering's OK went on. A command's own routine runs in window slot 2
  (0x4B9AD0 registers it; 0x1D76650 = the routine) with its state at 0x1D768D0: Draw 0x4ADDB0 (3 choosing the enemy,
  0xE the spell, 0x17 Stock or Cast, 0x1C Cast's target), Attack 0x4C7090 (1 choosing). battle_menu_ff8.cpp
  choosing_target(). The numbers are per routine: Attack's 1 is not Draw's 1, so always look at the routine first.
- #38, a GF being called: its box (x 244-508, y 358 + 30 * row, sliding in from 268) was cut in half by the HP
  list's rule (x >= 340). Its row's record says it is up (0x1D76928 + 0x6C * row: +0x3C the slide, +4 the GF's
  savemap entry, +0x30 max HP, +0x32 HP, +0x40 / +0x42 time all / left). All of it is left off now, and the top
  screen's BattleHud shows the GF's name, HP and time left (blue) in its caller's row (snapshot party "gfc").
- env.txt FF8_BM_TRACE=1: ff8.log gets the menu's memory and the flat quads in the windows' band, on change.
- Thor (Remastered, DS view, slot1 save30): Boost counter seen with Ifrit's and Quezacotl's summons (before: none;
  control with the setting off: shown); Draw by touch during Ifrit's animation and during attacks went target ->
  spell -> Stock one tap each; Attack by touch, and Back from it; all three party members calling GFs with no menu
  open: 8 frames a second of the video, no box. Not tested: 2013 (the same exe), Cast's target by touch after the fix.

## 2026-12-20: 0.4.32 -- the command window no longer flashes on the top screen (#38)
- With the bottom-screen battle menu on (Panels or DS view) and its "leave the game's windows off the top screen",
  each turn's command window showed on the top screen for a moment. The top screen dropped the game's windows only
  once CompanionView had drawn the menu from a snapshot and called nativeBattleMenuShown; until then only the
  status list (x >= 340) was dropped, so the command window's first frames got through.
- companion_render.cpp ffnx_companion_frame_begin: while the status list is being hidden (CompanionView said so in
  the last 500 ms), ff8_bm_covers() (battle_menu_ff8.cpp) decides per frame: the menu open and in a view the bottom
  screen draws (cmd, tgt, magic/item/gf, draw, stock: bm_view, shared with ff8_bm_json) or opening (state 1-6)
  means all the windows go at once. The opening states seen on the Thor: 2, 4, 5 (a frame each, k_open counting
  0x99, 0xcb, 0x2f), then 7; the command window is drawn from state 4.
- Thor (Remastered, DS view, slot1 save30 Esthar): with a debug count of window draws left of 340 that reached
  the top screen while the menu was open: first build (state 7 only) 5-7 a frame for the 3 opening frames; final
  rule 0 over three turns (Edea, Zell). Top screen clean at the turn, commands on the bottom.

## 2026-12-21: 0.4.35 -- the Guide button can be left off; Leave the game from the second screen (FF9Recomp #123, FF7Recomp 2.0.69 parity)

- Settings > Screen > Guide button (`guide_button`, on by default; FF7/FF9 use the same key). Off: the DS view's
  footers lose Guide (More takes its place; in battle Back and More), More's Guide row is left empty; the
  panels' header book is an empty box at the edge (Time and Gil move up to it), and the compact battle strip has no book.
- Leave the game: the DS view's More page splits its bottom bar into Leave the game and Close; the panels
  get a last bottom-row button, Leave (0.7 wide so "Battles 15 FPS" still fits). FF8's panels have no Extras
  tab (drawExtras is FF7's, never reached), so the bottom row is its place. Both run GameActivity.askQuit.
- Quit on the launcher's Play page: already there since 0.4.27.
- Thor (Remastered, save01 and save30): DS view home, More and battle with the guide off; Leave asks,
  Keep playing goes back to the game, Leave closes it and the launcher returns; panels' header and bottom row.
  Not seen: the panels' compact battle strip with the guide off.

## 2026-12-21: 0.4.34 -- FF7Recomp 2.0.64-2.0.67 parity: a press the battle menu forgot; the story on the area map; places on the world map
- battle_menu_ff8.cpp had FF7's bug: ff8_bm_tap replaced the goal in mid-press, and several ends of a goal returned without
  letting go, so the D-pad / OK stayed held for the session. let_go() on a new goal and whenever the goal is over; the pad
  (ff8_android_main.cpp) drops any press of the app's held over 1.5 s (the test PAD broadcast too: hold for at most 1.5 s).
- Checked, nothing to do: the battle camera after a battle state in a fresh session (FF8's camera is the game's own memory;
  FFNx's effect camera is already in "ffnx-hook-vars"); the DS view's hand (whole, both editions) and command words (one
  column, as FF8's own menu); Limits not learned (FF8 has one Limit command; its lists are the game's own windows).
- The story on the area map (live kind 13, "Story"): a line walked over whose script (and what it asks others to run)
  writes the story variable, field var 256 (u16), with a value other than now (fieldfinds_ff8.cpp STORY; the walk uses
  the save's real variables, so it shows only while the scene would play). 299 fields write var 256, 66 from a line.
  Yellow diamond with "!" on both maps.
- Places on the world map (WorldPlaces8, both views, flat and the globe via DsGlobe.where, FF7's name placement):
  wmsetXX.obj section 9 = 64 x {s32 z, s16 height, s16 facing, s32 x} after a u32, indexed as WORLDMAPJUMP (0x10D)'s first
  value; the fields that leave by an index (offline scan) name it, via their own SETPLACE in the game's language, cut at
  "- ". Axes checked by plotting on the world picture (x and z the other way round put Balamb in the sea). Left out:
  index 13 (fhparar1, but in Galbadia's south-west), Ragnarok / vehicles / Garden-in-motion entries, 64+ (outside the table).

- World map, FF7Recomp 2.0.67: names only where this save has been (WorldPlaces8.been: the story past the first value only
  that place's fields set, from the same offline scan; or the place entered while the app looked on, prefs "been8.<key>" =
  the play time then, a save with less time hasn't been there); a yellow ring on where the story goes next (WorldPlaces8.next:
  the next stretch of story values set in a place's fields), an arrow at the close-up's edge when off it. Places with no
  value of their own (Esthar City, Edea's House, the chocobo forests, ...) are named once entered with the app on.
- Thor (0.4.34): bghall_1 (save01) and bgmd3_1 (save10): 0 story scenes, right (their story lines are off: bghall_1's only
  at story 140). Not seen on the device: a story marker. Save30 (Great Plains of Esthar): 31 places; globe, whole world and
  the panels' close-up named as visited, the ring / edge arrow on Esthar City. The battle menu's let_go not exercised.
## 2026-12-20: 0.4.31 -- levels on the area map (FF7Recomp 2.0.62 parity)
- fieldmap_ff8.cpp: a level = a piece of the walkmesh (.id: flood-fill through the neighbours, 0xFFFF none), with
  its z range; up is +z (LADDERUP2 ends higher, LADDERDOWN2 lower). Geometry gains "lv" (each shape's level) and
  "levels"; kind 12 in "s" = a ladder's end (second value 1 up from there, 2 down). The live map gains "lv" (the
  player's current_triangle_id) and "plv" (each point's level; FF8's live kind 12 in "pts" is still "answers").
- Ladders (the wiki's numbers, checked on the 2013 field files with an offline reader): 0x25 LADDERUP / 0x26
  LADDERDOWN push x, y, z, triangle (where the climb ends); 0x27 LADDERUP2 / 0x28 LADDERDOWN2 push x, y, z three
  times (start, a point on the way, end). Ends on the same level are not marked. 40 fields have ladders
  (bgmd*, ddtower1, glgate*, crtower*, fhroof1...); most tops are 2-triangle landings (glgateb1: floor z 58..71,
  landing z 606).
- Points: saves from SETLINE's z, draw points SET3's z, finds the entity's triangle or the line's z.
- Views: levels whose heights overlap (120 to spare) are one group (bgroom_1's 14 pieces at z 0..112 are one).
  Panels and DS view: the player's group as before, the others faint under it; ladder ends only on yours; an exit
  on another level fainter, with a yellow arrowhead up or down; points on another level faint (people hidden).
  FF8's DS view has no furniture fill, so FF7's per-group mask lesson has nothing to change here.
- Thor, slot1 save09 (glgateb1): "75 triangles on 2 levels ... 2 ladder ends"; both views show the ladder at the
  corridor's end with its up arrow (the landing lies right above it). The climb itself was not tried (walking there
  by injected pad presses did not get there).
- The launcher's tabs: "L1" before them and "R1" after, centred (the user: they looked misplaced trailing the tabs).
- Test saves by field (savemap +0xEC0 module, +0xEC2 field id, decompressed): slot1 save09 glgateb1, save10
  bgmd3_1, save01 bghall_1, save12 dohtl_1.

## 2026-12-20: 0.4.30 -- the LOS guard (from FF7Recomp 2.0.61, FF7Recomp PR #157)
- On some boots ART's free-list large object space (LOS) spans ~[0x10000, 0x30010000) and ff8_en.exe is MAP_FIXED
  at 0x400000 inside it, unknown to ART: past ~3.9 MB of live large arrays (12 KB+; the DS view's HD sheets are
  4 MB each) Java arrays land in the exe's .data and the two overwrite each other (random game crashes, arrays of
  length 0, Scudo "corrupted chunk header"). FF7Recomp docs/LOS_GUARD.md has the analysis.
- LosGuard.java, first thing in GameActivity / CompanionHostActivity.onCreate: one byte[] held for the process,
  from the LOS's top past the exe. FF8's exe spans 0x23A0000 (ff8.log "[pe]"), so 40 MiB (FF7: 16). Status in
  files/losguard.txt (in Report a problem). env.txt: FF7_LOS_GUARD=0 off, FF7_TEST_LOS_FILL_MB=N, FF7_TEST_LOS_AT_BOTTOM=1.
- Thor, LOS elsewhere on that boot (0x75eac000-...), so with FF7_TEST_LOS_AT_BOTTOM=1 and 48 MB of fill:
  guard on 0 of 192 arrays inside the exe's range, off 141 of 192. Without the test switch: "not needed".

## 2026-12-20: 0.4.29 -- rumble (GitHub #36), GF portraits framed on their faces
- FF8 had no rumble: FFNx's src/ff8/vibration.cpp is in FF8_LATER (it also reworks the Config and pause menus with
  pointers into FFNx's memory), and the app's rumble.cpp watches FF7's memory. src/ffnx_port/vibration_ff8.cpp is
  that file's core, the same hooks: get_vibration_capability (on while Settings > Controller > Rumble is Light or
  Strong), vibration_apply (the two motors -> ff7_platform_rumble, 120 ms pieces refreshed every 80 ms, stopped when
  the game stops), vibration_clear_intensity (nothing), set_vibration (FFNx's battle / field / world patterns,
  copied into guest memory; the world map's own others off, as FFNx). vibrate_option_enabled = 255 while on.
  FFNx reads the patterns from <game>/vibrate/ff8/<name>.toml: vibration_init copies the launcher's
  FFNx.vibrate.ff8.*.toml there (a file already there stays).
- FF8 reads boosters.txt in ff8_read_defaults, not read_defaults: "rumble" had to be added there, and
  ff8_boosters_frame calls ff8_rumble_frame (ff7_rumble_frame returns at once in FF8).
- The game's vibration tick (0x4A2A90, from 0x4A92D6) calls vibration_apply every frame; plain battles start no
  pattern, summons and scripted scenes do (set_vibration's callers 0x5923CA, 0x596CC5 ...). Test: adb shell touch
  files/rumble-test plays the main pattern's set 1 (the Config menu's buzz) through set_vibration. On the Thor:
  motors 224 / 0, "Previous vibrations for usage MEDIA" amplitude 0.957, ~140 ms.
- DS view, battle GF window: the portraits showed the top of the 64 x 96 art, so faces sat at the edges or were cut.
  DsArt.gf frames a 50-wide part on the GF's face (GF_FACE, measured on the art) when the box is wider than 2 : 3;
  the portrait and name block is centred in its window.
- Test saves on the Thor unlock Steam achievements: clean files/steam/pending.txt after each test (a dry-run file
  there keeps them from being sent).

## 2026-12-19: 0.4.28 -- the launcher redesigned (the user's request, for FF7, FF8 and FF9)
- Seven entries: Play, Mods, Saves, Settings, Controls, Game, Help. What were entries are tabs, L1 / R1: Mods (Installed,
  Get mods, Downloads), Saves (Save states, Steam Cloud), Controls (Shortcuts, Buttons, On-screen pad), Game (Files,
  Chocobo World, Achievements). Quit is on Help. B goes back to the menu first; Right from the menu enters the page.
- The window at the top is FF8's HELP line: helpOf (a WeakHashMap) gives each row its explanation; a global focus
  listener shows it, else the launcher's state as before (statusText).
- Settings: seven groups (GROUPS), search over everything. The rows are made from the old Settings page, kept as
  classicSettings(): classicSections() cuts it by heading (boxes with headings of their own are opened up),
  compactInto() turns a label + RadioGroup into one row whose choice window presses the RadioButton itself
  (performClick, so every listener runs as before), a CheckBox into an On / Off row, the DIM explanations into HELP.
  The RadioGroups and CheckBoxes stay in the page, hidden.
- Controls > Shortcuts lists every combination; Save / Load state and the panels button can be changed there.
- The grey look of FF8's menu (BG, WIN_*, BTN_*, HOT_*, borders).
- Tested on an emulator (no game): every page, a choice changing the frame rate, search, the tabs, Back, Right
  into a page, the Play page. Not on the Thor (not connected for days); the game's start is unchanged code.

## 2026-12-16: 0.4.27 -- the DS view below the game on one screen too (FF7Recomp 2.0.55, its #145)
- Settings > Screen > "DS view on one screen too" (`ds_view_below`, off by default): Portrait, Split, and Side by side held
  upright. CompanionView.setDsBelow() lets dsOn() ignore narrow() (a tall area without the on-screen pad); with onHide
  (beside the game or over it) the panels stay.
- Split and Side by side on a device held upright: GameActivity opens in the manifest's landscape and turns after; the game
  could start before that and kept the landscape layout, without the panels. surfaceChanged now waits up to 1 s while the
  window is wide, as Portrait already did.
- Tested on an emulator (android-34, 1080x2400, 2013 art) with the release APK, recorded states and a stub
  libff8-2013.so: the game itself did not run. -gpu host: swiftshader_indirect crashes the emulator. Not run on the Thor.

## 2026-12-17: 0.4.26 -- builds on devices that refuse taskset (FF7Recomp #146), D-pad styles (FF7Recomp #147)
- FF7 2.0.56's two changes, Java only (the kit of 0.4.25 stays). The build started every process behind
  `taskset MASK nice -n 10`; a device that refuses sched_setaffinity stopped it at its first process ("Operation not
  permitted"). GameBuild.allowed() tries each with /system/bin/true first and leaves out what is refused; refused
  later anyway: the build starts over without both.
- Emulator (android-34 google_apis, -writable-system, 2013 program): taskset replaced by a script that prints the error,
  cpu3's cpuinfo_max_freq bind-mounted higher (else no mask is chosen). 0.4.25 stops at "retn" and "lift 0"; 0.4.26
  installed over it leaves taskset out and goes on; refused only after the test: starts over without; the real
  taskset: used as before. Each run was watched until the lift and the first compile worked, not to a finished game.
- touch_dpad: 0 ring, 1 cross, 2 four buttons (Settings > On-screen controls, and Size and layout). Only the
  drawing differs. Looked at in GameActivity with a stub libff8-2013.so, a diagonal pressed. Not run on the Thor.

## 2026-12-16: 0.4.25 -- the DS view; HP bars against the real largest HP
- **DS view** (DsView.java, DsArt.java, DsGlobe.java; Settings > Screen > Second screen style, `ds_view`,
  off by default; FF7Recomp 2.0.50 has its own). FF8's design: the party as a Triple Triad hand, the area on
  the card table, the globe, battles between two cards. 1240 x 1080 units on a Canvas; it replaces
  drawPanels / onTouchEvent in CompanionView (dsOn()) only on a second screen of its own. The overlap rule:
  nothing large on both screens, so the hand goes away while the game's own menu is open.
- Art: 2013 menu.fs (sysfld00/01 letters, iconfl00-03 with palettes 2 light / 5 red / 6 yellow / 9 elements,
  gf_big00/01, mc00-09 11 cards a sheet + the back as the 12th, magita = leather), Remastered main.zzz
  (textures\\hires\\*, the same layout x4; textures\\cards\\cards_0-13, 8 cards a sheet, 190 of 192; back_0 =
  the cloth; text_0 = coloured elements). Letters: 24 x 24 cells, 21 a row, in the order of FF8's text codes
  from 0x20; advances are measured from the pixels.
- **Cards are 0.78 as wide as tall** (DsArt.CARD_ASPECT): their square pictures are drawn on the 384 x 224
  plane of a 4:3 screen. Checked by laying 4 card faces on the menu portraits: 0.765-0.784.
- GF ids on the sheets: gf_big00 0-3 / 8-11, gf_big01 4-7 / 12-15.
- **Largest HP**: the savemap's max_hp lacks junctions (a full bar for Rinoa with 531 of 1969, since the first
  panels). The game's 0x495EF0 fills the party's records (0x1CFF000 + 0x1D0 * slot: +0x174 max HP,
  +0x1BB Str Vit Mag Spr Spd Luck Eva Hit); its menus and field scripts call it all the time. The snapshot
  calls it outside battles when the party's part of the savemap has changed, and sends "st".
- Feed: party "gfid" and "st", enemies "card" (its Triple Triad card, by name) and "draws" (the data file's info
  section behind the name pointer: +0xF4/+0xF5 the levels of the middle and high lists, +0x104 3 lists of
  4 x {id, 0}; ids from 64 are GFs, left out once you have them), cards and gfs with their ids.
- Tried first on an emulator: a test app with the same DsView/DsArt/DsGlobe and made-up states draws every page
  of both editions (not in the repository).
- "Can be missed here" stays on the main page (the user): a line with the menu's NOTICE label under the place's
  name; it unfolds by itself for 12 s in a new stretch (the panels' own "miss_seen"), a touch toggles it.
- Eva is shown as the game's page does: the record's value * 100 / 255 (6 -> 2%); Hit as it is.
- Thor (Remastered): world map, two Dollet fields and the change between them, the game's menu open, two battles
  (2 Jelleyes, 3 Fastitocalons): commands, targets by card, GF by one touch (Shiva), Draw (the game's list was
  the one shown: Blizzaga, Scan, Water), KO, red cards, the panels' bars. Zell's nine stats equal the game's page.
  Not tested on a device: the 2013 edition, a Limit, Magic / Item lists in the new look, more than 3 enemies, a
  card game. No review by fresh eyes yet.

## 2026-12-16: 0.4.24 -- finds, card players and who answers on the area map (FF9Recomp 1.0.49 parity)
- src/ffnx_port/fieldfinds_ff8.cpp: each entity's talk script (a line's scripts 2 to 7) is walked through with the save's
  real variables, following both ways where the answer is not known (PSHI_L, variables from 1024 on). Reaching ADDITEM,
  GETCARD, ADDMAGIC or a positive ADDGIL = a find; CARDGAME = a card player; MES, ASK, MENUSHOP = answers. A path ends at
  BATTLE. A line's REQs are not followed (story scenes); an other entity's are, three deep.
- The runtime: scripts are in memory, u16 positions by label at [0x1D9D0E4], words at [0x1D9CF50]; an entity's first label
  is +0x178 (that is how the runtime array, compacted after UNUSE, maps to the .jsm). Others: +0x24B talk off (HIDE sets it
  too), +0x255 SETPC. Lines: 0x1A0 bytes, count 0x1D9D0E0, array [0x1D9CF90], ends +0x188, on +0x194. Variable n is at
  0x1CFE9B8 + n. All addresses are read from field_scripts_init and PSHM_B after checking the opcodes.
- Draw points: two bits each from variable 0x74 on, id - 1; 2 and 3 are empty (drawn hollow).
- The opcode table (0xB8DE94) is preceded by CAL's 18 functions. CAL: 0 add 1 sub 2 mul 3 div 4 mod 5 neg 6 == 7 > 8 >=
  9 < 10 <= 11 != 12 and 13 or 14 xor 15 not 16 >> 17 <<.
- The field id changes before the new scripts are in: nothing is marked until the label table differs (3 s at most).
- PC check over all 896 fields of the 2013 edition, same logic in Python: 53 gifts with every flag 0, about 200 card players.
- Thor (Remastered): edview1 (2 people, empty draw point), edlabo1 (the dot on the Weapons Monthly; gone when taken),
  dohtl_1 and doopen1a (card players; right at once after the room change). 6 to 61 us, twice a second.
- Not tried on a device: the 2013 edition; line finds.
- Settings > Screen > Dim the panels in cutscenes (pref panel_dim, FF7Recomp 2.0.48 #141). The option shows; a cutscene
  with it off was not played.
- Test picks unlock achievements: force-stop, then delete achievements/ra-pending.txt before the launcher opens.
- build_device_kit.sh fails with MSYS_NO_PATHCONV=1 exported; the Gradle build then packs the old kit without a word.

## 2026-12-14: 0.4.23 -- the world map on the bottom screen (#34)
- WorldMap8.java draws FF8's world once from the player's own world\dat\wmx.obj and texl.obj (2013:
  Data/lang-en/world.fs/.fi/.fl, texl LZS, wmx stored; Remastered: data\world.* in main.zzz, both
  stored) into files/worldmap8-1.png (2048 x 1536, 64 px a segment).
  - wmx.obj: 835 segments of 0x9000 bytes, the first 768 the world as 32 x 24 (the rest are the
    story's alternatives, unused here). A segment: u32 group, 16 u32 block offsets; 4 x 4 blocks
    of 2048 units: u8 polygons, u8 vertices, u8 normals, pad; polygons of 16 bytes (vertex x3,
    normal x3, u/v x3, texture, ground type, 2 flags); vertices s16 x, y (height), z, pad. z grows
    north inside a block (the picture uses -z).
  - The texture byte: high nibble = which TIM of texl.obj (0x12800 bytes each: 256 x 256, 8 bit,
    16 CLUTs), low nibble = its CLUT and 64 x 64 tile (the UVs are absolute in the TIM). Each
    pixel takes its texel. Ground type 34 is the open sea (animated water from wmset at run time),
    tinted blue by the texel's brightness.
- src/ffnx_port/worldmap_ff8.cpp: the party's live position. Found on the Thor (Remastered, Slot 1
  block 30, Centra): memory dumps standing and after three walks; the save's char_pos (-26326,
  61257) matched a 16-entry trail ring at 0x6B1C3148 {x, height, z, angle}; the code writing that
  ring (0x54DAD0, read out of the decrypted exe in the dump with capstone) takes it from
  x [0x6B1BEE80], z [0x6B1BEE84] (ring stores -z), height [0x6B1BEE88], angle u16 [0x6B1BFE52],
  or in a vehicle ([0x6B1C5C48] != 0) entity [0xC76644] of the table at 0x6B1C26C0 (0x28 bytes,
  x, height, -z, angle at +0x16). These are absolute data addresses in the game code (the
  0x6Bxxxxxx block is static, not heap). The port reads them out of 0x54DAD0's instructions after
  checking the opcodes, so another build logs "not known" and sends nothing.
  - World units: x -131072..131072 east, z -98304..98304 south (32 x 24 segments of 8192), the
    angle 4096 a turn, 0 north, clockwise (checked: a walk to the south-east read 1536). The
    snapshot gets "wmap":{"p":[x + 131072, z + 98304, deg]}.
- CompanionView: the Map tab (and Auto on the world map) draws it: a close-up 7 segments across
  that follows the party, or (tap) the whole world, remembered (prefs wm_whole). Marker, facing
  cone and pulse as on fields; the place name top right.
- Thor (Remastered): the map drew from main.zzz; the marker sat on the Centra coast where the top
  screen showed the party; walking moved it, and the cone pointed the way the map scrolled; a tap
  showed the whole world with the party in Centra. Not tested on the Thor: the 2013 edition (its
  world.fs was decoded on the PC: same picture) and vehicles (the code path is the game's own).

## 2026-12-14: 0.4.22 -- mod cache size limit, clear when the game closes (#34, FF7Recomp #75 parity)
- src/mods/mods.cpp: FF7Recomp's #75 code as is. <files>/modcache.txt "limit_mb=N" (launcher, at
  Play); the game counts the profile's cache folders at start (background thread) and each file
  it uses or unpacks; over the limit it deletes the files used longest ago down to 90%, never one
  used in the last minute or the last one used (checks under cl.lock, inside g.lock). Test hooks:
  FF7_MODCACHE_LIMIT_BYTES, FF7_MODCACHE_GUARD_S (env.txt works on the device). PC tests 127/127.
- Launcher: Settings > Mod cache > Size limit (No limit / 500 MB / 1 / 2 / 4 GB) and "Clear it when
  the game closes" (modcache_used flag set at Play; onResume clears once the game process is gone,
  retried every 2 s while it is still listed or Play was pressed < 15 s ago). TestControl keys
  modcache_limit_mb, modcache_clear_on_close.
- Thor (Remastered): "mod cache limit 500 MB" / "mod cache: 1 file(s)" in ff8.log; after STOP the
  launcher logged "mod cache cleared after the game (300 KB)". The Thor's mods unpack nothing while
  playing (SkipIntro is hext only), so eviction itself is covered by the PC tests.
- #34's other request, the world map on the bottom screen: WorldMap.java is FF7's (wm0.map) and
  never used by FF8; FF8 needs its own from wmx.obj plus the world module's party position. Done
  in 0.4.23.

## 2026-12-14: 0.4.21 -- live area map on the bottom screen (FF7/FF8/FF9 parity, from PSXRecomp)
- src/ffnx_port/fieldmap_ff8.cpp: when *current_field_id changes (the companion snapshot, game
  thread), a worker thread reads that field from the player's own field archive (2013:
  Data/lang-en/field.fs/.fi/.fl, nested per-field fs/fi/fl, LZS; Remastered: data\field.* in
  main.zzz, LZ4 with 12 header bytes, jsm/msd named _en.jsm etc.). mapdata.fs's maplist names the ids.
  - .id walkmesh: u32 n, n x 3 x {s16 x, y, z, pad}, n x 3 x s16 neighbours (0xFFFF = wall). x, y
    ground, z height. Floor = kind 0 triangles, outer edges = kind 9.
  - .inf (676 bytes): gateways at 100, 12 x 32 bytes: exit line {x,y,z} x 2, destination {x,y,z}, u16
    field id (0x7FFF unused). Kind 8, labelled with the destination's SETPLACE name (areames.dc1),
    only when it differs from this field's and once per name (all Balamb Garden fields are place 70).
  - .ca: axis vectors; map right = camera x on the ground, up = the perpendicular towards (vz - vy).
  - .jsm: entities in the order lines, doors, backgrounds, others. A word's opcode is word >> 24 when
    non-zero (24-bit signed parameter), else word & 0xFFFF. Arguments are evaluated on a small
    stack: PSHN_L (7) and CAL (1: 0 add, 1 sub, 2 mul, 3 div, 4 mod, 5 negate). Save points = line
    entities with SAVEENABLE 0x12F / MENUSAVE 0x12E, at their SETLINE (0x39) midpoint; draw points =
    other entities with DRAWPOINT 0x137, at their SET3 (0x1E) x, y. 2013 check over a third of the
    fields: 18/18 save lines and 40/40 draw points resolve.
  - The runtime field_state_others array is NOT in jsm order (6 entries in bghall_1, 31 jsm others).
    Its setpc is the character id of a party member's entity (254 none): the player is
    setpc == savemap party[0]. direction: 0 faces -y, 64 +x, 128 +y (Thor).
- Feed (shared table with FF7 2.0.43 / FF9): geometry {rev,id,name,s:[[kind,0,...]]} through
  CompanionView.nativeMap() when the snapshot's map.rev changes; live "map":{rev,id,p:[x,z,deg],
  pts:[[6 draw | 7 save,x,z]]}. Save points are also kind 7 shapes.
- CompanionView: FF8 tab "Map" (7th); Auto shows it on a field once a map is built. Floor as one
  path, walls, breathing exit lines + labels, draw/save markers, the player with trail and facing
  cone, place banner, legend.
- Thor (Remastered): bghall_1 (382 triangles, 6 exits), gnview1 Tomb of the Unknown King (146, 1 exit,
  1 save, 1 draw point); the marker follows walking up/left, the cone faces the way walked.
- Privacy (from FF7): librashader.so carried ~190 copies of the build machine's user folder (Rust
  panic locations) since 0.4.18. tools/build_librashader.sh remaps the paths now; the library is
  FF7's rebuilt v0.12.1 with the same features. APK + kit.zip rescanned: only the public repo URL.

## 2026-12-13: 0.4.20 -- FF7Recomp 2.0.31, 2.0.33-2.0.40 parity; #32 faster touch commands
- Android/data import (FF7 2.0.31): GameInstall.copiedIntoAppFolder() looks through files/ (and
  getExternalFilesDirs) for FF8_EN.exe + Data/lang-en (2013: the app folder is imported, importGame
  searches it) or FFVIII_EN.exe.dat + main.zzz + other.zzz (Remastered: that folder). Local import =
  file:// tree; children/copyDoc read files; placed() keeps a file already in place or renames it
  (same storage) instead of copying. Thor: with ff8_en.exe moved aside, Game files showed "Game files
  were found in FF8Recomp's own folder" + Use the copied game files (Remastered layout). The import
  itself was NOT run (it would have replaced the Thor's installed game).
- RetroAchievements (FF7 2.0.33-2.0.39): RetroAchievementsLink.java from FF7 2.0.39 (game 11270,
  title check "final fantasy viii", UA FF8Recomp/<ver>), Achievements page shown by RETRO_ACHIEVEMENTS
  (FF7's local set stays off). Unlocks are sent by the launcher once the game has closed (FF8 keeps
  the game process off the network). The set (155, signed in on the Thor) reads PS1 RAM:
  0x077378 = the savemap (the PC savemap_ff8 as is, 0x13A0 bytes: char exp +0x494 = 0x07780C, play
  time +0xCD0 = 0x078048), 0x05F14E = current field (maplist index; 130 bdifrit1, 129-134 the Fire
  Cavern), 0x082C08 = encounter (FFNx global_battle_encounter_id_1CFF6E0: 636 in a Jelleye battle),
  0x0704A8 = mode (0 field, 3 battle, 8 Triple Triad; world map/menu unknown -> 0xFF; 4 unknown, so
  the 4 achievements testing for it don't run: Mirrors.testsUnknownMode), 0x0 = zeros. 81 of 155 run.
  Not mirrored: 0xED154 (battle end 255 -> 30/60; 22 achievements), 0x1D30FC (Triple Triad), the
  0x78760 + 0x1D0 battle records (not the PC's layout), 0x5D9B2, 0x830B0.
  Load protection: FF8's title runs as a field with an empty savemap, then the save loads; the field id
  comes a few frames after the savemap. A save's play time jump (or entering play) holds every
  achievement for 30 frames, reset each frame but still read (so "d" is this game's value), and the
  menus/swirl pause it without a reset. Thor (test save, disc 2): "Garden Authority" (story 750 on
  field 257) unlocked on load three times while this was worked out (removed from ra-pending.txt each
  time, never sent); with the final code nothing unlocks on load.
- Sharpen (FF7 2.0.37): FFNx sharpen, FSHDRFlags.w = 4 * level, post shaders (tools/ffnx_edit_ff8.py,
  applied by hand); a shader mod's post shaders give way while Sharpen or the CRT filter is on (2.0.38,
  ff7_mods_keep_post_shaders). Thor: visibly sharper world map at 100%, Vulkan.
- Replayed cached sounds (FF7 2.0.37 #116): audio.cpp / vgmstream.cpp edits as FF7 (not reproduced).
- State load after a language change (FF7 #133): FF8 records the language in the state's settings
  (not for English, so older states still load) and refuses a state from another language.
- Hext (FF7 2.0.40 #134): writes to the PE header page skipped; push+ret returns in x86_interp.c.
- Not for FF8: 2.0.35 mod font (FF8's GameFont is FF7's and finds no font), #131 cache clear (FF8 has no
  mod-cache clearing), 2.0.38 timeKillEvent (only FFNx's FF7 sound code kills a game timer).
- #32 touch commands: a tapped command's row is written (0x1D76843) and checked next frame; presses
  are held 2 frames and released 2 (were 4 + 7: about 0.73 s each at the battle's 15 frames a second).
  Thor: Magic (4th row) tapped -> cursor there by 0.37 s, Magic list open by 0.56-0.74 s (was 3 presses
  + OK). A target written directly does not stay (the game puts the hand back), so targets still go
  by presses, now quicker (Zell from Jelleye: 5 steps).

