#!/bin/sh
# Pull the running game's log and a screenshot of the Thor's top screen, without restarting it.
#   tools/snap.sh [--claire] [press-code...]
# Each press-code (Linux input key codes, as /data/local/tmp/press.sh takes them, e.g. 315 Start,
# 304 A) is pressed first, a second apart. Output: build/re2.log (claire.log), build/screen.png.
set -eu
export MSYS_NO_PATHCONV=1
HERE=$(cd "$(dirname "$0")/.." && (pwd -W 2>/dev/null || pwd))
DEV_TOOLS=${DEV_TOOLS:-$(cd ~ && (pwd -W 2>/dev/null || pwd))/dev-tools}
ADB=${ADB:-${ANDROID_HOME:-$DEV_TOOLS/android-sdk}/platform-tools/adb.exe}
D=/sdcard/Android/data/com.re2thor.game/files
TOP_DISPLAY=${TOP_DISPLAY:-4630946441858561667}
LOG=re2.log
[ "${1:-}" = --claire ] && { LOG=claire.log; shift; }
for code in "$@"; do $ADB shell sh /data/local/tmp/press.sh "$code"; sleep 1; done
$ADB shell cat $D/$LOG > "$HERE/build/$LOG" || true
$ADB exec-out screencap -p -d "$TOP_DISPLAY" > "$HERE/build/screen.png" || true
echo "alive: $($ADB shell pidof com.re2thor.game || echo no)"
