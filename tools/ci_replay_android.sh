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
    # Android 5.1 toolbox id does not implement the modern -u flag.
    # Check the real shell UID, not the text printed by adb root, and
    # allow bounded reconnects while the daemon is restarting.
    root_ready=false
    root_identity='^uid=0(\([^)]*\))?([[:space:]]|$)'
    for attempt in {1..10}; do
        if identity=$(adb -s "$serial" shell id 2>/dev/null) &&
            [[ "${identity//$'\r'/}" =~ $root_identity ]]; then
            root_ready=true
            break
        fi
        sleep 1
    done
    if [[ "$root_ready" != true ]]; then
        echo "Disposable API $api emulator did not provide a root shell (id: ${identity:-unavailable})" >&2
        exit 1
    fi
fi
if [[ "$api" == 22 ]]; then
    options+=(--legacy-offline)
fi

python3 tools/replay_android_coverage.py --serial "$serial" --snapshot "$snapshot" \
    --collect-only --instrumentation-timeout 3600 --output build/ci-replay "${options[@]}"
