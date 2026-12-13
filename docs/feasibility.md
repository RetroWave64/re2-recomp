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

## 2026-12-07: playing on

The user played Claire's game on the Thor from the Dark Room save on through the police
station: doors, other rooms, fights, items, the in-game (engine-drawn) cutscenes, all
fine, in one run with no crash. The log stayed clean: no errors, no unresolved calls.

What does not work yet, or is not checked:

1. The movies later in the game (the FMV files, not the engine-drawn scenes), and the
   game past the police station.
2. The GDI text is not checked against the PC's: Noto Serif at 10 px, without hinting,
   is a little wider and softer than Windows' Times New Roman.
3. Done since: the bottom-screen tracker, the on-device build and the picture options (below).

## 2026-12-07: the tracker, the on-device build, picture options

- Picture options on the start screen, as RE3's: PICTURE (stretch, 4:3, zoom) and SCALING
  (sharp, smooth, crt), passed to the game as `RE2_ASPECT` and `RE2_SCALE`. The game draws
  320x240 (its 640x480 screen holds that picture 1:1), so there is no higher resolution to
  offer.
- The tracker (`runtime/host/re2_hud.c`, `android/.../com/re2thor/hud`), in RE3's tracker's
  design and with its interface (`NativeState`), so the two can become one module later (a
  collection APK). What it reads, in ClaireU.exe (Leon's are 0x80 lower where they differ;
  `px` is the player's x, 0x9945A8):
  - the floor maps: a table of floors at 0x548AC8 {u32 rooms, u8 count, u8 found bit, u16
    file}, each room {u, v, w, h, x, y, arrow origin x, y, seen bit, state bit, u16 flags}.
    The MAP??.ADT files are unpacked by the game's own loader (0x4C3780) into tracker/; the
    tracker uses their pictures as shapes (0, 1 walls; 2 floors; 3 the floor's name).
    Arrow = origin + ((x + 28000) / 450 + 6, -(z + 28000) / 450 + 6).
  - health px+0x11E, most health px+0x12A, poison px+0x1E0 (non-zero), as the condition
    function 0x508D70 bands them: poison; above half; above 40; above 20; danger.
  - the weapon in hand, px+0xD6 (an item id, written as the status screen closes).
  - the heartbeat: colours at 0x549230 (5 x {r g b, fade r g b}), waves through pointers at
    0x549250, as RE3's (the same in both exes).
  - item names: 0x539080 + u16[0x5396E0 + 2 id], or by a flag's own name (record byte
    0x547EA9 + 8 id, flag array 0x999264, names u16[0x5397E2 + 2 flag]); RE3's text code.
  - using, combining and sorting items: see the next section.
- The on-device build (`tools/build_ondevice.sh`, `tools/pack_ondevice.py`,
  `OnDeviceBuild.java`), ported from RE3's: an APK without game code that lifts, compiles
  and links each exe on the phone.

### Doors, the arrow, items from the tracker, quick turn

- The player is the map screen's own arrow (0x500E60): Common/Datu/st0_pl.tim's third TIM,
  12 x 12 sprites, ((facing + 0x100) >> 9) & 7, the brightness pulsing.
- Doors come from the room files (Pl0/Rdu, Pl1/Rdu ROOM<stage+1><room><0|1>.RDT), scripts
  from header offset 16 to 18: opcode 0x3B door_aot_set (32 bytes; 0x68 the four-corner kind,
  40), lock byte 29, key byte 30. Locked while lock & 0x80 and its bit (lock & 0x3F) in the
  array at stage + 0x218 is clear (the door handler 0x4ECEC0). Each is snapped to the map's
  own door mark, the walls pictures' pixels of colour 0x211 (olive; 0x1A1 green are stairs).
  maps.json version 2 gives each floor's room ids, from the game's own map_fn and entry_fn.
- Room names: the exe names only the save rooms (plain strings at 0x5385B8, for the save
  list). The rest come from evilresource.com's map pages (an image map of named areas per
  floor picture, read in a browser), fitted onto the game's floors by tools/room_names.py
  using each room's floor-picture pixels (scale and offset searched per floor); most rooms
  land 0.8-1.0 inside one area. Floors 42 and 43 (rooms 506, 507, 509) match no picture.
  names.json stays local, in the Thor's tracker/ folder.
- Items, from the status screen's item page (0x4FE440):
  - slots stage + 0x220, 4 bytes {item, count, width (1, 2: the halves of a two-slot item),
    -}; their number in the low byte of stage - 0x170; the equipped slot 0x69C5E8 (0x80 none)
    with its item at +2 and the one before at +3.
  - item records 0x547EA8 + 8 id {stack max, alt name flag, flags, mix count, u32 mix list},
    mix entries {other item, op, result, picture}, looked up by 0x508DD0.
  - use 0x4FEA30: a weapon is equipped as the status screen does on closing (0x508670: the id
    into px + 0xD6, then 0x4D2D90, 0x4D26E0, 0x4C5340 if 0x10000 in px - 0x58, 0x4F01F0);
    healing by the jump table at 0x4FECAC (0x23 spray full and counted at stage - 0x15A;
    0x26 a quarter; 0x28 cure; 0x29 half; 0x2A, 0x2C full; 0x2B quarter + cure; 0x2D half +
    cure; 0x2E full + cure), added at 0x4FEC57, the slot then emptied (0x508D00).
  - combine 0x4FECE0, switch at 0x4FF644 on the op: 4 and 0x0B (herbs) make the result; 5 and
    6 move ammo into the first or the second up to the stack max; 7 and 8 swap grenade rounds
    (launcher = rounds - 0x0F); 9 and 10 (a six-round split of items 0x24, 0x25) left to the
    menu. Then the slots close up (0x4FEFBA).
  - "free": the player's work (px - 0x38) +4 = 1 and +5 from 0 to 3 (standing, moving,
    stepping back; 5 while aiming), the main loop's mode ([0x6948CC] + 8, 0 in play and also
    behind the status screen, so it tells little) as seen in play, and task 1 (0x6948E0 + 36,
    routine at +4) not the status screen (0x5083B0): that is what refuses actions while the
    status screen is up.
  - LeonU.exe: data 0x80 lower (task data 0x70), code 0x220 to 0x280 lower: the addresses in
    `re2_hud.c` were matched function by function with the addresses masked.
- Quick turn (`re2_pad.c`): back + dash while free turns the facing (px + 0x3E) 180 degrees
  over 260 ms, the turn key held for the game's turning step.

Checked on the Thor with Claire (A_03, not saved): the doors sit on the map's door marks; the
handgun reloaded from its ammo (5 + 34 -> 13 + 26), the spray healed 120/200 to 200 and the
slots closed up, a key moved to an empty slot, sort ordered the slots, all as the game's own
status screen then showed them; actions are refused while the status screen is up; quick turn
turned Claire round; two green herbs (written into empty slots for the test) mixed from the
tracker. Not checked yet: equipping, grenade rounds,
two-slot items, Leon (no Leon save yet). The on-device build made both exes on the Thor
(about 3 minutes each) and its Leon ran to the title movie.

Debugging switches added (`re2.env`): `RE2_MOVIETRACE`, `RE2_CROP=0` (whole 640x480
screen), `RE2_DUMP_SEC=every` (surfaces every 2 s), `RE2_MEMDUMP=<va>,<bytes>` (guest memory
every 2 s, with `RE2_WATCH`); `HLE_DDTRACE` now also lists each kind of Blt, BltFast and
Lock once. `tools/snap.sh` pulls the log and a screenshot without restarting (pull binary
files with `adb exec-out`, not `adb shell`, which turns `\n` into `\r\n`).

## 2026-12-10: frame counter, item tracking on the map, the status page, faster layers

- PERFORMANCE in OPTIONS shows a frame counter (`runtime/host/re2_perf.c`, `PerfOverlay.java`;
  the frame hook is `patches/pcrecomp-0013`). QUICK TURN in OPTIONS turns quick turn off.
- The map colours a room red while an item is still in it and green once it is empty
  (`RoomItems.java` reads the item spots from `Pl0/Rdu` and `Pl1/Rdu`); you are a green arrow.
- TRACKER STATUS lays the bottom screen out as the game's status screen (see the README).
- `patches/pcrecomp-0014` is RE3's fire-and-explosion fix (see re3-recomp's notes): flat,
  depthless texture layers draw in integers, 3-5 times faster. RE2's scenes use depth and draw
  in about 1 ms, so it changes little here; the load screen and Leon's Dark Room drew correctly.

## 2026-12-10: modern controls and the tactical reload (as RE3 has them)

- CONTROLS MODERN in OPTIONS (pref `controls`, `RE2_CONTROLS`): the left stick moves the player
  the way it points on screen, as in re3-recomp (see its notes for the design). While the player is
  free (`re2_hud_player_free`: routine 1 0-3, play mode, no status screen) and the d-pad is not held,
  `re2_pad.c` sets the facing (px + 0x3E) to the stick's direction and presses only Up. The camera
  comes from the room's camera list as in RE3: the room data pointer is stage - 0x64F8 in both exes
  (0x992C9C ClaireU.exe, 0x992C1C LeonU.exe; read with the camera number, stage + 4, at 0x43841D),
  `[+0x24]` the RID, 0x20 bytes a camera, eye at +4 and target at +0x10. The angle is RE3's,
  -atan2(dz, dx) in 4096ths (the same ratan-and-negate code at 0x4AD560). The d-pad stays tank
  controls and quick turns as before.
- Tactical reload: B pressed while aiming (routine 1 5) tops the weapon in hand up from its ammo
  (`re2_hud_tactical_reload`): the mix ops 5 and 6 with the weapon taking the rounds, up to what
  the weapon holds, emptied stacks cleared and the slots closed up. Unlimited weapons (0xFF) and
  the grenade launcher's round swap (ops 7 and 8) are left alone. B (dash) is held back while
  aiming.
