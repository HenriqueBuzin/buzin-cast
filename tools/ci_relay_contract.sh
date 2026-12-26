#!/usr/bin/env bash
# Focused runtime diagnostic; never used as sealed matrix coverage evidence.
set -euo pipefail
out=build/relay-contract
mkdir -p "$out"
serial=emulator-5554
adb_command=(adb -s "$serial")
runner=com.buzincast.tv.test/androidx.test.runner.AndroidJUnitRunner
test_class=io.github.jqssun.airplay.MirrorRelayContractTest
trap '"${adb_command[@]}" logcat -d -t 1500 > "$out/logcat.txt" || true' EXIT
"${adb_command[@]}" wait-for-device
test "$("${adb_command[@]}" shell getprop ro.build.version.sdk | tr -d '\r')" = 25
"${adb_command[@]}" install -r -g app/build/outputs/apk/debug/app-debug.apk
"${adb_command[@]}" install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
timeout 900 "${adb_command[@]}" shell am instrument -w -r -e class "$test_class" "$runner" | tee "$out/instrumentation.txt"
PYTHONPATH=tools python3 - <<'PY'
from pathlib import Path
import re
from test_emulator import instrumentation_cases, RELAY_CONTRACT

source = Path("app/src/androidTest/kotlin/io/github/jqssun/airplay/MirrorRelayContractTest.kt")
transcript = Path("build/relay-contract/instrumentation.txt")
expected = {(RELAY_CONTRACT, name) for name in re.findall(r"@Test\s+fun\s+(\w+)\(", source.read_text())}
executed = instrumentation_cases(transcript.read_text())
assert expected and executed == expected, (
    f"Missing: {sorted(expected - executed)}; unexpected: {sorted(executed - expected)}"
)
print(f"PASS: {len(executed)} MirrorRelay contracts executed without skips or failures")
PY
