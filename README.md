# re2-recomp

<a href="https://recomplauncher.com"><picture><source media="(prefers-color-scheme: dark)" srcset="https://recomplauncher.com/assets/press/launcher/badge-light.svg"><img alt="Get it on RecompLauncher" src="https://recomplauncher.com/assets/press/launcher/badge-dark.svg" height="48"></picture></a>

Resident Evil 2 (the 1998 PC release from GOG) recompiled to native ARM64 code as an Android
app, with a live tracker on the AYN Thor's bottom screen. A sibling of
[re3-recomp](https://github.com/RetroWave64/re3-recomp): RE3 runs on RE2's engine, so most of
it carries over.

You need your own GOG copy of the game. Neither this repository nor its releases hold any of it:
the app recompiles your own exes on the device.

## Install

1. Copy these from your GOG Resident Evil 2 folder to the device, for example to
   `Download/RE2`: `LeonU.exe`, `ClaireU.exe` and the `Common`, `Pl0`, `Pl1`, `Zmovie` and
   `Gallery` folders (about 880 MB; add `Saves` to bring your PC saves along).
2. Install `re2-recomp-<version>-android-arm64.apk` from
   [Releases](https://github.com/RetroWave64/re2-recomp/releases) (arm64, Android 11 or newer).
3. Open "RE2 (builds on device)" and choose that folder. The app checks the exes are the GOG
   builds, copies the game and recompiles Leon's and Claire's games: about 4 minutes on the
   Thor, once. The copy in Download can be deleted afterwards.

A new release installs over the old one and keeps your saves. Uninstalling deletes them, so
copy `Android/data/com.re2thor.game.ondevice/files/Saves` somewhere first if you ever need to.

## What you get

- **Leon's and Claire's games** full screen on the top screen, with the movies, sound and
  saving at the typewriter. Direct3D is drawn on the GPU, with models and effects at up to 4×
  the game's 320x240.
- **A tracker** on the bottom screen, read from the game as it runs:
  - the game's own floor map: the rooms you've been in (red while an item is left, green once
    empty), your position as an arrow, and doors in yellow (open) or red (locked). Drag, pinch,
    or double-tap for full screen.
  - each room's name, your condition with the status screen's heartbeat, and the weapon in
    hand with its ammo
- **An items page** (the button at the map's top-left): tap a weapon to equip it or a healing
  item to use it, drag one item onto another to combine them (reload, mix herbs), sort, and
  long-press for an item's name. It follows the game's own rules.
- **Modern controls** (optional): the left stick moves you the way it points. **Quick turn**
  (down, then B), which RE2 lacks. **Tactical reload**: B while aiming tops up the weapon.
- **One screen?** A mini-map in the game's corner, and touch controls while no controller is
  connected (the gear opens a layout editor).
- **Pause**: hold Select + Start for 1 s, or press Back, to go back to the menu or keep playing.

## Options

On the start screen, under OPTIONS:

| Option | Choices |
| --- | --- |
| PICTURE | STRETCH (default), 4:3, ZOOM |
| SCALING | SHARP (default), SMOOTH, CRT |
| RESOLUTION | ORIGINAL (default), 2×, 3×, 4×: models and effects only; backgrounds stay as made |
| CONTROLS | CLASSIC (default, tank controls) or MODERN; the d-pad is always classic |
| QUICK TURN | ON (default) or OFF |
| TRACKER | MAP (default), STATUS (laid out like the game's status screen), OFF |
| MINI MAP | AUTO (default: with no second screen), ON, OFF |
| TOUCH | AUTO (default: while no controller is connected), ON, OFF |
| PERFORMANCE | ON shows frames a second and frame times |

## Controls

| Pad | Game |
| --- | --- |
| d-pad, left stick | move, turn |
| A | action, fire, pick in menus |
| B, X | dash, cancel |
| RB, R2, L2 | aim |
| Start | status screen |
| Y, LB | map |
| Back (Select) | skip a movie |
| right stick click | options |

`RE2_PADMAP` in `re2.env` changes it (see the top of `runtime/host/re2_pad.c`).

## Status

- Early. Claire's game was played through the police station on the Thor without a crash. Not
  checked yet: the game past the police station and its later movies.
- Made for the AYN Thor and tested only on it.
- If something breaks, the log is in `Android/data/com.re2thor.game.ondevice/files/`
  (`re2.log`, `claire.log`; setup in `leonbuild.log` and `clairebuild.log`).

## More

- [CONTRIBUTING.md](CONTRIBUTING.md): reporting bugs and sending fixes (nothing from the game in
  issues or pull requests)
- [docs/building.md](docs/building.md): building the APK yourself
- [docs/tracker.md](docs/tracker.md): how the tracker reads the game
- [docs/feasibility.md](docs/feasibility.md): how the exes were studied, and what's left
- Room names: most from [evilresource.com](https://www.evilresource.com/resident-evil-2/maps)'s
  maps, matched to the game's rooms with `tools/room_names.py`; a `names.json` in `tracker/`
  overrides them

The code is MIT-licensed (LICENSE) and built on [pcrecomp](https://github.com/sp00nznet/pcrecomp)
(MIT). The movies are decoded with FFmpeg's Indeo 5 decoder (LGPL-2.1) and the game's text drawn
with [stb_truetype](https://github.com/nothings/stb); the build takes both from their own
folders, and neither is in this repository. Not affiliated with or endorsed by Capcom. Resident
Evil is a trademark of Capcom.
