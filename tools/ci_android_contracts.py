"""Run independent Android runtime diagnostics without claiming coverage acceptance."""
import argparse
import hashlib
import json
import re
import shlex
import subprocess
from pathlib import Path

from test_emulator import BASE, instrumentation_cases
from run_android_coverage import VARIANTS, coverage_subprocess_environment, regional_debug_assets, run_gradle_build

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / "app/src/androidTest/kotlin/io/github/jqssun/airplay"
# Keep the same real receiver, gesture and playback edge cases in both
# application families. Whole-class profiles already include these methods.
SERVICE_EDGES = ("boundMedia3PlayerConfirms", "rejectedActivityLaunchKeeps",
                 "missingMediaAdaptersKeep", "notificationTracksPinAudio")
GESTURE_EDGES = (
    ("GestureDetectorContractTest", "anchoredPinchConsumesOnly"),
    ("GestureStateContractTest", ("systemVolumeBroadcastUpdates", "windowBrightnessAcceptsBoth")),
)
# Full contract classes plus selected real SSDP and Cast V2 regressions from
# the larger receiver class. The four-edition sealed matrix still runs every test.
CONTRACTS = (
    ("CalibrationActivityContractTest", None),
    ("MirrorRelayContractTest", None),
    ("MirrorCaptureContractTest", None),
    ("RelayPlaybackContractTest", None),
    ("UsbMdnsContractTest", None),
    ("UsbMdnsResponderContractTest", None),
    ("PhotoTransferContractTest", None),
    ("PhotoViewerContractTest", None),
    *GESTURE_EDGES,
    ("MainScreenStateContractTest", ("compactWelcomeHeaderStacks", "fullscreenMirrorShowsLiveDebug", "senderVolumeFinishesCancelled", "ordinaryMirrorControlsRoutePip", "ordinaryOverviewUpdates",
                                    "aboutOpensLocalLicenses", "aboutOnAnOrdinaryScreen")),
    ("AppearanceThemeContractTest", None),
    ("MainActivityLifecycleContractTest", ("senderVolumeInterfaceSendsDacp", "videoSpeedSelectorControlsTheRealPlayer", "visiblePlayerTransportControls", "visiblePlayerDownload", "approvalDialogAnswers")),
    ("BrandLaunchContractTest", "signalKeepsItsRings"),
    ("PreferenceContractTest", None),
    ("ReceiverIntegrationTest", ("dlnaSsdp", "dlnaControl", "dlnaClosesAbandoned", "castV2",
        "fcastPendingApproval", "fcastPlaybackControlsEnforce", "fcastIdleListener", "fcastWriteWatchdog", "fcastErrorBackpressure")),
    ("DlnaControlBoundaryContractTest", None),
    ("DownloadPublicationContractTest", "failedCancellationStillDeletesTheActualExport"),
    ("CastCommandContractTest", None),
    ("VideoPipelineContractTest", ("pipelineLifecycle", "aFailedEglStartup", "aFrameReceivedBeforeVideoSize", "aKnownWidthDoesNotRender")),
    ("GestureIndicatorContractTest", ("constrainedDoubleTapIndicator", "audioMiniPlayerControlsNavigate", "audioProgressUpdates", "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable")),
    ("SettingsScreenStateContractTest", ("rebindingSettingsUpdates", "audioDelayTouchSavesTheReleasedValue", "adaptiveAudioBufferTouchPersists")),
    ("ToolsScreenStateContractTest", ("relayTvFormKeeps", "relayTvFormRepeated", "recordingPolicyMatchesEdition", "systemMirroringLaunchError")),
    ("DecoderSelectorContractTest", None),
    ("ExperienceProfilesContractTest", None),
    ("NetworkRecoveryContractTest", None),
    ("DisplayContractTest", None),
    ("NsdServiceManagerContractTest", None),
    ("ServiceAudioStateContractTest", ("queuedAirPlay", "relaySession", "authenticatedRelay",
                                      "relayTeardown", "localPlaybackClosesRelay", "relayRejectsPeers",
                                      "fcastSocketRejectsOccupiedScreens", "playbackErrorsOnlyReachTheCurrentFCastOwner", "boundServiceAppliesLiveAudioAndVideoPreferences", *SERVICE_EDGES)),
)


# Independent diagnostic cohorts for platform-specific failures. These do
# not replace any method in the complete sealed Android matrix.
PROFILES = {
    "standard": CONTRACTS,
    "compat": (
        ("CalibrationActivityContractTest", None),
        ("MirrorRelayContractTest", "senderStopsAndReportsBackpressure"),
        # Replay the entire class: the API22 service binding leak was first
        # observed after its seventeenth successful method, not in isolation.
        ("MainActivityLifecycleContractTest", None),
        ("NativeAlacContractTest", None),
        *GESTURE_EDGES,
        ("MainScreenStateContractTest", ("compactWelcomeHeaderStacks", "fullscreenMirrorShowsLiveDebug", "senderVolumeFinishesCancelled", "ordinaryMirrorControlsRoutePip", "ordinaryOverviewUpdates",
                                    "aboutOpensLocalLicenses", "aboutOnAnOrdinaryScreen")),
        ("AppearanceThemeContractTest", None),
        ("BrandLaunchContractTest", "signalKeepsItsRings"),
        ("PreferenceContractTest", None),
        ("PhotoViewerContractTest", "urlLessIntentsPreserve"),
        ("NativeDnsContractTest", None),
        ("NsdServiceManagerContractTest", "failedRegistrationDoesNotPrevent"),
        ("NetworkRecoveryContractTest", "realPlatformRegistration"),
        ("DisplayContractTest", None),
        ("DlnaControlBoundaryContractTest", ("controlListenerRetiresItsRealPort", "stopIsBoundedAndPreservesCallerInterrupt")),
        ("DownloadPublicationContractTest", ("failedCancellationStillDeletesTheActualExport", "publicationCopiesExactBytes", "aLegacyDownloadKeeps",
                                              "missingAndUnwritableDestinations", "sourceRemovedDuringPublication")),
        ("NativeAudioContractTest", None),
        ("NativeOutputContractTest", None),
        ("ReceiverIntegrationTest", ("castV2KeyManager", "castV2TlsHeartbeat", "castV2CloseDuringClientRegistration",
                                     "fcastPendingApprovalSurvives", "fcastPlaybackControlsEnforce",
                                     "castV2DeclinesAnUnapprovedSocket", "castV2TlsRejectsBusyAndInvalidLoads",
                                     "fcastErrorBackpressure", "dlnaSsdpReleasesItsSocket")),
        ("DecoderSelectorContractTest", None),
        ("ExperienceProfilesContractTest", ("unavailableAndNonVideo", "aMissingOrUnavailableAvc", "implicitProfileUses")),
        ("GestureIndicatorContractTest", ("constrainedDoubleTapIndicator", "audioMiniPlayerControlsNavigate", "audioProgressUpdates", "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable")),
        ("SettingsScreenStateContractTest", ("rebindingSettingsUpdates", "audioDelayTouchSavesTheReleasedValue", "adaptiveAudioBufferTouchPersists")),
        ("ToolsScreenStateContractTest", ("relayTvFormKeeps", "relayTvFormRepeated", "recordingPolicyMatchesEdition", "systemMirroringLaunchError")),
        ("ServiceAudioStateContractTest", ("fcastSocketRejectsOccupiedScreens", "playbackErrorsOnlyReachTheCurrentFCastOwner", "boundServiceAppliesLiveAudioAndVideoPreferences", *SERVICE_EDGES)),
    ),
    "graphics_legacy": (
        ("MainScreenStateContractTest", ("compactWelcomeHeaderStacks", "fullscreenMirrorShowsLiveDebug", "senderVolumeFinishesCancelled", "aboutOpensLocalLicenses", "aboutOnAnOrdinaryScreen")),
        ("AppearanceThemeContractTest", None),
        ("MainActivityLifecycleContractTest", ("visiblePlayerDownload", "pictureInPictureRoundTrip", "narrowVideoEntersPictureInPicture")),
        ("GestureIndicatorContractTest", "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable"),
        ("BrandLaunchContractTest", None),
        ("VideoPipelineContractTest", None),
        ("SettingsScreenStateContractTest", None),
        ("ToolsScreenStateContractTest", "systemMirroringLaunchError"),
    ),
    "graphics_receiver_recovery": (
        # DEAT/API29 failed after running earlier real receiver and EGL
        # methods; replay both whole classes with the non-DMA emulator path.
        ("ReceiverIntegrationTest", None),
        ("VideoPipelineContractTest", None),
        ("MainScreenStateContractTest", ("compactWelcomeHeaderStacks", "fullscreenMirrorShowsLiveDebug", "senderVolumeFinishesCancelled", "ordinaryMirrorControlsRoutePip", "ordinaryOverviewUpdates",
                                         "aboutOpensLocalLicenses", "aboutOnAnOrdinaryScreen")),
        ("AppearanceThemeContractTest", None),
        ("SettingsScreenStateContractTest", ("audioDelayTouchSavesTheReleasedValue", "adaptiveAudioBufferTouchPersists")),
    ),
    "legacy_player_recovery": (
        # Normal/API29 lost the whole emulator during this class in a sealed
        # run. Reproduce its entire player lifetime on the same API/GPU.
        ("AirPlayVideoPlayerContractTest", None),
        ("MainActivityLifecycleContractTest", ("visiblePlayerDownload", "pictureInPictureRoundTrip", "narrowVideoEntersPictureInPicture")),
        ("GestureIndicatorContractTest", "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable"),
        ("MainScreenStateContractTest", ("compactWelcomeHeaderStacks", "fullscreenMirrorShowsLiveDebug", "senderVolumeFinishesCancelled", "ordinaryMirrorControlsRoutePip", "ordinaryOverviewUpdates",
                                        "aboutOpensLocalLicenses", "aboutOnAnOrdinaryScreen")),
        ("AppearanceThemeContractTest", None),
        ("SettingsScreenStateContractTest", ("audioDelayTouchSavesTheReleasedValue", "adaptiveAudioBufferTouchPersists")),
    ),
    "touch": (
        ("MainScreenStateContractTest", ("compactWelcomeHeaderStacks", "fullscreenMirrorShowsLiveDebug", "senderVolumeFinishesCancelled", "ordinaryMirrorControlsRoutePip", "ordinaryOverviewUpdates",
                                    "aboutOpensLocalLicenses", "aboutOnAnOrdinaryScreen")),
        ("AppearanceThemeContractTest", None),
        ("MainActivityLifecycleContractTest", ("visiblePlayerDownload", "pictureInPictureRoundTrip", "narrowVideoEntersPictureInPicture")),
        ("GestureIndicatorContractTest", "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable"),
        ("PreferenceContractTest", ("observingARealWrite", "clearingPreferences")),
        ("ToolsScreenStateContractTest", ("relayTouchFormRejects", "relayTouchKeyboardMoves")),
        ("SettingsScreenStateContractTest", ("rebindingSettingsUpdates", "audioDelayTouchSavesTheReleasedValue", "adaptiveAudioBufferTouchPersists")),
    ),
    "graphics": (
        *GESTURE_EDGES,
        ("MainScreenStateContractTest", ("compactWelcomeHeaderStacks", "fullscreenMirrorShowsLiveDebug", "senderVolumeFinishesCancelled", "ordinaryMirrorControlsRoutePip", "ordinaryOverviewUpdates",
                                    "aboutOpensLocalLicenses", "aboutOnAnOrdinaryScreen")),
        ("DlnaControlBoundaryContractTest", ("controlListenerRetiresItsRealPort", "stopIsBoundedAndPreservesCallerInterrupt")),
        ("DownloadPublicationContractTest", "failedCancellationStillDeletesTheActualExport"),
        ("AppearanceThemeContractTest", None),
        ("VideoPipelineContractTest", None),
        ("GestureIndicatorContractTest", ("constrainedDoubleTapIndicator", "audioMiniPlayerControlsNavigate", "audioProgressUpdates", "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable")),
        ("SettingsScreenStateContractTest", ("rebindingSettingsUpdates", "audioDelayTouchSavesTheReleasedValue", "adaptiveAudioBufferTouchPersists")),
        ("LogsScreenContractTest", None),
        ("MainActivityLifecycleContractTest", ("tappingVideo", "verticalVideoGestures",
            "approvalDialogAnswers", "remoteSeekAccumulates", "pendingVideoKeeps", "senderVolumeInterfaceSendsDacp",
            "videoSpeedSelectorControlsTheRealPlayer", "visiblePlayerTransportControls", "visiblePlayerDownload", "narrowVideoEntersPictureInPicture", "pictureInPictureRoundTrip")),
        ("ToolsScreenStateContractTest", None),
        ("TvSidebarContractTest", None),
        ("ServiceAudioStateContractTest", ("fcastSocketRejectsOccupiedScreens", "playbackErrorsOnlyReachTheCurrentFCastOwner", "boundServiceAppliesLiveAudioAndVideoPreferences", *SERVICE_EDGES)),
    ),
    "media_recovery": (
        # Reproduce the full service-class lifetime: API35's decoder
        # allocations started stalling after earlier player retirements.
        ("ServiceAudioStateContractTest", None),
        ("MainScreenStateContractTest", ("compactWelcomeHeaderStacks", "fullscreenMirrorShowsLiveDebug", "senderVolumeFinishesCancelled", "ordinaryMirrorControlsRoutePip",
                                      "ordinaryOverviewUpdates", "aboutOpensLocalLicenses", "aboutOnAnOrdinaryScreen")),
        ("AppearanceThemeContractTest", None),
        ("SettingsScreenStateContractTest", ("audioDelayTouchSavesTheReleasedValue", "adaptiveAudioBufferTouchPersists")),
    ),
    "latest": (
        *GESTURE_EDGES,
        ("VideoPipelineContractTest", ("pipelineLifecycleRealEglAllocationFailures",
                                      "pipelineLifecycleClosingAnUnboundEglCore", "aFailedEglStartup")),
        ("MainActivityLifecycleContractTest", ("senderVolumeInterfaceSendsDacp", "videoSpeedSelectorControlsTheRealPlayer", "visiblePlayerTransportControls", "visiblePlayerDownload", "approvalDialogAnswers", "narrowVideoEntersPictureInPicture", "pictureInPictureRoundTrip")),
        ("MainScreenStateContractTest", ("compactWelcomeHeaderStacks", "fullscreenMirrorShowsLiveDebug", "senderVolumeFinishesCancelled", "ordinaryMirrorControlsRoutePip", "ordinaryOverviewUpdates",
                                    "aboutOpensLocalLicenses", "aboutOnAnOrdinaryScreen")),
        ("DlnaControlBoundaryContractTest", ("controlListenerRetiresItsRealPort", "stopIsBoundedAndPreservesCallerInterrupt")),
        ("DownloadPublicationContractTest", "failedCancellationStillDeletesTheActualExport"),
        ("AppearanceThemeContractTest", None),
        ("PreferenceContractTest", ("observingARealWrite", "clearingPreferences")),
        ("ReceiverIntegrationTest", ("castV2", "fcastPendingApproval", "fcastPlaybackControlsEnforce", "fcastIdleListener", "fcastErrorBackpressure")),
        ("GestureIndicatorContractTest", ("constrainedDoubleTapIndicator", "audioMiniPlayerControlsNavigate", "audioProgressUpdates", "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable")),
        ("SettingsScreenStateContractTest", ("rebindingSettingsUpdates", "audioDelayTouchSavesTheReleasedValue", "adaptiveAudioBufferTouchPersists")),
        ("ServiceAudioStateContractTest", ("fcastSocketRejectsOccupiedScreens", "playbackErrorsOnlyReachTheCurrentFCastOwner", "boundServiceAppliesLiveAudioAndVideoPreferences", *SERVICE_EDGES)),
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


def diagnostic_outcomes(expected, output):
    """Classify exact method identities, even after a failed or interrupted run.

    These are observed terminal statuses, not a replacement for verify_contracts.
    A duplicate, unexpected identity or malformed status invalidates the ledger.
    """
    fields = {}
    started = set()
    finished = {}
    for line in output.splitlines():
        for key in ("class", "test"):
            prefix = f"INSTRUMENTATION_STATUS: {key}="
            if line.startswith(prefix):
                if key in fields:
                    raise ValueError(f"Repeated instrumentation field: {key}")
                fields[key] = line.removeprefix(prefix)
        if not line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            continue
        case = (fields.get("class"), fields.get("test"))
        code = line.split(":", 1)[1].strip()
        fields.clear()
        if case not in expected:
            raise ValueError(f"Unexpected or missing instrumentation identity: {case}")
        if code == "1":
            if case in started or case in finished:
                raise ValueError(f"Duplicate instrumentation start: {case}")
            started.add(case)
        elif code in {"0", "-1", "-2", "-3", "-4"}:
            # AndroidJUnitRunner can report an ignored test without starting it.
            if case in finished or (case not in started and code != "-3"):
                raise ValueError(f"Unmatched or duplicate instrumentation completion: {case}")
            finished[case] = ("passed" if code == "0" else
                              "skipped" if code in {"-3", "-4"} else "failed")
        else:
            raise ValueError(f"Unknown instrumentation status: {code}")
    if fields:
        # A process can die halfway through a status bundle. The terminal
        # status is absent, so its test cannot be counted as completed.
        identity = (fields.get("class"), fields.get("test"))
        if all(identity) and identity not in expected:
            raise ValueError(f"Unexpected unfinished instrumentation identity: {identity}")
    outcomes = {key: [] for key in ("passed", "failed", "skipped", "incomplete", "not_run")}
    for case in sorted(expected):
        outcome = finished.get(case, "incomplete" if case in started else "not_run")
        outcomes[outcome].append("#".join(case))
    return outcomes


def diagnostic_summary(results):
    lines = ["**Focused Android method outcomes (not full coverage acceptance)**", "",
             "| Class | Selected | Passed | Failed | Skipped | Incomplete | Not run | Group verdict |",
             "|---|---:|---:|---:|---:|---:|---:|---|"]
    keys = ("passed", "failed", "skipped", "incomplete", "not_run")
    totals = dict.fromkeys(keys, 0)
    selected = 0
    unresolved = 0
    for entry in results:
        selected += entry["expected"]
        group = entry["class"].rsplit(".", 1)[-1]
        verdict = ("NOT RUN" if entry.get("state") == "not_run" else
                   "UNCONFIRMED" if entry.get("state") == "running" else
                   "PASS" if entry["passed"] else "FAIL")
        if "outcomes" not in entry:
            unresolved += entry["expected"]
            reason = "no finalized evidence" if entry.get("state") == "running" else "invalid evidence"
            lines.append(f"| {group} | {entry['expected']} | — | — | — | — | — | {verdict}: {reason} |")
            continue
        counts = [len(entry["outcomes"][key]) for key in keys]
        for key, count in zip(keys, counts):
            totals[key] += count
        lines.append(f"| {group} | {entry['expected']} | " +
                     " | ".join(map(str, counts)) + f" | {verdict} |")
    verdict = ("NOT RUN" if all(entry.get("state") == "not_run" for entry in results) else
               "PASS" if all(entry["passed"] for entry in results) else "FAIL")
    lines.append(f"| **Total** | {selected} | " +
                 " | ".join(str(totals[key]) for key in keys) +
                 f" | {verdict} |")
    if unresolved:
        lines.append(f"\n{unresolved} selected methods have invalid/unclassified evidence; they are not counted as passed.")
    lines.append("\nA group is green only after strict complete-transcript validation and, where required, fresh raw profiles. "
                 "Method terminal statuses in a failed group do not certify the group or permit a partial sealed replay.")
    return "\n".join(lines) + "\n"


def planned_results(suites):
    """Inventory the complete selected cohort without claiming any execution."""
    results = []
    for name, prefix in suites:
        _, expected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
        results.append({"class": BASE + name, "expected": len(expected), "passed": False,
                        "state": "not_run", "outcomes": diagnostic_outcomes(expected, "")})
    return results


def write_diagnostic_report(output, results):
    """Publish whole snapshots; never truncate the existing report on interruption."""
    output.mkdir(parents=True, exist_ok=True)
    for name, contents in (("results.json", json.dumps(results, indent=2) + "\n"),
                           ("summary.md", diagnostic_summary(results))):
        temporary = output / (name + ".tmp")
        temporary.write_text(contents)
        temporary.replace(output / name)


def variant_package(variant):
    return "com.buzincast.tv.deat" if VARIANTS[variant][1] else "com.buzincast.tv"


def focused_build_directory(root, variant):
    legacy, regional = VARIANTS[variant]
    suffix = ("-legacy" if legacy else "") + ("-nodownload" if regional else "") + ("-coverage" if legacy else "")
    return root / ("app/build" + suffix)


def focused_gradle_flags(root, variant):
    legacy, regional = VARIANTS[variant]
    flags = ["-PbuzinAbis=x86_64", f"-PbuzinLegacy={str(legacy).lower()}",
             f"-PbuzinNoDownload={str(regional).lower()}", f"-PbuzinCoverage={str(legacy).lower()}"]
    if regional:
        # Same public-key debug fixture as the sealed matrix; never use a
        # release key or an inherited external asset directory.
        flags.append("-PbuzinRegionalAppstoreAssets=" + str(regional_debug_assets(root)))
    return flags


def focused_build_environment():
    env = coverage_subprocess_environment()
    for name in ("buzinLegacy", "buzinNoDownload", "buzinRegionalAppstoreAssets", "buzinCoverage"):
        env.pop("ORG_GRADLE_PROJECT_" + name, None)
    return env


def compile_apks(output, variant, root=ROOT):
    output.mkdir(parents=True, exist_ok=True)
    command = ["bash", str(root / "gradlew"), *focused_gradle_flags(root, variant),
               ":app:assembleDebug", ":app:assembleDebugAndroidTest", "--console=plain"]
    run_gradle_build(command, output.resolve() / "build.log", cwd=root, env=focused_build_environment())


def collect_file(command, destination, timeout=45):
    """Capture bounded diagnostic evidence, treating missing output as a failure."""
    destination.parent.mkdir(parents=True, exist_ok=True)
    with destination.open("wb") as log:
        subprocess.run(command, stdout=log, stderr=subprocess.DEVNULL, check=True, timeout=timeout)
    if not destination.stat().st_size:
        raise ValueError(f"Empty evidence: {destination.name}")


def run_contract_group(serial, output, class_name, prefix, coverage=False, variant="normal"):
    selector, expected = contract_selection(class_name, (SOURCES / f"{class_name}.kt").read_text(), prefix)
    transcript = output / f"{class_name}.txt"
    adb = ["adb", "-s", serial]
    package = variant_package(variant)
    run_as = ["run-as", package]
    profiles = ("android.ec", "native.profraw")
    runner = package + ".test/androidx.test.runner.AndroidJUnitRunner"
    command = adb + ["shell", "am", "instrument", "-w", "-r", "-e", "class", shlex.quote(selector), runner]
    entry = {"class": BASE + class_name, "expected": len(expected), "passed": False}
    fresh = False
    transcript_started = False
    try:
        transcript.unlink(missing_ok=True)
        if coverage:
            # Each instrumentation invocation creates an independent process.
            # Do not attribute a previous process's profile to this class.
            subprocess.run(adb + ["shell"] + run_as + ["rm", "-f"] +
                           [f"files/coverage/{name}" for name in profiles], check=True, timeout=45)
            fresh = True
        with transcript.open("wb") as log:
            transcript_started = True
            subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, timeout=900, check=True)
        entry["executed"] = verify_contracts(expected, transcript.read_text(errors="replace"))
        entry["passed"] = True
    except Exception as failure:
        entry["error"] = str(failure)
    finally:
        try:
            entry["outcomes"] = diagnostic_outcomes(
                expected, transcript.read_text(errors="replace") if transcript_started else "")
        except (ValueError, OSError) as failure:
            entry["outcome_error"] = str(failure)
            entry["passed"] = False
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
    parser.add_argument("--variant", choices=VARIANTS)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--initialize-report", action="store_true",
                      help="Write the source-selected NOT RUN inventory without contacting an emulator")
    mode.add_argument("--compile-apks", action="store_true", help="Compile the selected debug edition and its test APK")
    args = parser.parse_args()
    assert re.fullmatch(r"emulator-\d+", args.serial), "Only an isolated emulator is allowed"
    variant = args.variant or ("compat" if args.profile == "compat" else "normal")
    if VARIANTS[variant][0] != (args.profile == "compat"):
        parser.error("Compatibility diagnostics require the matching legacy edition")
    if args.compile_apks:
        compile_apks(args.output, variant)
        return
    suites = PROFILES[args.profile]
    results = planned_results(suites)
    write_diagnostic_report(args.output, results)
    if args.initialize_report:
        print(f"Inventoried {sum(entry['expected'] for entry in results)} selected methods (NOT RUN)", flush=True)
        return
    for index, (class_name, prefix) in enumerate(suites):
        # An abrupt runner interruption must not label an active group as
        # never started, nor claim a terminal outcome with no evidence.
        results[index]["state"] = "running"
        results[index].pop("outcomes")
        write_diagnostic_report(args.output, results)
        results[index] = run_contract_group(args.serial, args.output, class_name, prefix,
                                            coverage=args.profile == "compat", variant=variant)
        write_diagnostic_report(args.output, results)
    if not all(entry["passed"] for entry in results):
        raise SystemExit(1)
    print(f"PASS: {sum(entry['executed'] for entry in results)} focused Android contracts", flush=True)


if __name__ == "__main__":
    main()
