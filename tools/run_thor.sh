#!/bin/sh
# Build, package, install and start the game on the Thor, then pull its log and a screenshot.
#   tools/run_thor.sh [--no-build] [--claire] [seconds] [env-lines...]
#   e.g. tools/run_thor.sh 20 HLE_D3DTRACE=1
# The game files must already be in /sdcard/Android/data/com.re2thor.game/files (the app's setup
# screen copies them there, or tools/push_game.sh).
# Installing over a running copy of this app restarts its game; other apps are not touched.
set -eu
export MSYS_NO_PATHCONV=1
HERE=$(cd "$(dirname "$0")/.." && (pwd -W 2>/dev/null || pwd))
# DEV_TOOLS: default dev-tools in your home folder; ANDROID_HOME, ADB, JAVA_HOME, GRADLE override
DEV_TOOLS=${DEV_TOOLS:-$(cd ~ && (pwd -W 2>/dev/null || pwd))/dev-tools}
export DEV_TOOLS
ANDROID_HOME=${ANDROID_HOME:-$DEV_TOOLS/android-sdk}
ADB=${ADB:-$ANDROID_HOME/platform-tools/adb.exe}
JDK=${JAVA_HOME:-$(ls -d "$DEV_TOOLS"/jdk-17* | head -1)}
GRADLE=${GRADLE:-$(ls -d "$DEV_TOOLS"/gradle-*/bin/gradle | tail -1)}
PKG=com.re2thor.game
D=/sdcard/Android/data/$PKG/files
TOP_DISPLAY=${TOP_DISPLAY:-4630946441858561667}   # the Thor's top screen, for screencap -d
BUILD=1; EXE=LeonU.exe; LOG=re2.log
while [ $# -gt 0 ]; do
  case "$1" in
    --no-build) BUILD=0; shift;;
    --claire) EXE=ClaireU.exe; LOG=claire.log; shift;;
    *) break;;
  esac
done
WAIT=${1:-15}; [ $# -gt 0 ] && shift
if [ $BUILD = 1 ]; then
  sh "$HERE/tools/build_android.sh" > "$HERE/build/native.log" 2>&1 || { tail -20 "$HERE/build/native.log"; exit 1; }
  ( cd "$HERE/android" && JAVA_HOME="$JDK" ANDROID_HOME="$ANDROID_HOME" \
    "$GRADLE" --no-daemon --console=plain -q assembleDebug > "$HERE/build/gradle.log" 2>&1 ) \
    || { grep -A8 "went wrong" "$HERE/build/gradle.log"; exit 1; }
  $ADB shell am force-stop $PKG
  $ADB install -r "$HERE/android/app/build/outputs/apk/debug/app-debug.apk" > /dev/null
fi
$ADB shell am force-stop $PKG
: > "$HERE/build/re2.env"
for kv in "$@"; do echo "$kv" >> "$HERE/build/re2.env"; done
# re2.env written as the app (run-as: the debug build allows it), so the app can replace it later
$ADB shell "run-as $PKG sh -c 'cat > $D/re2.env'" < "$HERE/build/re2.env"
$ADB logcat -c
$ADB shell am start -n $PKG/.GameActivity --es exe $EXE > /dev/null
sleep "$WAIT"
$ADB shell cat $D/$LOG > "$HERE/build/$LOG" || true
$ADB logcat -d > "$HERE/build/logcat.txt" || true
$ADB exec-out screencap -p -d "$TOP_DISPLAY" > "$HERE/build/screen.png" || true
echo "alive: $($ADB shell pidof $PKG || echo no)"
wc -l < "$HERE/build/$LOG"
