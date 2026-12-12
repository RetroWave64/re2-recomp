#!/bin/sh
# Build the native libraries for the APK (arm64-v8a) into build/jniLibs:
#   libSDL2.so   SDL2 from source (CMake + Ninja from the Android SDK)
#   libleon.so   LeonU.exe lifted (gen/leon/c, from tools/lift.py) + pcrecomp's win32hle + runtime/host
#   libclaire.so ClaireU.exe the same way (gen/claire/c, from tools/lift.py --claire), if lifted
# Then package with Gradle in android/. Game-derived output: never commit or share it.
#
# pcrecomp: this project's own patched copy (build/pcrecomp, made by tools/pcrecomp.sh from the
# checkout in dev-tools/pcrecomp, which is left unchanged).
#
# Also the launcher icon, from the game's own icon in the GOG install, into build/gameres.
#
# Env: DEV_TOOLS (default: dev-tools in your home folder), and to override single tools
# ANDROID_HOME, NDK, SDL2_SRC, PCRECOMP, PLMPEG, INDEO5, STB; also JOBS, OPT, GAME_DIR
# RUNTIME_ONLY=1: only SDL2 and the runtime objects (no game code)
set -eu
HERE=$(cd "$(dirname "$0")/.." && (pwd -W 2>/dev/null || pwd))
DEV_TOOLS=${DEV_TOOLS:-$(cd ~ && (pwd -W 2>/dev/null || pwd))/dev-tools}
export DEV_TOOLS
ANDROID_HOME=${ANDROID_HOME:-$DEV_TOOLS/android-sdk}
NDK=${NDK:-$(ls -d "$ANDROID_HOME"/ndk/* | tail -1)}
SDL2_SRC=${SDL2_SRC:-$DEV_TOOLS/SDL2/SDL2-2.32.10}
PLMPEG=${PLMPEG:-$DEV_TOOLS/pl_mpeg}
CMAKE_BIN=$(ls -d "$ANDROID_HOME"/cmake/*/bin | tail -1)
JOBS=${JOBS:-$(nproc)}
OPT=${OPT:--O2}
API=30
TC="$NDK/toolchains/llvm/prebuilt/windows-x86_64"
CC="$TC/bin/clang.exe --target=aarch64-linux-android$API"
B="$HERE/build/android"
OUT="$HERE/build/jniLibs/arm64-v8a"
mkdir -p "$B/obj" "$OUT"

# --- pcrecomp with RE2's fixes (patches/), in build/pcrecomp ---
PCRECOMP=$(sh "$HERE/tools/pcrecomp.sh")

# --- SDL2 ---
if [ ! -f "$B/sdl2/libSDL2.so" ]; then
  "$CMAKE_BIN/cmake.exe" -S "$SDL2_SRC" -B "$B/sdl2" -G Ninja \
    -DCMAKE_MAKE_PROGRAM="$CMAKE_BIN/ninja.exe" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API -DCMAKE_BUILD_TYPE=Release \
    -DSDL_SHARED=ON -DSDL_STATIC=OFF -DSDL_TEST=OFF
  "$CMAKE_BIN/cmake.exe" --build "$B/sdl2" -j "$JOBS"
fi
cp "$B/sdl2/libSDL2.so" "$OUT/"

# --- the runtime: win32hle + runtime/host, shared by both games ---
HLE="$PCRECOMP/runtime/win32hle"
R32="$PCRECOMP/runtime/recomp32"
COMMON="-fPIC -fno-strict-aliasing -fwrapv -w -I$B/sdl2/include -I$B/sdl2/include-config-release/SDL2 -I$B/sdl2/include/SDL2 -I$HERE/runtime/compat -I$R32 -I$HLE -I$PLMPEG -DHLE_NO_METAL"
# The newest runtime source or header: a runtime object older than it is rebuilt (build/pcrecomp is
# made again when a patch changes, so every file in it is new then; a struct that changed shape in
# one object but not in the others draws nothing, or worse).
NEWEST_H=$(ls -t "$HLE"/*.h "$R32"/*.h "$HERE"/runtime/host/*.h "$HERE"/runtime/compat/*.h "$HERE"/runtime/compat/SDL2/*.h 2>/dev/null | head -1)
compile() {  # src obj extra-flags [rt: also rebuilt after a runtime header changed]
  [ "$2" -nt "$1" ] && { [ "${4:-}" != rt ] || [ -z "$NEWEST_H" ] || [ "$2" -nt "$NEWEST_H" ]; } && return 0
  $CC $COMMON $3 -c "$1" -o "$2" || { echo "FAILED $1" >&2; return 1; }
}
RT_OBJS=""
pids=""
# The lifted code's header (recomp_funcs.h) is needed by a few runtime files only through
# -include on the game's own files, so the runtime builds once for both games.
for f in $(ls "$HLE"/*.c | grep -v _selftest.c) "$HERE"/runtime/host/*.c; do
  o="$B/obj/rt_$(basename "$f" .c).o"; RT_OBJS="$RT_OBJS $o"
  compile "$f" "$o" "-O2 -D_GNU_SOURCE" rt &
  pids="$pids $!"
done
# The movies' Indeo 5 decoder: FFmpeg's (LGPL-2.1; INDEO5, default dev-tools/ffmpeg-indeo5-n7.1,
# not in this repository) through runtime/indeo5's stand-ins for the rest of FFmpeg. Without
# those files, a stand-in that decodes nothing (movies keep their sound).
INDEO5=${INDEO5:-$DEV_TOOLS/ffmpeg-indeo5-n7.1}
IV5="$HERE/runtime/indeo5"
if [ -f "$INDEO5/indeo5.c" ]; then
  IV5_SRC="$IV5/ffsupport.c $IV5/iv5_glue.c $INDEO5/indeo5.c $INDEO5/ivi.c $INDEO5/ivi_dsp.c $INDEO5/vlc.c"
else
  echo "no Indeo 5 decoder in $INDEO5: movies without pictures" >&2
  IV5_SRC="$IV5/iv5_none.c"
fi
for f in $IV5_SRC; do
  o="$B/obj/iv5_$(basename "$f" .c).o"; RT_OBJS="$RT_OBJS $o"
  compile "$f" "$o" "-O2 -I$IV5 -I$INDEO5" &
  pids="$pids $!"
done
# Fonts for the game's GDI text: runtime/compat/ttf_stb.c answers SDL_ttf's calls on
# stb_truetype (STB, default dev-tools/stb, not in this repository). Without it no text.
STB=${STB:-$DEV_TOOLS/stb}
if [ -f "$STB/stb_truetype.h" ]; then TTF_FLAGS="-DHAVE_STB_TRUETYPE -I$STB"
else echo "no stb_truetype.h in $STB: the game's GDI text is not drawn" >&2; TTF_FLAGS=""; fi
o="$B/obj/rt_ttf_stb.o"; RT_OBJS="$RT_OBJS $o"
rm -f "$o"                                                  # always: STB may have come or gone
compile "$HERE/runtime/compat/ttf_stb.c" "$o" "-O2 $TTF_FLAGS" &
pids="$pids $!"
fail=0
for p in $pids; do wait "$p" || fail=1; done
[ $fail = 0 ] || { echo "compile failed" >&2; exit 1; }
[ "${RUNTIME_ONLY:-0}" = 1 ] && { echo "runtime objects in $B/obj"; exit 0; }

# --- one library per lifted exe ---
built=0
for game in leon claire; do
  G="$HERE/gen/$game/c"
  rm -f "$OUT/lib$game.so"
  [ -f "$G/recomp_funcs.h" ] || continue
  GOBJS=""
  pids=""
  for f in "$G"/*.c; do
    o="$B/obj/${game}_$(basename "$f" .c).o"; GOBJS="$GOBJS $o"
    if [ ! "$o" -nt "$f" ]; then
      ( $CC $COMMON -I"$G" $OPT -include recomp_funcs.h -c "$f" -o "$o" || { echo "FAILED $f" >&2; exit 1; } ) &
      pids="$pids $!"
    fi
  done
  fail=0
  for p in $pids; do wait "$p" || fail=1; done
  [ $fail = 0 ] || { echo "compile failed" >&2; exit 1; }
  $CC -shared -o "$OUT/lib$game.so" $GOBJS $RT_OBJS -L"$OUT" -lSDL2 -lGLESv3 -lEGL -llog -landroid -lm -Wl,--no-undefined
  built=$((built + 1))
done
[ $built -gt 0 ] || { echo "nothing lifted: run tools/lift.py first" >&2; exit 1; }
ls -la "$OUT"

# --- launcher icon: the game's own (goggame-*.ico), when the install has it ---
python "$HERE/tools/game_icon.py" "${GAME_DIR:-C:/Program Files/GOG Galaxy/Games/Resident Evil 2}" "$HERE/build/gameres"
