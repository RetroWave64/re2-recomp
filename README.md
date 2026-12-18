# re2-recomp

<a href="https://recomplauncher.com"><picture><source media="(prefers-color-scheme: dark)" srcset="https://recomplauncher.com/assets/press/launcher/badge-light.svg"><img alt="Get it on RecompLauncher" src="https://recomplauncher.com/assets/press/launcher/badge-dark.svg" height="48"></picture></a>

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

## Download

[Releases](https://github.com/RetroWave64/re2-recomp/releases) has `re2-recomp-<version>-android-arm64.apk`, "RE2
(builds on device)": the app without any of the game in it. Install it on an arm64 Android 11+
device (made for the AYN Thor), then choose your GOG game folder as described in
[Putting the game on the device](#putting-the-game-on-the-device). The app copies the game
files and recompiles your own LeonU.exe and ClaireU.exe on the device, once: a few minutes
each on the Thor.

## New in 0.2.1

- **Room names**: the tracker names every room (the room plate, the mini-map and the status
  page) instead of showing its number ("Room 10F"). RE2 names only its save rooms; these are
  the names fans use, most of them from evilresource.com's maps.

## New in 0.2.0

- **Direct3D on the GPU** (OpenGL ES 3.0, the renderer from re3-recomp's PR 1 by Mistermat2):
  the models and effects are drawn by the GPU instead of the CPU. On the Thor the game uses
  about 30% of the CPU instead of 47%, with the same picture.
- **OPTIONS > RESOLUTION**: models and effects drawn at 2×, 3× or 4× the game's 320×240, for
  smooth edges and finer detail (Claire's emblem and hands, for example) at the same frame
  rate. ORIGINAL is the default; the backgrounds stay as they were made.
- **OPTIONS > CONTROLS**: MODERN moves Leon or Claire the way the left stick points on
  screen, with no turning first; CLASSIC (the default) keeps the tank controls. The d-pad is
  always classic, with the quick turn.
- **Tactical reload**: press B while aiming to top up the weapon in hand from your ammo,
  without emptying it first.
- Faster setup: Leon's and Claire's games are built side by side, and the app keeps their
  compiled code, so an update that only changes the app's own part rebuilds in seconds.

## What it is

- `LeonU.exe` and `ClaireU.exe` (Leon's and Claire's discs) each recompiled to native ARM64 code,
  running full screen on the Thor's top screen (stretched to 16:9; `RE2_ASPECT=4:3` or `zoom` in
  `re2.env` for the others).
- A start screen: Leon or Claire, over the police station hall from the game's own art gallery
  (read from your game files, as RE3's start screen reads its title art).
- Setup on the device from your own GOG folder.
- The movies, with their pictures (Intel Indeo 5).
- Saving at a typewriter and loading, with the save lists' text.
- Picture options under OPTIONS on the start screen: PICTURE (stretch, 4:3, zoom) and
  SCALING (sharp, smooth, crt). The backgrounds are 320x240 pictures, so that is all the
  detail there is to scale in them.
- Direct3D on the GPU (OpenGL ES 3.0; pcrecomp patches 0015 to 0019, from re3-recomp's PR 1)
  rather than the software rasteriser: frames go from the GPU to the screen, the 320x240 part
  of GOG's 640x480 screen shown as before; while a movie plays they are shown from memory.
  `RE2_GPU=0` in `re2.env` keeps the software rasteriser.
- RESOLUTION in OPTIONS: the models and effects drawn on the GPU at 2, 3 or 4 times 320x240
  (ORIGINAL, the default, is the game's own size). Backgrounds stay as they were made.
  `RE2_RESOLUTION` in `re2.env` overrides it.
- A tracker on the Thor's bottom screen, in the same design as RE3's (see below). TRACKER in
  OPTIONS: MAP (the default) opens it on the map, STATUS on a page laid out as the game's
  status screen, OFF leaves the bottom screen black.
- A mini-map for a device with one screen: the floor map and the room's name in the game's
  top-left corner, while you are in play (not over the map, the status screen, a door or an
  event). A tap makes it bigger, another smaller again. MINI MAP in OPTIONS: AUTO (the
  default) shows it when there is no second screen, ON always, OFF never.
- Leaving the game: hold Select + Start for 1 s (or press the device's Back key). The game
  pauses and asks: BACK TO THE MENU returns to the start screen (in the Collection, its
  menu) without closing the app; KEEP PLAYING (or B) carries on. A movie paused this way
  keeps its sound in step.
- A frame counter: PERFORMANCE ON in OPTIONS shows, in the top-right corner, the frames a
  second, the average and longest time between frames (ms) and the drawing time a frame.
  The game runs at 30 frames a second (33 ms a frame); its movies at 15.
- A public APK that builds the game on the phone (see below).

## The tracker

The bottom screen shows the game's own floor map, read from the running game: the rooms the
game's map screen would show (the ones you have been in, and the rest of a floor once you have
picked up its map), coloured as RE3's tracker colours its map, with you as a green arrow (facing as the map screen's own does) and
the doors of the rooms you have been in marked red while locked and yellow once they open. Under
it are the floor's name and the room, your condition with the status screen's heartbeat, and the
weapon in hand with its rounds and spare ammo. Drag and pinch the map; double-tap (or the
top-right button) to make it fill the screen. The top-left button switches to your items; a
long-press on one shows its name as the game writes it.

A room you have been in is red while an item is still in it and green once it is empty. The
tracker reads each room's item spots from its scripts (`Pl0/Rdu`, `Pl1/Rdu`), with the
conditions they are placed under (Leon's or Claire's second scenario, the difficulty), and the
game's own flags for the items picked up, so an item meant for another scenario doesn't keep
a room red.

TRACKER STATUS lays the bottom screen out as the game's status screen: your face (the status
screen's own picture), your condition with the heartbeat and the weapon in hand across the
top, the item grid under them, then EQUIP, USE, COMBINE and SORT, and a bar with the chosen
item's name (the room's when none is chosen) and MAP, which turns the page to the map and its
corner button back. A tap chooses a slot; COMBINE then combines it with the next slot tapped.
It shows Leon's or Claire's face also while you play Ada or Sherry.

Tap a weapon to equip it or a healing item to use it; drag one item onto another to combine
them (reload, merge ammo, mix herbs, change grenade rounds) or, where they don't combine, to
swap their places; the sort button orders the slots. The game does each between two frames
the way its status screen would, and refuses while you aim, a menu is open or an event runs
("Not now"). The few combinations it does not handle answer "Use menu".

The item grid shows the slots you have: 8, and 10 once you use the side pack. Every room is
shown by its name. RE2 names only its save rooms, so the names are the ones fans use, most of
them from [evilresource.com](https://www.evilresource.com/resident-evil-2/maps)'s maps, matched
to the game's rooms with `tools/room_names.py` (in the app as `RoomNames`). A `names.json` in
`tracker/` overrides them.

The tracker keeps nothing of its own: the game keeps the rooms you have seen and the maps you
have found in the save, so a load shows that save's map. The first time the game runs it
unpacks its floor maps into `tracker/` in its folder for the tracker to draw.

The trackers of this project and RE3's share one design and one interface to the game
(`NativeState`: snapshot, heartbeat, use, combine, sort, item names), so that they can later
become one module, for example in a single APK with several games.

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

Quick turn, as in RE3: back and dash together (down, then B or X) turn you round. RE2 has no
such move; the pad adds it. QUICK TURN OFF in OPTIONS turns it off (so does
`RE2_QUICKTURN=0` in `re2.env`).

CONTROLS MODERN in OPTIONS: the left stick moves you the way it points on screen, at once,
while you are free to move (the d-pad stays tank controls). Tactical reload: B while aiming
tops up the weapon in hand from its ammo.

`RE2_PADMAP` in `re2.env` changes it (see the top of `runtime/host/re2_pad.c`).

Without a controller there are touch controls: a stick and ACTION, RUN, AIM, AIM FIRE (aims,
then fires while held), MAP, ITEMS and SKIP (a movie). They press the same buttons as the
pad, so the quick turn works too (stick down, then RUN). TOUCH in OPTIONS: AUTO (the
default) shows them while no controller is connected (a touch brings them back, a controller
button hides them), ON always, OFF never. The gear at the top opens the layout editor: drag a
control to move it, SMALLER and BIGGER resize it.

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

### The APK that builds the game on the phone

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
