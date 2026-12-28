#!/usr/bin/env bash
# Replay the exact APKs produced by the legacy build. Separate reports prevent
# a passing UI smoke from being substituted for transport/export evidence.
set -euo pipefail
api="${1:?Usage: ci_legacy_preview.sh 17|22}"
[[ "$api" == 17 || "$api" == 22 ]] || exit 2
: "${ANDROID_HOME:?}" "${APK_BUILD:?}" "${PACKAGE:?}"
apk="$APK_BUILD/outputs/apk/debug/fireos-legacy-debug.apk"
test_apk="$APK_BUILD/outputs/apk/androidTest/debug/fireos-legacy-debug-androidTest.apk"
output="build/legacy-ci/api$api"
mkdir -p "$output"
adb="$ANDROID_HOME/platform-tools/adb"
aapt="$ANDROID_HOME/build-tools/37.0.0/aapt"
ui=(python3 tools/test_legacy_app.py --adb "$adb" --serial emulator-5554
    --device-sdk "$api" --aapt "$aapt" --apk "$apk" --package "$PACKAGE" --locales en)
gestures=(python3 tools/test_legacy_gestures.py --adb "$adb" --serial emulator-5554
          --device-sdk "$api" --apk "$apk" --test-apk "$test_apk" --package "$PACKAGE")
failed=()
run_case() {
    local scenario="$1"
    shift
    echo "::group::API $api - $scenario"
    if "$@" --output "$output/$scenario"; then
        echo "Passed API $api - $scenario"
    else
        failed+=("$scenario")
        echo "::error::Failed API $api - $scenario"
    fi
    echo "::endgroup::"
}
run_case about "${ui[@]}" --about-only
run_case appearance "${ui[@]}" --appearance-only
run_case tools "${ui[@]}" --tools-only
run_case settings "${ui[@]}" --settings-only
run_case discovery "${gestures[@]}" --discovery
run_case media_settings "${gestures[@]}" --media-settings
run_case hevc_transport "${gestures[@]}" --hevc-transport --ffprobe "$(command -v ffprobe)" --ffmpeg "$(command -v ffmpeg)"
run_case advertisement "${gestures[@]}" --advertisement
run_case orientation "${gestures[@]}" --orientation
run_case controls "${gestures[@]}" --controls
run_case metadata "${gestures[@]}" --metadata
run_case dlna "${gestures[@]}" --dlna
run_case fcast "${gestures[@]}" --fcast
run_case url_service "${gestures[@]}" --url-service
run_case native_url "${gestures[@]}" --native-url
run_case recording "${gestures[@]}" --recording --ffprobe "$(command -v ffprobe)"
run_case download "${gestures[@]}" --download --ffprobe "$(command -v ffprobe)" \
    --ffmpeg "$(command -v ffmpeg)" --download-case-timeout 180 --adb-timeout 1800
if (( ${#failed[@]} )); then
    printf 'Failed API %s scenarios: %s\n' "$api" "${failed[*]}" >&2
    exit 1
fi
