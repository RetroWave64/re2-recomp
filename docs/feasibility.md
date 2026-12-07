# RE2 (1998 PC, GOG) static recompilation for Android: feasibility

Goal: like re3-recomp, turn the user's own `LeonU.exe` and `ClaireU.exe` into native ARM64 code
in an Android app for the AYN Thor. No game code or data is ever shipped: everything generated
from the user's files stays in `gen/`, `out/` and `build/` (git-ignored) and on their own devices.

Checked 2026-12-06 against the GOG release (build 59374862516661217), with pefile, capstone and
small scripts; nothing downloaded.

## The GOG install

| Item | What it is |
|---|---|
| `LeonU.exe`, `ClaireU.exe` | The game, one exe per disc (Leon's and Claire's scenarios); US build, April 1999 |
| `RE2Launcher.exe` | GOG's launcher (Qt, OpenGL): language, options, then runs an exe. Not needed |
| `ddraw.dll`, `dinput.dll`, `dshow.dll` | GOG's wrappers: DirectDraw on Direct3D 9, DirectInput, and a DirectShow stand-in (it exports `CoCreateInstance`). Not needed |
| `dxcfg.exe`, `dxcfg.ini`, `goginput.ini` | The wrappers' settings. Not needed |
| `Common/`, `Pl0/`, `Pl1/` | The game data as loose files (no archive) |
| `Zmovie/`, `Pl0/Zmovie/`, `Pl1/Zmovie/` | The movies |
| `Gallery/` | The extras gallery pictures |
| `Saves/` | Saves, `*.RESIDENT2` (GOG's format; the path comes from the registry) |

About 890 MB of game files in all: Common 242 MB, Pl0 305 MB, Pl1 280 MB, Zmovie 37 MB (plus
the two characters' Zmovie folders inside Pl0 and Pl1), Gallery 14 MB.

## The executables

| Item | LeonU.exe | ClaireU.exe |
|---|---|---|
| Format | PE32, i386, image base 0x400000, no ASLR, not packed, MSVC 5.10 linker | same |
| SizeOfImage | 0x5AB000 | 0x5AB000 |
| `.text` | 0x401000, 0x11C1E8 bytes (1.11 MB) | 0x401000, 0x11C468 |
| `.rdata` | 0x51E000, 0x3AD4 | same |
| `.data` | 0x522000, 0x487230 (4.5 MB, 0x2B600 in the file) | 0x522000, 0x4872B0 |
| `.rsrc` | 0x9AA000, 0xF60 | 0x9AA000, 0xF68 |
| Entry | 0x512B70 | 0x512DF0 |
| SHA-256 | 5cef4bea…ccca4 | 79e09de3…bca2 |

C++ this time: the renderer is Capcom's "MarniSystem" (classes Direct3D, DirectDrawSurface,
DirectInput, MarniBits, MarniPolygonObject, TMDFile, TIMObject), with vtables; the game logic is
the PS1 C code. The exes are GOG-modified: COM comes from GOG's `dshow.dll` instead of OLE32,
and saves are named `<name>_<n>.RESIDENT2` under the registry's save path.

pcrecomp lifts each exe in about 100 s: 8,632 functions for Leon (2,568 found by the call scan,
4,813 reached only through data pointers: vtables and the game's handler tables), 9 C files
(about 108 MB) and a dispatch table. One untranslated instruction (`iretd` at 0x467500: data
decoded as code).

## What it calls into

| Area | API | Plan |
|---|---|---|
| Graphics | DirectDraw (`DirectDrawCreate`, then IDirectDraw2) + Direct3D **2** (DirectX 5): IDirect3D2, IDirect3DDevice2 on the HAL device, IDirect3DViewport2, IDirect3DTexture2 | pcrecomp's win32hle has DirectX 6's IDirect3D3 only. `patches/pcrecomp-0006-direct3d2.patch` adds the DirectX 5 interfaces on the same software rasteriser (vertex types instead of FVFs, 204-byte device descriptions, texture formats as DDSURFACEDESCs) |
| Sound | DirectSound (DSOUND ordinal 1 = DirectSoundCreate); MS-ADPCM `.sap` files decoded through MSACM | win32hle's DirectSound; RE3's MSACM MS-ADPCM shim (`runtime/host/re2_shims.c`) |
| Movies | DirectShow through COM: CLSID_FilterGraph (IGraphBuilder, IMediaControl, IVideoWindow, IMediaPosition) and CLSID_AMMultiMediaStream with a DirectDraw media stream | the files are AVIs with **Intel Indeo Video 5** (IV50, 320x160, 15 or 30 fps) and 16-bit PCM at 22,050 Hz (GOG's installer registers `ir50_32.dll`). RE3's pl_mpeg path does not fit: needs an Indeo 5 decoder (FFmpeg's `indeo5`, LGPL, or a port). Not in the first milestone |
| Input | DirectInput loaded at run time (`LoadLibraryA("dinput.dll")`), the keyboard state, and WINMM's joystick (`joyGetPosEx`) | the Thor's pad as key presses (`runtime/host/re2_pad.c`), as in RE3; bindings come from the registry's `Key Def` |
| Settings | Registry `HKCU\SOFTWARE\CAPCOM\RESIDENT EVIL2`: Save Path, Key Def, Joy Def, Display Mode, Option, ... | seeded from GOG's install script into `re2.reg` in the game folder, which keeps the game's own changes |
| Windows basics | 78 KERNEL32, 34 USER32, 10 GDI32 functions; no threads, no critical sections | win32hle |

GOG's three wrapper DLLs are not used: the game is built against the standard APIs and win32hle
answers those itself.

## Differences from RE3

- RE3 ran on DirectX 6 (IDirect3D3); RE2 is a DirectX 5 game: new Direct3D 2 interfaces (done as a pcrecomp patch).
- No `Rofs*.dat` archives: the data is loose files in `Common`, `Pl0` and `Pl1` (so RE3's
  `Rofs.java` and the title-art and map exports, which read the archives, don't carry over yet).
- Two exes, one per character, instead of the game plus The Mercenaries: one library each
  (`libleon.so`, `libclaire.so`).
- Movies are Indeo 5 AVIs, not MPEG-1.
- No threads: RE3's task-switcher fixes (critical sections, the loop yield) may not be needed,
  but the yield (`patches/pcrecomp-0003`) stays.

## Build layout

- `tools/pcrecomp.sh` makes this project's own copy of pcrecomp in `build/pcrecomp`: the
  checkout's committed source with `patches/` applied. The shared checkout in `dev-tools` is
  never changed, so RE3's build is unaffected.
- `tools/lift.py [--claire]` lifts an exe into `gen/leon` or `gen/claire`.
- `tools/build_android.sh` builds SDL2, the runtime (once) and one library per lifted exe.
- `android/`: `com.re2thor.game`, the setup screen (copies the game from a folder the user picks)
  and the start screen (Leon or Claire).

## Progress

See the end of this file for each session's results.

### 2026-12-06: first run on the Thor (LeonU.exe)

What works:

- The exe lifts (8,632 functions), all 155 imports bind, and no `ICALL: unresolved VA` has
  come up so far: no seeds were needed yet.
- DirectX 5 start-up: IDirectDraw2, IDirect3D2 (EnumDevices must list Ramp, RGB and HAL:
  the game takes the third device it is offered), IDirect3DDevice2 on a 320x240 surface with
  a z-buffer, texture formats, IDirect3DViewport2 (`patches/pcrecomp-0006`).
- The intro movie (`pl0/zmovie/titlele.bin`) plays with its sound and its length: the game
  drives a DirectShow filter graph (IGraphBuilder::RenderFile, IVideoWindow, IMediaControl,
  IMediaPosition), answered in `runtime/host/re2_movie.c`, which reads the AVI and plays the
  PCM. Pictures came later the same day (below).
- The attract-mode demo: Leon in the police station's statue room, 3D models textured and
  lit, full screen.
- Display: GOG's exe fixes `Display Mode` at 1 (two `nop`s at 0x4DFC9E and 0x4DFCDB): a
  640x480 screen with the game's 320x240 picture blitted 1:1 in its middle (GOG's
  `ddraw.dll` scales it up). The presenter shows just that picture (`hle_screen_crop`).
- Pacing: the game shows each frame by a Blt to the primary, never a Flip, and ran as fast as
  it could (176 to 34,000 scenes a second), which stalls its timer (fades, the title). A Blt
  of a whole picture to the primary is now a frame, paced like a flip (`hle_dd_blt_flips`,
  `patches/pcrecomp-0007`). Classic REbirth's options confirm the original timer is the
  trouble ("fluctuating and inconsistent internal timer").

- 2D pictures and room backgrounds (the warning, the title menu, the rooms behind the 3D):
  the game creates its textures with `DDSCAPS_TEXTURE | DDSCAPS_ALLOCONLOAD` and no memory
  flag, and its sprite drawer (Direct3D::TransSprPoly, 0x40FC10) refuses a texture that is
  not in video memory ("this version not support to transfer on the texture not put on
  VRAM"). win32hle marked every surface system memory; a texture that names neither is now
  video memory, as on a HAL card (`patches/pcrecomp-0008`). Found by printing the game's own
  debug messages: its print function 0x4124E0 is a bare `ret` in the release build (shared
  with other empty functions), so a temporary hook in the lifted stub that prints its format
  string (only for addresses in .rdata, 0x51E000-0x530000) shows Marni's errors.

- Close-ups (examining the statue): the game projects its vertices itself and lets through
  some behind the eye (rhw < 0), which a card's depth clipping hides; the rasteriser drew
  them as a wall of texture over the picture. They are dropped now (`patches/pcrecomp-0009`).
- Movie pictures: FFmpeg's Indeo 5 decoder (`indeo5.c`, `ivi.c`, `ivi_dsp.c`, `vlc.c`,
  `get_bits.h` of n7.1, LGPL-2.1; the one Windows users get through LAV Filters), built from
  `dev-tools/ffmpeg-indeo5-n7.1` (`INDEO5=` to point elsewhere; not in this repository)
  through `runtime/indeo5`, this project's stand-ins for the rest of FFmpeg. Without those
  files the build links `iv5_none.c` and movies keep only their sound. `re2_movie.c` decodes
  up to the position the game asks for (it polls IMediaPosition every frame) and draws the
  picture through a presenter hook (`hle_dd_frame_hook`) at the window the game set with
  IVideoWindow::SetWindowPosition (0,57 640x320 in its 640x480 window, so half that in the
  320x240 picture). On the PC, all 427 frames of `titlele.bin` decode in 0.09 s.

### 2026-12-06 (evening): a new game, the pad, Claire

- The title menu, Original mode, the difficulty menu: a new game starts. Picking the
  difficulty crashed at first: the game draws text with GDI (`ExtTextOutA`, Times New Roman,
  onto a surface's DC), which win32hle lacked, and Android has no Liberation fonts. Both added
  (`patches/pcrecomp-0010`: ExtTextOutA with ETO_OPAQUE and ETO_CLIPPED; Android's Noto
  Serif and Droid Sans as the stand-in faces).
- The opening movie (`opn1stl.bin`, 320x160 at 30 fps, 2 min 19 s) plays with its picture,
  and Esc skips it into the game.
- Gameplay in the burning street: Leon walks, turns, runs, draws the gun and hits a zombie;
  the map, the status screen (items, condition), the option menu and the death scene work,
  and a death goes back to the title.
- The pad: the game's own KEYCONFIG screen names the bindings: numpad 8/2/4/6 (and the
  arrows) move, X draws the weapon, C is action/select, V dash/cancel, Z status, Ctrl
  options, A map; Enter also picks in menus and Esc skips a movie. `runtime/host/re2_pad.c`
  now lays them out as on the PlayStation: A action, B and X dash/cancel, RB/R2/L2 aim,
  Start status, Y and LB map, Back skips a movie (Esc), the right stick click options.
  `RE2_PADMAP` still overrides it.
- `LoadLibraryA("")` was GOG's preload of `dinput.dll` and `quartz.dll` (0x43A865, reached
  by a jump GOG put at 0x50F316): the names sit in `.rdata`'s slack, past its VirtualSize
  (0x3AD4) but on its last page, which Windows maps from the file. The PE loader copied only
  VirtualSize bytes; it now copies to the end of the last page, and `quartz.dll` is one of
  the system DLLs the runtime answers for (`patches/pcrecomp-0011`).
- Claire (`ClaireU.exe`): her title movie, attract demo, a new game, her opening movie
  (`opn1stc.bin`, 15 fps) and gameplay in the street, running. One indirect call was not
  lifted (`ICALL: unresolved VA 0x00512110`, a start-up initialiser the C runtime calls
  through its table): it is a seed now (`tools/lift.py`, `CLAIRE_SEEDS`).

### 2026-12-06 (night): saving and loading

- Loading: Claire's game loads `Claire A_01_Dark Room.RESIDENT2` (a save from the GOG
  folder) into the Dark Room. Leon's game shows Claire's saves too, and picking one does
  not load it: the game puts up "This data is Claire's data." (the list of each
  character's saves is shared, as on the PC).
- Saving: at the Dark Room's typewriter, with an Ink Ribbon, "Create New" wrote
  `Claire A_02_Dark Room.RESIDENT2` (2048 bytes) beside the first, which was left as it
  was; after a restart the new save is first in the load list and loads into the room.
- The Dark Room plays a sound that is plain PCM through an ACM stream, which the MSACM
  shim refused ("StreamOpen Error."): `runtime/host/re2_shims.c` now opens PCM-to-PCM
  streams too, as a copy that widens 8-bit samples.
- The save and load screens' lists, and messages like "This data is Claire's data.", are
  GDI text (ExtTextOutA, Times New Roman, onto the back buffer), and none of it shows:
  the Android build has no SDL_ttf (`runtime/compat/SDL2/SDL_ttf.h` is a stand-in that
  opens no font), so win32hle draws no text at all. The difficulty menu earlier was the
  same: its crash was fixed, its text never drawn. `HLE_GDITRACE=1`
  (`patches/pcrecomp-0012`) logs each text the game draws, with where and in what
  colour, and a font that does not open now says so.
- Then the text: `runtime/compat/ttf_stb.c` answers the SDL_ttf calls on stb_truetype
  (v1.28, MIT or public domain; `dev-tools/stb`, `STB=` to point elsewhere; not in this
  repository), glyphs made once and kept. The load list ("LOAD", each save in red,
  "EXIT") and Leon's "This data is Claire's data." now show, in Android's Noto Serif for
  Times New Roman. `tools/build_android.sh` now also rebuilds the runtime when a header
  in `runtime/compat` changes.

What does not work yet, or is not checked:

1. Further than the first street and the Dark Room: doors, other rooms, more movies.
2. The GDI text is not checked against the PC's: Noto Serif at 10 px, without hinting,
   is a little wider and softer than Windows' Times New Roman.
3. Later: the bottom-screen tracker, the on-device build, picture size options.

Debugging switches added (`re2.env`): `RE2_MOVIETRACE`, `RE2_CROP=0` (whole 640x480
screen), `RE2_DUMP_SEC=every` (surfaces every 2 s), `RE2_MEMDUMP=<va>,<bytes>` (guest memory
every 2 s, with `RE2_WATCH`); `HLE_DDTRACE` now also lists each kind of Blt, BltFast and
Lock once. `tools/snap.sh` pulls the log and a screenshot without restarting (pull binary
files with `adb exec-out`, not `adb shell`, which turns `\n` into `\r\n`).
