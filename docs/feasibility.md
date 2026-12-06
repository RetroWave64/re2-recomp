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
  PCM. No picture yet (Indeo 5).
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

What does not work yet:

1. **2D pictures and backgrounds.** The warning screen, the title and the rooms' background
   pictures never reach the screen: the screen is white and grey on the warning and title,
   and black behind the 3D in rooms (and, with no background repainting each frame, earlier
   frames stay: Leon leaves trails). Not the ADT decompressor: the decoded warning picture
   is correct in memory (`gwarning.adt` loaded by 0x4C3500 into 0x8C7E80, 256-wide pages,
   PS1 BGR555). The step after is the trouble: 0x4FBAE0 takes that buffer, and the game
   writes the 320x240 render target through Lock (its wrapper at 0x411B70); what it writes
   is wrong. Next: follow 0x4FBAE0 and the writer of the render target, and compare against
   the pixel format the game believes it has (it has 555 and 565 paths, 0x412800-0x412C00).
2. **Movie pictures**: an Indeo 5 decoder. FFmpeg's (`indeo5.c`, `ivi.c`, `ivi_dsp.c`,
   `get_bits.h`, `vlc.c`, LGPL-2.1) is the one Windows users get through K-Lite's LAV Filters
   and the one Classic REbirth carries; the files of FFmpeg n7.1 are in
   `dev-tools/ffmpeg-indeo5-n7.1` (not in this repository). They need a small compat layer
   (AVCodecContext, AVFrame, av_malloc, the VLC builder) and the picture drawn where the
   game's IVideoWindow is (the middle of the 320x240 picture), over the primary.
3. The title screen, a new game and walking: blocked on 1 (the game is running, but
   nothing to see); then the pad mapping (`Key Def`: which of the 32 slots does what).
4. `LoadLibraryA("")` twice at start-up (harmless so far).
5. Claire (`ClaireU.exe`): lifted and built, not run yet.
6. Later: the bottom-screen tracker, the on-device build, picture size options.

Debugging switches added (`re2.env`): `RE2_MOVIETRACE`, `RE2_CROP=0` (whole 640x480
screen), `RE2_DUMP_SEC=every` (surfaces every 2 s), `RE2_MEMDUMP=<va>,<bytes>` (guest memory
every 2 s, with `RE2_WATCH`); `HLE_DDTRACE` now also lists each kind of Blt, BltFast and
Lock once. `tools/snap.sh` pulls the log and a screenshot without restarting (pull binary
files with `adb exec-out`, not `adb shell`, which turns `\n` into `\r\n`).
