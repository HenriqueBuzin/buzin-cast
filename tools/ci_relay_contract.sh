#!/usr/bin/env bash
# Focused runtime diagnostic; never used as sealed matrix coverage evidence.
set -euo pipefail
out=build/android-contracts
mkdir -p "$out"
serial=emulator-5554
adb_command=(adb -s "$serial")
api=${CONTRACT_API:-25}
profile=${CONTRACT_PROFILE:-standard}
legacy=${CONTRACT_LEGACY:-false}
case "$api:$profile:$legacy" in
    25:standard:false|22:compat:true|31:graphics:false|32:graphics:false|37:latest:false) ;;
    *) echo "Unsupported focused contract platform: $api/$profile/$legacy" >&2; exit 1 ;;
esac
trap '"${adb_command[@]}" logcat -d -t 1500 > "$out/logcat.txt" || true' EXIT
"${adb_command[@]}" wait-for-device
observed_api=$("${adb_command[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
test "$observed_api" = "$api"
if [[ "$api" == 22 ]]; then
    source tools/ci_emulator_root.sh
    require_emulator_root "$serial" "$api"
    "${adb_command[@]}" shell id > "$out/root-identity.txt"
fi
build=app/build
if [[ "$legacy" == true ]]; then build=app/build-legacy-coverage; fi
app_apk="$build/outputs/apk/debug/app-debug.apk"
test_apk="$build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
printf 'api=%s\nprofile=%s\nlegacy=%s\n' "$observed_api" "$profile" "$legacy" > "$out/platform.txt"
sha256sum "$app_apk" "$test_apk" > "$out/apk-sha256.txt"
install_flags=(-r)
if (( api >= 23 )); then install_flags+=(-g); fi
"${adb_command[@]}" install "${install_flags[@]}" "$app_apk"
"${adb_command[@]}" install "${install_flags[@]}" "$test_apk"
"${adb_command[@]}" shell settings put secure immersive_mode_confirmations confirmed
"${adb_command[@]}" shell svc power stayon true
"${adb_command[@]}" shell input keyevent KEYCODE_WAKEUP
python3 tools/ci_android_contracts.py --serial "$serial" --output "$out" --profile "$profile"

# Retain the diagnostic's own raw profiles; these cannot be merged with the
# separately sealed APKs in the complete coverage matrix.
if [[ "$profile" == compat ]]; then
    mkdir -p "$out/coverage"
    for profile_name in android.ec native.profraw; do
        "${adb_command[@]}" exec-out run-as com.buzincast.tv cat "files/coverage/$profile_name" > "$out/coverage/$profile_name"
        test -s "$out/coverage/$profile_name"
    done
fi
