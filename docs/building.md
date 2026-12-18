# Building re2-recomp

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
   then set the game up as in the [README](../README.md#install).

For testing, `tools/run_thor.sh` builds, installs, starts the game and pulls its log and a
screenshot; `tools/push_game.sh` copies a GOG folder already on the device into the app.

Don't share the APK, or anything in `gen/`, `out/` or `build/`: they contain the game.

## The APK that builds the game on the phone

`sh tools/build_ondevice.sh` makes an APK with no game code in it (app name "RE2 (builds on
device)", package `com.re2thor.game.ondevice`, so it installs beside the other). It carries
pcrecomp, the runtime and Termux's clang, lld and Python; after setup it recompiles your own
`LeonU.exe` and `ClaireU.exe` on the phone, a few minutes each. Being free of game code, that
APK can be shared. It needs what the steps above need, and downloads the pinned Termux packages
(about 75 MB) the first time; `TERMUX_DEBS` can name a folder that has them already. Set
`RE2_SIGNING` to a release key's properties file for a release build (see
`android/app/build.gradle.kts`).

If something breaks, `Android/data/com.re2thor.game/files/re2.log` (`claire.log` for Claire) on
the device says what the game was doing; lines starting `ICALL: unresolved VA` mean code that
still needs seeding (`tools/lift.py`).

## When something breaks

`Android/data/com.re2thor.game.ondevice/files/re2.log` (`claire.log` for Claire's game;
`com.re2thor.game` instead if you built the APK with the game in it) on the device says what
the game was doing; lines starting `ICALL: unresolved VA` mean code that still needs seeding
(`tools/lift.py`). Setup problems are in `leonbuild.log` and `clairebuild.log` in the same folder.
