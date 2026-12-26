#!/usr/bin/env bash
set -euo pipefail

variant=${VARIANT:?Specify a coverage variant}
api=${API:?Specify an Android API}
serial=emulator-5554
snapshot=$(python3 tools/ci_coverage.py locate --sealed build/ci-sealed --variant "$variant")
options=()

# API22 retains a virtual Ethernet link; the disposable image needs root to
# toggle it and API25 also needs root for its offline Wi-Fi commands.
if [[ "$api" == 22 || "$api" == 25 ]]; then
    adb -s "$serial" root
    adb -s "$serial" wait-for-device
    test "$(adb -s "$serial" shell id -u | tr -d '\r')" = 0
fi
if [[ "$api" == 22 ]]; then
    options+=(--legacy-offline)
fi

python3 tools/replay_android_coverage.py --serial "$serial" --snapshot "$snapshot" \
    --collect-only --instrumentation-timeout 3600 --output build/ci-replay "${options[@]}"
