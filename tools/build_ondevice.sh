#!/bin/sh
# Build the public APK: no game code in it. It makes the game on the phone from the user's own
# LeonU.exe and ClaireU.exe (lift with pcrecomp, compile and link with clang, a few minutes each
# on the AYN Thor), so it can be shared. Output: build/re2-recomp-<version>-android-arm64.apk (the version
# from git describe).
#
# Needs what tools/build_android.sh needs, plus the project's .venv (capstone's Python part is
# packed from it). Downloads the pinned Termux packages (clang, lld, Python, capstone; about
# 75 MB) into build/termux the first time; TERMUX_DEBS names a folder that has them already
# (re3-recomp's build/termux/deb, say) to copy them from instead.
# Env: as build_android.sh (DEV_TOOLS, ANDROID_HOME, ...), JAVA_HOME, GRADLE; RE2_SIGNING, the
# release key's properties file (see android/app/build.gradle.kts). Without it the APK is signed
# with your debug key: fine for your own devices, but not for releases.
set -eu
HERE=$(cd "$(dirname "$0")/.." && (pwd -W 2>/dev/null || pwd))
DEV_TOOLS=${DEV_TOOLS:-$(cd ~ && (pwd -W 2>/dev/null || pwd))/dev-tools}
export DEV_TOOLS
ANDROID_HOME=${ANDROID_HOME:-$DEV_TOOLS/android-sdk}
NDK=${NDK:-$(ls -d "$ANDROID_HOME"/ndk/* | tail -1)}
PLMPEG=${PLMPEG:-$DEV_TOOLS/pl_mpeg}
JDK=${JAVA_HOME:-$(ls -d "$DEV_TOOLS"/jdk-17* | head -1)}
GRADLE=${GRADLE:-$(ls -d "$DEV_TOOLS"/gradle-*/bin/gradle | tail -1)}
PY="$HERE/.venv/Scripts/python.exe"; [ -x "$PY" ] || PY="$HERE/.venv/bin/python"

# the runtime (and SDL2), with pcrecomp's patches applied; no game code
RUNTIME_ONLY=1 sh "$HERE/tools/build_android.sh"
PCRECOMP=$(sh "$HERE/tools/pcrecomp.sh")
if [ -n "${TERMUX_DEBS:-}" ] && [ -d "$TERMUX_DEBS" ]; then
  mkdir -p "$HERE/build/termux/deb"
  for f in "$TERMUX_DEBS"/*.deb; do
    [ -f "$HERE/build/termux/deb/$(basename "$f")" ] || cp "$f" "$HERE/build/termux/deb/"
  done
fi
HERE="$HERE" PCRECOMP="$PCRECOMP" PLMPEG="$PLMPEG" TERMUX="$HERE/build/termux" \
  NDK_TC="$(ls -d "$NDK"/toolchains/llvm/prebuilt/* | head -1)" "$PY" "$HERE/tools/pack_ondevice.py"
if [ -n "${RE2_SIGNING:-}" ] && [ -f "$RE2_SIGNING" ]; then
  TASK=assembleRelease; OUT=release/app-release.apk
else
  echo "RE2_SIGNING not set: signing with the debug key (not for releases)" >&2
  TASK=assembleDebug; OUT=debug/app-debug.apk
fi
( cd "$HERE/android" && JAVA_HOME="$JDK" ANDROID_HOME="$ANDROID_HOME" "$GRADLE" --no-daemon -q -Pondevice=true clean $TASK )
APK="$HERE/build/re2-recomp-$(git -C "$HERE" describe --tags --always --dirty)-android-arm64.apk"
cp "$HERE/android/app/build/outputs/apk/$OUT" "$APK"
ls -la "$APK"
