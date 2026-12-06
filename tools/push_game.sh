#!/bin/sh
# Copy the game files into the app's folder on the device without the setup screen: from a GOG
# folder already pushed to the device (default /sdcard/Download/RE2), copied as the app
# (run-as, which the debug build allows), so the game can write its saves and settings.
#   tools/push_game.sh [device folder]
# The app must be installed and started once (so its folder exists).
set -eu
export MSYS_NO_PATHCONV=1
DEV_TOOLS=${DEV_TOOLS:-$(cd ~ && (pwd -W 2>/dev/null || pwd))/dev-tools}
ANDROID_HOME=${ANDROID_HOME:-$DEV_TOOLS/android-sdk}
ADB=${ADB:-$ANDROID_HOME/platform-tools/adb.exe}
PKG=com.re2thor.game
SRC=${1:-/sdcard/Download/RE2}
D=/sdcard/Android/data/$PKG/files
$ADB shell "run-as $PKG sh -c 'mkdir -p $D && cd $SRC && for f in LeonU.exe ClaireU.exe Common Pl0 Pl1 Zmovie Gallery; do cp -r \$f $D/; done; [ -d $D/Saves ] || cp -r Saves $D/; ls $D; du -sh $D'"
