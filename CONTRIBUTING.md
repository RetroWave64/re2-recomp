# Contributing

Bug reports, fixes and testing are welcome.

## The one rule: nothing from the game

This project only works because it ships no part of Resident Evil 2. Never commit, attach to an
issue or pull request, or upload anywhere:

- anything in `gen/`, `out/` or `build/` (the lifted C code, the built libraries, APKs)
- files from the game folder or made from it: the exes, the `Common`, `Pl0` and `Pl1` data,
  movies, saves, memory or texture dumps

`.gitignore` keeps the build folders out, but check `git status` before you commit. Screenshots
of the game running are fine in issues.

## Where things live

- `tools/lift.py`: drives pcrecomp over an exe; the seed addresses (where lifting starts) are at
  its top
- `tools/pcrecomp.sh`: this project's own patched copy of pcrecomp (`build/pcrecomp`)
- `patches/`: fixes to pcrecomp (0001-0005 from re3-recomp; 0006 adds Direct3D 2; 0007 the
  screen crop and Blt-as-frame pacing; 0008 textures in "video memory"; 0009 drops vertices
  behind the eye; 0010 ExtTextOutA and Android's fonts; 0011 GOG's DLL preload: a
  section's slack past its VirtualSize, quartz.dll; 0012 `HLE_GDITRACE`, a log of the text
  drawn). To make a new one, change files in `build/pcrecomp`, then
  `git -C build/pcrecomp diff > patches/pcrecomp-NNNN-name.patch`
- `runtime/host/`: the game's host side: start-up and registry (`re2_main.c`), sound shims, pad,
  movies
- `runtime/compat/`: what the Android build lacks: `ttf_stb.c` answers SDL_ttf's calls on
  stb_truetype (`STB`, outside the repository), for the game's GDI text
- `runtime/indeo5/`: stand-ins for the parts of FFmpeg its Indeo 5 decoder needs (this
  project's own, MIT); the decoder's own files stay outside the repository (`INDEO5`)
- `android/`: the app: setup and start screens (`setup/`), the game activity
- `tools/build_android.sh`, `tools/run_thor.sh`

Keep pull requests to one change and say what you tested on. By sending a pull request you agree
to license your change under the MIT license, like the rest of the project.
