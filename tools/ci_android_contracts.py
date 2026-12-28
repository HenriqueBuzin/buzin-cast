"""Run independent Android runtime diagnostics without claiming coverage acceptance."""
import argparse
import hashlib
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
    ("MirrorCaptureContractTest", None),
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
    ("DisplayContractTest", None),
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
        ("NativeDnsContractTest", None),
        ("NetworkRecoveryContractTest", "realPlatformRegistration"),
        ("DisplayContractTest", None),
        ("DownloadPublicationContractTest", ("publicationCopiesExactBytes", "aLegacyDownloadKeeps",
                                              "missingAndUnwritableDestinations", "sourceRemovedDuringPublication")),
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


def collect_file(command, destination, timeout=45):
    """Capture bounded diagnostic evidence, treating missing output as a failure."""
    destination.parent.mkdir(parents=True, exist_ok=True)
    with destination.open("wb") as log:
        subprocess.run(command, stdout=log, stderr=subprocess.DEVNULL, check=True, timeout=timeout)
    if not destination.stat().st_size:
        raise ValueError(f"Empty evidence: {destination.name}")


def run_contract_group(serial, output, class_name, prefix, coverage=False):
    selector, expected = contract_selection(class_name, (SOURCES / f"{class_name}.kt").read_text(), prefix)
    transcript = output / f"{class_name}.txt"
    adb = ["adb", "-s", serial]
    run_as = ["run-as", "com.buzincast.tv"]
    profiles = ("android.ec", "native.profraw")
    command = adb + ["shell", "am", "instrument", "-w", "-r", "-e", "class", shlex.quote(selector), RUNNER]
    entry = {"class": BASE + class_name, "expected": len(expected), "passed": False}
    fresh = False
    try:
        if coverage:
            # Each instrumentation invocation creates an independent process.
            # Do not attribute a previous process's profile to this class.
            subprocess.run(adb + ["shell"] + run_as + ["rm", "-f"] +
                           [f"files/coverage/{name}" for name in profiles], check=True, timeout=45)
            fresh = True
        with transcript.open("wb") as log:
            subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, timeout=900, check=True)
        entry["executed"] = verify_contracts(expected, transcript.read_text(errors="replace"))
        entry["passed"] = True
    except Exception as failure:
        entry["error"] = str(failure)
    finally:
        # Retain per-class logcat before subsequent UI suites overwrite the
        # ring buffer. Diagnostics are not a substitute for a passing transcript.
        try:
            collect_file(adb + ["logcat", "-d", "-t", "12000"], output / f"{class_name}-logcat.txt")
        except Exception as failure:
            entry["logcat_error"] = str(failure)
        if coverage and fresh:
            entry["profiles"] = {}
            entry["profile_sha256"] = {}
            for name in profiles:
                destination = output / "coverage" / f"{class_name}-{name}"
                try:
                    collect_file(adb + ["exec-out"] + run_as + ["cat", f"files/coverage/{name}"], destination)
                    entry["profiles"][name] = destination.stat().st_size
                    entry["profile_sha256"][name] = hashlib.sha256(destination.read_bytes()).hexdigest()
                except Exception as failure:
                    entry.setdefault("profile_errors", {})[name] = str(failure)
                    entry["passed"] = False
    if entry["passed"]:
        print(f"PASS {class_name}: {entry['executed']} contracts without skips or failures", flush=True)
    else:
        print(f"FAIL {class_name}: {entry.get('error', entry.get('profile_errors'))}", flush=True)
    return entry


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
        results.append(run_contract_group(args.serial, args.output, class_name, prefix,
                                          coverage=args.profile == "compat"))
        (args.output / "results.json").write_text(json.dumps(results, indent=2) + "\n")
    if not all(entry["passed"] for entry in results):
        raise SystemExit(1)
    print(f"PASS: {sum(entry['executed'] for entry in results)} focused Android contracts", flush=True)


if __name__ == "__main__":
    main()
