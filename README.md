# re2-recomp

Static recompilation of the 1998 PC Resident Evil 2 (GOG release) to native code, as an Android
app for the AYN Thor. A sibling of [re3-recomp](https://github.com/RetroWave64/re3-recomp): RE3
runs on RE2's engine, so most of it carries over.

This repository contains tools and runtime code only. It never contains game code or data:
everything generated from the user's own game files goes to `gen/`, `out/` and `build/`, which
git ignores. Not affiliated with or endorsed by Capcom. Resident Evil is a trademark of Capcom.
The code here is under the MIT license (LICENSE); it builds on
[pcrecomp](https://github.com/sp00nznet/pcrecomp) (MIT). The movies are decoded with FFmpeg's
Indeo 5 decoder (LGPL-2.1) and the game's text drawn with
[stb_truetype](https://github.com/nothings/stb) (MIT or public domain), both taken by the
build from their own folders (below); they are not in this repository. You need your own
copy of the game.

**Status: early.** See [docs/feasibility.md](docs/feasibility.md) for what the exes use, how
far it runs and what is left.

## What it is

- `LeonU.exe` and `ClaireU.exe` (Leon's and Claire's discs) each recompiled to native ARM64 code,
  running full screen on the Thor's top screen (stretched to 16:9; `RE2_ASPECT=4:3` or `zoom` in
  `re2.env` for the others).
- A start screen: Leon or Claire.
- Setup on the device from your own GOG folder.
- The movies, with their pictures (Intel Indeo 5).
- Saving at a typewriter and loading, with the save lists' text.
- Soft reset: hold Select + Start for 2 s.

Not yet: the bottom-screen tracker.

## Controls

The Thor's pad stands in for the keys the game is bound to (its own KEYCONFIG screen lists
them), laid out as on the PlayStation:

| Pad | Game |
| --- | --- |
| d-pad, left stick | move, turn |
| A | action, fire, pick in menus |
| B, X | dash, cancel |
| RB, R2, L2 | draw (aim) the weapon |
| Start | status screen |
| Y, LB | map |
| Back (Select) | skip a movie |
| right stick click | options |

`RE2_PADMAP` in `re2.env` changes it (see the top of `runtime/host/re2_pad.c`).

## Putting the game on the device

Copy these from your GOG Resident Evil 2 folder to the device, for example to `Download/RE2`:
`LeonU.exe`, `ClaireU.exe` and the `Common`, `Pl0`, `Pl1`, `Zmovie`, `Gallery` and `Saves`
folders (about 880 MB). Then open the app and choose that folder: it checks the exes are the
GOG builds this APK was made from and copies the game into its own folder. The copy in Download
can be deleted afterwards.

## Building the APK

Everything below runs on a Windows PC in Git Bash (Git for Windows). The APK holds the game's
code, recompiled from your exes, so it is for your own devices only.

1. Tools, in a `dev-tools` folder in your home folder (or set `DEV_TOOLS`; each can also be set on
   its own, see the top of `tools/build_android.sh`):
   - [pcrecomp](https://github.com/sp00nznet/pcrecomp) cloned as `pcrecomp` (tested at
     `c15bbe6`). The build never changes it: `tools/pcrecomp.sh` makes this project's own copy
     in `build/pcrecomp` with the fixes in `patches/` applied.
   - the Android SDK as `android-sdk`, with an NDK (tested: 29) and CMake (3.31)
   - [SDL2](https://github.com/libsdl-org/SDL/releases) 2.32.10 source as `SDL2/SDL2-2.32.10`
   - [pl_mpeg](https://github.com/phoboslab/pl_mpeg) as `pl_mpeg`
   - for the movies' pictures, these files of [FFmpeg](https://ffmpeg.org) n7.1's
     `libavcodec` (LGPL-2.1) in `ffmpeg-indeo5-n7.1`: `indeo5.c`, `ivi.c`, `ivi.h`,
     `indeo5data.h`, `ivi_dsp.c`, `ivi_dsp.h`, `vlc.c`, `vlc.h` and `get_bits.h`
     (or set `INDEO5`). Without them the build still works and the movies keep only
     their sound.
   - for the text the game draws itself (the save and load lists, some messages),
     [stb_truetype.h](https://github.com/nothings/stb) (tested: v1.28) in `stb` (or set
     `STB`). Without it that text is not drawn.
   - a JDK 17 and Gradle 9
   - Python 3; in this folder: `python -m venv .venv` then
     `.venv/Scripts/pip install capstone pefile`
2. Recompile the exes (about 100 s each):
   `.venv/Scripts/python.exe tools/lift.py "C:/Program Files/GOG Galaxy/Games/Resident Evil 2"`
   `.venv/Scripts/python.exe tools/lift.py --claire "C:/Program Files/GOG Galaxy/Games/Resident Evil 2"`
3. Build the native libraries: `sh tools/build_android.sh` (`libleon.so`, and `libclaire.so`
   when Claire is lifted; set `GAME_DIR` if your game is somewhere else: the launcher icon comes
   from it).
4. Package: in `android/`, with `JAVA_HOME` and `ANDROID_HOME` set, `gradle assembleDebug`. The
   APK is `android/app/build/outputs/apk/debug/app-debug.apk`; install it with `adb install -r`,
   then set the game up as above.

For testing, `tools/run_thor.sh` builds, installs, starts the game and pulls its log and a
screenshot; `tools/push_game.sh` copies a GOG folder already on the device into the app.

Don't share the APK, or anything in `gen/`, `out/` or `build/`: they contain the game.

If something breaks, `Android/data/com.re2thor.game/files/re2.log` (`claire.log` for Claire) on
the device says what the game was doing; lines starting `ICALL: unresolved VA` mean code that
still needs seeding (`tools/lift.py`).
