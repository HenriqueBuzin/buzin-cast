"""Run independent Android runtime diagnostics without claiming coverage acceptance."""
import argparse
import json
import re
import shlex
import subprocess
from pathlib import Path

from test_emulator import BASE, instrumentation_cases

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / "app/src/androidTest/kotlin/io/github/jqssun/airplay"
RUNNER = "com.buzincast.tv.test/androidx.test.runner.AndroidJUnitRunner"
# Full contract classes plus selected real SSDP and Cast V2 regressions from
# the larger receiver class. The four-edition sealed matrix still runs every test.
CONTRACTS = (
    ("MirrorRelayContractTest", None),
    ("RelayPlaybackContractTest", None),
    ("UsbMdnsContractTest", None),
    ("UsbMdnsResponderContractTest", None),
    ("PhotoTransferContractTest", None),
    ("PhotoViewerContractTest", None),
    ("ReceiverIntegrationTest", ("dlnaSsdp", "dlnaControl", "dlnaClosesAbandoned", "castV2")),
    ("DlnaControlBoundaryContractTest", None),
    ("CastCommandContractTest", None),
    ("VideoPipelineContractTest", ("pipelineLifecycle", "aFrameReceivedBeforeVideoSize", "aKnownWidthDoesNotRender")),
    ("GestureIndicatorContractTest", "audioMiniPlayerControlsNavigate"),
    ("SettingsScreenStateContractTest", "rebindingSettingsUpdates"),
    ("DecoderSelectorContractTest", None),
    ("NetworkRecoveryContractTest", None),
    ("NsdServiceManagerContractTest", None),
    ("ServiceAudioStateContractTest", ("queuedAirPlay", "relaySession", "authenticatedRelay",
                                      "relayTeardown", "localPlaybackClosesRelay", "relayRejectsPeers")),
)


# Independent diagnostic cohorts for platform-specific failures. These do
# not replace any method in the complete sealed Android matrix.
PROFILES = {
    "standard": CONTRACTS,
    "compat": (
        ("NativeAlacContractTest", None),
        ("NativeAudioContractTest", None),
        ("NativeOutputContractTest", None),
        ("DecoderSelectorContractTest", None),
        ("GestureIndicatorContractTest", "audioMiniPlayerControlsNavigate"),
        ("SettingsScreenStateContractTest", "rebindingSettingsUpdates"),
    ),
    "graphics": (
        ("VideoPipelineContractTest", None),
        ("GestureIndicatorContractTest", "audioMiniPlayerControlsNavigate"),
        ("SettingsScreenStateContractTest", "rebindingSettingsUpdates"),
        ("LogsScreenContractTest", None),
        ("MainActivityLifecycleContractTest", ("tappingVideo", "verticalVideoGestures",
            "approvalDialogAnswers", "remoteSeekAccumulates", "pendingVideoKeeps")),
        ("ToolsScreenStateContractTest", None),
        ("TvSidebarContractTest", None),
    ),
    "latest": (
        ("ReceiverIntegrationTest", "castV2"),
        ("GestureIndicatorContractTest", "audioMiniPlayerControlsNavigate"),
        ("SettingsScreenStateContractTest", "rebindingSettingsUpdates"),
    ),
}


def contract_selection(class_name, source, prefix=None):
    tests = re.findall(r"@Test\s+fun\s+(\w+)\(", source)
    assert len(tests) == len(set(tests)), f"Duplicate test names in {class_name}"
    if prefix is not None:
        prefixes = (prefix,) if isinstance(prefix, str) else prefix
        for requested in prefixes:
            assert requested and any(name.startswith(requested) for name in tests), (
                f"No selected test for {class_name}/{requested}"
            )
    selected = sorted(name for name in tests if prefix is None or name.startswith(prefix))
    assert selected, f"No selected test in {class_name}"
    qualified = BASE + class_name
    selector = qualified if prefix is None else ",".join(f"{qualified}#{name}" for name in selected)
    return selector, {(qualified, name) for name in selected}


def verify_contracts(expected, transcript):
    executed = instrumentation_cases(transcript)
    assert expected and executed == expected, (
        f"Missing: {sorted(expected - executed)}; unexpected: {sorted(executed - expected)}"
    )
    return len(executed)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--profile", choices=PROFILES, default="standard")
    args = parser.parse_args()
    assert re.fullmatch(r"emulator-\d+", args.serial), "Only an isolated emulator is allowed"
    args.output.mkdir(parents=True, exist_ok=True)
    results = []
    for class_name, prefix in PROFILES[args.profile]:
        selector, expected = contract_selection(class_name, (SOURCES / f"{class_name}.kt").read_text(), prefix)
        transcript = args.output / f"{class_name}.txt"
        command = ["adb", "-s", args.serial, "shell", "am", "instrument", "-w", "-r",
                   "-e", "class", shlex.quote(selector), RUNNER]
        entry = {"class": BASE + class_name, "expected": len(expected), "passed": False}
        try:
            with transcript.open("wb") as log:
                subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, timeout=900, check=True)
            entry["executed"] = verify_contracts(expected, transcript.read_text(errors="replace"))
            entry["passed"] = True
            print(f"PASS {class_name}: {entry['executed']} contracts without skips or failures", flush=True)
        except Exception as failure:
            entry["error"] = str(failure)
            print(f"FAIL {class_name}: {failure}", flush=True)
        results.append(entry)
        (args.output / "results.json").write_text(json.dumps(results, indent=2) + "\n")
    if not all(entry["passed"] for entry in results):
        raise SystemExit(1)
    print(f"PASS: {sum(entry['executed'] for entry in results)} focused Android contracts", flush=True)


if __name__ == "__main__":
    main()
