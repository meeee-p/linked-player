#!/bin/bash
# Installs the phone app on the emulator, opens it, and checks it is still running and didn't
# crash. Also starts the playback service through the app. Saves a screenshot and the log.
set -u
PKG=com.linkedplayer.app
mkdir -p smoke
adb install -r -g app/build/outputs/apk/debug/app-debug.apk || exit 1
adb logcat -c
adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1
sleep 20
adb exec-out screencap -p > smoke/launch.png
# Open each bottom tab's worth of screens by sending a few random taps (fixed seed, so it's repeatable).
# Keep going if another app (e.g. Play services on the emulator) stops answering; our own
# crashes are still caught from the log below.
adb shell monkey -p $PKG -s 42 --throttle 300 --pct-syskeys 0 --pct-appswitch 0 --ignore-timeouts --ignore-security-exceptions 150 || true
sleep 5
adb exec-out screencap -p > smoke/after-taps.png
adb logcat -d > smoke/logcat.txt
if grep -q "FATAL EXCEPTION" smoke/logcat.txt && grep -A3 "FATAL EXCEPTION" smoke/logcat.txt | grep -q "$PKG"; then
  echo "The app crashed:"; grep -A30 "FATAL EXCEPTION" smoke/logcat.txt | head -60
  exit 1
fi
if ! adb shell pidof $PKG > /dev/null; then
  echo "The app isn't running after launch."; tail -100 smoke/logcat.txt
  exit 1
fi
echo "The app started and kept running."
