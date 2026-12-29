#!/usr/bin/env bash
# Focused runtime diagnostic; never used as sealed matrix coverage evidence.
set -euo pipefail
api=${CONTRACT_API:-25}
profile=${CONTRACT_PROFILE:-standard}
legacy=${CONTRACT_LEGACY:-false}
variant=${CONTRACT_VARIANT:-normal}
if [[ -z "${CONTRACT_VARIANT:-}" && "$legacy" == true ]]; then variant=compat; fi
case "$api:$profile:$legacy:$variant" in
    25:standard:false:normal|22:compat:true:compat|28:graphics_legacy:false:normal|29:graphics_receiver_recovery:false:deat|29:legacy_player_recovery:false:normal|30:touch:false:normal|31:graphics:false:normal|32:graphics:false:normal|35:media_recovery:false:normal|37:latest:false:normal|37:latest:false:deat|32:graphics:false:deat|22:compat:true:compat-deat) ;;
    *) echo "Unsupported focused contract platform: $api/$profile/$legacy/$variant" >&2; exit 1 ;;
esac
# Check the matrix tuple before installing the SDK or starting an emulator.
# The normal execution path repeats the exact same validation.
if [[ "${1:-}" == --validate-platform && "$#" == 1 ]]; then
    printf 'Validated focused contract platform: %s/%s/%s/%s\n' "$api" "$profile" "$legacy" "$variant"
    exit 0
fi
if (( $# != 0 )); then
    echo "Usage: $0 [--validate-platform]" >&2
    exit 2
fi
out=build/android-contracts
mkdir -p "$out"
serial=emulator-5554
adb_command=(adb -s "$serial")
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
package=com.buzincast.tv
if [[ "$legacy" == true ]]; then build+=-legacy; fi
if [[ "$variant" == deat || "$variant" == compat-deat ]]; then
    build+=-nodownload
    package+=.deat
fi
if [[ "$legacy" == true ]]; then build+=-coverage; fi
app_apk="$build/outputs/apk/debug/app-debug.apk"
test_apk="$build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
printf 'api=%s\nprofile=%s\nlegacy=%s\nvariant=%s\n' "$observed_api" "$profile" "$legacy" "$variant" > "$out/platform.txt"
sha256sum "$app_apk" "$test_apk" > "$out/apk-sha256.txt"
if [[ "$profile" == compat ]]; then
    python3 tools/ci_contract_report.py record --output "$out" --variant "$variant"
fi
install_flags=(-r)
if (( api >= 23 )); then install_flags+=(-g); fi
"${adb_command[@]}" install "${install_flags[@]}" "$app_apk"
"${adb_command[@]}" install "${install_flags[@]}" "$test_apk"
# Refuse a successfully installed but wrong-edition instrumentation package.
"${adb_command[@]}" shell pm list instrumentation | tr -d '\r' > "$out/installed-instrumentation.txt"
grep -Fx "instrumentation:$package.test/androidx.test.runner.AndroidJUnitRunner (target=$package)" "$out/installed-instrumentation.txt"
"${adb_command[@]}" shell settings put secure immersive_mode_confirmations confirmed
"${adb_command[@]}" shell svc power stayon true
"${adb_command[@]}" shell input keyevent KEYCODE_WAKEUP
# The runner preserves a separate raw JVM/native checkpoint for each compat
# class before the next instrumentation invocation, including failed classes
# where available. The files remain diagnostic-only.
python3 tools/ci_android_contracts.py --serial "$serial" --output "$out" --profile "$profile" --variant "$variant"
