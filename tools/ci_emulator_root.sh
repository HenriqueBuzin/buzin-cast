#!/usr/bin/env bash
# Sourced only by isolated-emulator CI scripts.
require_emulator_root() {
    local serial=$1 api=$2 identity root_ready root_identity attempt
    if [[ ! "$serial" =~ ^emulator-[0-9]+$ || ( "$api" != 22 && "$api" != 25 ) ]]; then
        echo "Root is permitted only for disposable API22/API25 emulators" >&2
        return 1
    fi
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
        return 1
    fi
}
