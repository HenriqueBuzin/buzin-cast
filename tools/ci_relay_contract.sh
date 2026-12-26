#!/usr/bin/env bash
# Focused runtime diagnostic; never used as sealed matrix coverage evidence.
set -euo pipefail
out=build/android-contracts
mkdir -p "$out"
serial=emulator-5554
adb_command=(adb -s "$serial")
trap '"${adb_command[@]}" logcat -d -t 1500 > "$out/logcat.txt" || true' EXIT
"${adb_command[@]}" wait-for-device
test "$("${adb_command[@]}" shell getprop ro.build.version.sdk | tr -d '\r')" = 25
"${adb_command[@]}" install -r -g app/build/outputs/apk/debug/app-debug.apk
"${adb_command[@]}" install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"${adb_command[@]}" shell settings put secure immersive_mode_confirmations confirmed
"${adb_command[@]}" shell svc power stayon true
"${adb_command[@]}" shell input keyevent KEYCODE_WAKEUP
python3 tools/ci_android_contracts.py --serial "$serial" --output "$out"
