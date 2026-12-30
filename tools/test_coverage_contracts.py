import json
import os
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from ci_android_contracts import (BASE, CONTRACTS, PROFILES, SOURCES, contract_selection,
                                  diagnostic_outcomes, diagnostic_summary, main, planned_results,
                                  run_contract_group, verify_contracts, compile_apks, focused_build_directory,
                                  variant_package)


def transcript(*cases):
    lines = []
    for class_name, method in cases:
        for code in (1, 0):
            lines.extend([f"INSTRUMENTATION_STATUS: class={class_name}",
                          f"INSTRUMENTATION_STATUS: test={method}",
                          f"INSTRUMENTATION_STATUS_CODE: {code}"])
    lines.append(f"OK ({len(cases)} tests)")
    return "\n".join(lines)


class FocusedContractTests(unittest.TestCase):
    def test_selection_tracks_every_source_method_and_limits_large_receiver_class(self):
        for class_name, prefix in CONTRACTS:
            selector, expected = contract_selection(class_name, (SOURCES / f"{class_name}.kt").read_text(), prefix)
            self.assertTrue(expected)
            if prefix is None:
                self.assertEqual(selector, BASE + class_name)
            else:
                self.assertTrue(all(test.startswith(prefix) for _, test in expected))
                self.assertEqual(set(selector.split(",")), {f"{cls}#{test}" for cls, test in expected})

    def test_platform_profiles_run_real_source_methods_without_duplicate_suites(self):
        for profile, suites in PROFILES.items():
            with self.subTest(profile=profile):
                self.assertTrue(suites)
                all_methods = set()
                for class_name, prefix in suites:
                    _, expected = contract_selection(class_name, (SOURCES / f"{class_name}.kt").read_text(), prefix)
                    self.assertFalse(all_methods & expected)
                    all_methods.update(expected)
                self.assertTrue(all_methods)
        self.assertEqual(CONTRACTS, PROFILES["standard"])
        self.assertIn(("VideoPipelineContractTest", None), PROFILES["graphics"])
        self.assertIn(("NativeAlacContractTest", None), PROFILES["compat"])
        self.assertIn(("ReceiverIntegrationTest", ("castV2", "fcastPendingApproval", "fcastPlaybackControlsEnforce", "fcastIdleListener", "fcastErrorBackpressure")), PROFILES["latest"])
        for profile in ("standard", "latest"):
            with self.subTest(profile=profile):
                receiver_prefix = next(prefix for name, prefix in PROFILES[profile] if name == "ReceiverIntegrationTest")
                _, selected = contract_selection("ReceiverIntegrationTest",
                    (SOURCES / "ReceiverIntegrationTest.kt").read_text(), receiver_prefix)
                self.assertIn((BASE + "ReceiverIntegrationTest",
                    "fcastPendingApprovalNeverReceivesStatusOrPlaybackErrorsBeforeHandshake"), selected)
                self.assertIn((BASE + "ReceiverIntegrationTest",
                    "fcastIdleListenerAcceptsAfterTimeoutAndReleasesItsPortOnShutdown"), selected)

    def test_gestures_and_service_transitions_replay_on_all_current_editions(self):
        for profile in ("standard", "compat", "graphics", "latest"):
            for name, methods in (
                ("GestureDetectorContractTest", ["anchoredPinchConsumesOnlyTheFingerThatMovedAndReleasesOnce"]),
                ("GestureStateContractTest", ["windowBrightnessAcceptsBothLimitsAndFallsBackForOutOfRangeOverrides",
                                              "systemVolumeBroadcastUpdatesOnlyWhileTheGestureControlIsMounted"]),
                ("ServiceAudioStateContractTest", ["boundMedia3PlayerConfirmsCommandsWithTheCurrentSender",
                                                   "rejectedActivityLaunchKeepsApprovalPendingAndReportsThePhotoFailure",
                                                   "missingMediaAdaptersKeepAudioStateAndConnectionCleanupWorking",
                                                   "notificationTracksPinAudioAndRecordingWithWorkingStopAction"]),
            ):
                with self.subTest(profile=profile, name=name):
                    prefix = dict(PROFILES[profile])[name]
                    _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                    for method in methods:
                        self.assertIn((BASE + name, method), selected)

    def test_pending_registration_and_nonfinite_controls_run_on_both_receiver_families(self):
        name = "ReceiverIntegrationTest"
        for profile in ("standard", "compat", "graphics_receiver_recovery", "latest"):
            with self.subTest(profile=profile):
                prefix = dict(PROFILES[profile])[name]
                _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                for method in ("castV2CloseDuringClientRegistrationHonorsBothInterruptionAndTimeout",
                               "fcastPendingApprovalSurvivesInterruptedJoinWithoutAdmittingThePeer",
                               "fcastPlaybackControlsEnforceTheirInclusiveNumericLimits"):
                    self.assertIn((BASE + name, method), selected)

    def test_real_egl_and_device_capability_boundary_methods_stay_in_focused_profiles(self):
        for profile in ("standard", "graphics", "graphics_legacy", "latest"):
            prefix = next(prefix for name, prefix in PROFILES[profile] if name == "VideoPipelineContractTest")
            _, selected = contract_selection("VideoPipelineContractTest",
                (SOURCES / "VideoPipelineContractTest.kt").read_text(), prefix)
            for method in ("pipelineLifecycleRealEglAllocationFailuresRetireAndPermitAPixelProducingRetry",
                           "pipelineLifecycleClosingAnUnboundEglCorePreservesTheCurrentContext",
                           "aFailedEglStartupCanBeRetriedWithoutKeepingAnInputSurface"):
                self.assertIn((BASE + "VideoPipelineContractTest", method), selected)
        for profile in ("standard", "compat"):
            prefix = next(prefix for name, prefix in PROFILES[profile] if name == "ExperienceProfilesContractTest")
            _, selected = contract_selection("ExperienceProfilesContractTest",
                (SOURCES / "ExperienceProfilesContractTest.kt").read_text(), prefix)
            self.assertIn((BASE + "ExperienceProfilesContractTest",
                "unavailableAndNonVideoCapabilityEntriesDoNotHideARealAvcDecoder"), selected)

    def test_volume_and_photo_lifecycle_methods_stay_in_both_platform_profiles(self):
        for profile in ("standard", "compat"):
            for class_name, method in (
                ("GestureStateContractTest", "systemVolumeBroadcastUpdatesOnlyWhileTheGestureControlIsMounted"),
                ("PhotoViewerContractTest", "urlLessIntentsPreserveThePhotoAndClosingStopsAnActiveSlideshow"),
            ):
                prefix = next(prefix for name, prefix in PROFILES[profile] if name == class_name)
                _, selected = contract_selection(class_name,
                    (SOURCES / f"{class_name}.kt").read_text(), prefix)
                self.assertIn((BASE + class_name, method), selected)

    def test_sender_volume_gestures_and_disabled_remote_input_run_on_all_profiles(self):
        for profile, suites in PROFILES.items():
            with self.subTest(profile=profile):
                prefix = next(prefix for name, prefix in suites if name == "MainScreenStateContractTest")
                _, selected = contract_selection("MainScreenStateContractTest",
                    (SOURCES / "MainScreenStateContractTest.kt").read_text(), prefix)
                expected = {(BASE + "MainScreenStateContractTest",
                    method) for method in (
                    "compactWelcomeHeaderStacksThenRealignsWithTheRunningReceiver",
                    "fullscreenMirrorShowsLiveDebugMeasurementsOnlyWhileEnabled",
                    "senderVolumeFinishesCancelledGestureAndRejectsDisabledInput",
                    "aboutOpensLocalLicensesAndKeepsTheDialogWhenNoBrowserIsInstalled",
                    "aboutOnAnOrdinaryScreenShowsTheBuildVersionAndDismissesWithBack")}
                if profile != "graphics_legacy":
                    expected.update({
                        (BASE + "MainScreenStateContractTest",
                         "ordinaryMirrorControlsRoutePipAndFullscreenWithoutChangingTheReceiver"),
                        (BASE + "MainScreenStateContractTest",
                         "ordinaryOverviewUpdatesWhenTheReceiverStartsConnectsAndStops"),
                    })
                self.assertEqual(expected, selected)

    def test_real_main_activity_sender_volume_reaches_loopback_across_receiver_profiles(self):
        for profile in ("standard", "compat", "graphics", "latest"):
            with self.subTest(profile=profile):
                prefix = next(prefix for name, prefix in PROFILES[profile]
                              if name == "MainActivityLifecycleContractTest")
                _, selected = contract_selection("MainActivityLifecycleContractTest",
                    (SOURCES / "MainActivityLifecycleContractTest.kt").read_text(), prefix)
                self.assertIn((BASE + "MainActivityLifecycleContractTest",
                    "senderVolumeInterfaceSendsDacpAndReconcilesWithRealFeedback"), selected)
                self.assertIn((BASE + "MainActivityLifecycleContractTest",
                    "videoSpeedSelectorControlsTheRealPlayerAndDoesNotLeakIntoItsReplacement"), selected)
                self.assertIn((BASE + "MainActivityLifecycleContractTest",
                    "approvalDialogAnswersTheBoundReceiverAndTreatsBackAsDenial"), selected)

    def test_real_visible_transport_controls_are_checked_on_all_receiver_editions(self):
        name = "MainActivityLifecycleContractTest"
        method = "visiblePlayerTransportControlsTogglePlaybackSeekAndCloseTheOwnedSession"
        for profile in ("standard", "compat", "graphics", "latest"):
            with self.subTest(profile=profile):
                prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                self.assertIn((BASE + name, method), selected)

    def test_real_player_download_start_cancel_and_edition_policy_run_in_current_profiles(self):
        name = "MainActivityLifecycleContractTest"
        method = "visiblePlayerDownloadStartsAndCancelsOnlyInTheDownloadEdition"
        for profile in ("standard", "compat", "graphics", "latest"):
            with self.subTest(profile=profile):
                prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                self.assertIn((BASE + name, method), selected)

    def test_tls_cast_media_recovery_runs_on_both_android_receiver_profiles(self):
        name = "ReceiverIntegrationTest"
        method = "castV2TlsRejectsBusyAndInvalidLoadsThenRecoversOnTheSameTransport"
        for profile in ("standard", "compat", "latest"):
            with self.subTest(profile=profile):
                prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                self.assertIn((BASE + name, method), selected)

    def test_real_fcast_socket_and_service_ownership_contract_runs_on_all_editions(self):
        name = "ServiceAudioStateContractTest"
        for profile in ("standard", "compat", "graphics", "latest"):
            with self.subTest(profile=profile):
                prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                self.assertIn((BASE + name, "fcastSocketRejectsOccupiedScreensAndRecoversRealPlayback"), selected)

    def test_deat_api29_replays_complete_receiver_and_video_classes_instead_of_isolated_methods(self):
        suites = PROFILES["graphics_receiver_recovery"]
        names = [name for name, _ in suites]
        self.assertLess(names.index("ReceiverIntegrationTest"), names.index("VideoPipelineContractTest"))
        for name, method in (
                ("ReceiverIntegrationTest", "dlnaSsdpReleasesItsSocketIfSchedulerAllocationOrInitialSchedulingFails"),
                ("ReceiverIntegrationTest", "fcastErrorBackpressureClosesOnlyTheOverloadedClientAndDrainsItsQueue"),
                ("VideoPipelineContractTest", "pipelineLifecycleEglWindowPublishesSuccessiveColorsToGpuConsumer")):
            self.assertIn((name, None), suites)
            _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text())
            self.assertIn((BASE + name, method), selected)

    def test_real_ssdp_fault_cleanup_and_recovery_selected_on_current_variants(self):
        name = "ReceiverIntegrationTest"
        method = "dlnaSsdpReleasesItsSocketIfSchedulerAllocationOrInitialSchedulingFails"
        for profile in ("standard", "compat", "graphics_receiver_recovery"):
            with self.subTest(profile=profile):
                prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                self.assertIn((BASE + name, method), selected)

    def test_api35_media_recovery_keeps_entire_service_class_including_prior_sessions(self):
        name = "ServiceAudioStateContractTest"
        self.assertIn((name, None), PROFILES["media_recovery"])
        _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text())
        self.assertIn((BASE + name, "mediaSessionRoutesAudioAndVideoToTheirCurrentOwners"), selected)
        self.assertIn((BASE + name, "fcastSocketRejectsOccupiedScreensAndRecoversRealPlayback"), selected)
        self.assertIn((BASE + name, "boundServiceAppliesLiveAudioAndVideoPreferencesAndRestoresThem"), selected)

    def test_bound_service_live_preference_contract_runs_on_all_current_editions(self):
        name = "ServiceAudioStateContractTest"
        method = "boundServiceAppliesLiveAudioAndVideoPreferencesAndRestoresThem"
        for profile in ("standard", "compat", "graphics", "latest"):
            with self.subTest(profile=profile):
                prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                self.assertIn((BASE + name, method), selected)

    def test_real_audio_progress_transport_and_toolbar_contracts_run_on_receiver_profiles(self):
        for profile in ("standard", "compat", "graphics", "latest"):
            with self.subTest(profile=profile):
                name = "GestureIndicatorContractTest"
                prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                self.assertEqual({
                    (BASE + name, "constrainedDoubleTapIndicatorLeavesDefaultGestureInfoVisibleAfterExpiry"),
                    (BASE + name, "audioProgressUpdatesThePlayerOnlyWhenThereIsSeekableMedia"),
                    (BASE + name, "audioMiniPlayerControlsNavigateTheRealPlaylistWithoutOpeningTheRow"),
                    (BASE + name, "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable"),
                }, selected)

    def test_android_30_focused_profile_keeps_the_real_form_and_keyboard_contracts(self):
        prefix = next(prefix for name, prefix in PROFILES["touch"]
                      if name == "ToolsScreenStateContractTest")
        _, selected = contract_selection("ToolsScreenStateContractTest",
            (SOURCES / "ToolsScreenStateContractTest.kt").read_text(), prefix)
        self.assertEqual({
            (BASE + "ToolsScreenStateContractTest", "relayTouchFormRejectsInvalidPortAndSubmitsValidTarget"),
            (BASE + "ToolsScreenStateContractTest", "relayTouchKeyboardMovesThroughFieldsAndOnlySubmitsAValidTarget"),
        }, selected)

    def test_preference_reset_and_registration_contracts_cover_keyed_and_null_events(self):
        for profile in ("standard", "compat", "touch", "latest"):
            prefix = next(prefix for name, prefix in PROFILES[profile] if name == "PreferenceContractTest")
            _, selected = contract_selection("PreferenceContractTest",
                (SOURCES / "PreferenceContractTest.kt").read_text(), prefix)
            for method in ("observingARealWriteDuringListenerRegistrationStartsWithTheNewValue",
                           "clearingPreferencesRestoresAudioConfigurationAndNotifiesTheServer"):
                self.assertIn((BASE + "PreferenceContractTest", method), selected)

    def test_relay_tv_focus_restoration_contracts_cover_legacy_and_graphics_profiles(self):
        for profile in ("standard", "compat", "graphics"):
            prefix = next(prefix for name, prefix in PROFILES[profile] if name == "ToolsScreenStateContractTest")
            _, selected = contract_selection("ToolsScreenStateContractTest",
                (SOURCES / "ToolsScreenStateContractTest.kt").read_text(), prefix)
            for method in ("relayTvFormKeepsAcceptedValuesAndDiscardsEditsOnBack",
                           "relayTvFormRepeatedBackAndRemoteOkReturnsToAddress",
                           "recordingPolicyMatchesEditionAndLiveCaptureStatus"):
                self.assertIn((BASE + "ToolsScreenStateContractTest", method), selected)

    def test_android_28_graphics_profile_replays_all_brand_and_video_contracts(self):
        self.assertIn(("BrandLaunchContractTest", None), PROFILES["graphics_legacy"])
        self.assertIn(("VideoPipelineContractTest", None), PROFILES["graphics_legacy"])
        for profile in ("standard", "compat", "graphics_legacy"):
            prefix = next(prefix for name, prefix in PROFILES[profile] if name == "BrandLaunchContractTest")
            _, selected = contract_selection("BrandLaunchContractTest",
                (SOURCES / "BrandLaunchContractTest.kt").read_text(), prefix)
            self.assertIn((BASE + "BrandLaunchContractTest", "signalKeepsItsRingsWhenTheReceiverStops"), selected)

    def test_current_appearance_and_full_matrix_regressions_remain_in_diagnostics(self):
        for profile, suites in PROFILES.items():
            with self.subTest(profile=profile):
                self.assertIn(("AppearanceThemeContractTest", None), suites)
        self.assertIn(("SettingsScreenStateContractTest", None), PROFILES["graphics_legacy"])
        self.assertIn(("NsdServiceManagerContractTest", "failedRegistrationDoesNotPrevent"), PROFILES["compat"])
        for profile in ("standard", "compat", "graphics", "latest"):
            prefix = next(prefix for name, prefix in PROFILES[profile] if name == "ServiceAudioStateContractTest")
            _, selected = contract_selection("ServiceAudioStateContractTest",
                (SOURCES / "ServiceAudioStateContractTest.kt").read_text(), prefix)
            self.assertIn((BASE + "ServiceAudioStateContractTest",
                           "playbackErrorsOnlyReachTheCurrentFCastOwner"), selected)

    def test_real_preference_slider_drafts_and_release_run_in_all_profiles(self):
        for profile, suites in PROFILES.items():
            prefix = next(prefix for name, prefix in suites if name == "SettingsScreenStateContractTest")
            _, selected = contract_selection("SettingsScreenStateContractTest",
                (SOURCES / "SettingsScreenStateContractTest.kt").read_text(), prefix)
            for method in ("audioDelayTouchSavesTheReleasedValueAndDisablingClearsIt",
                           "adaptiveAudioBufferTouchPersistsTheSelectedStep"):
                self.assertIn((BASE + "SettingsScreenStateContractTest", method), selected)

    def test_stalled_peer_and_real_home_pip_regressions_are_focused(self):
        for profile in ("standard", "compat", "latest"):
            prefix = next(prefix for name, prefix in PROFILES[profile] if name == "ReceiverIntegrationTest")
            _, selected = contract_selection("ReceiverIntegrationTest",
                (SOURCES / "ReceiverIntegrationTest.kt").read_text(), prefix)
            self.assertIn((BASE + "ReceiverIntegrationTest",
                           "fcastErrorBackpressureClosesOnlyTheOverloadedClientAndDrainsItsQueue"), selected)
        for profile in ("standard", "compat"):
            prefix = next(prefix for name, prefix in PROFILES[profile] if name == "MirrorRelayContractTest")
            _, selected = contract_selection("MirrorRelayContractTest",
                (SOURCES / "MirrorRelayContractTest.kt").read_text(), prefix)
            self.assertIn((BASE + "MirrorRelayContractTest",
                           "senderStopsAndReportsBackpressureWhenThePeerStopsReading"), selected)
        for profile in ("graphics", "latest"):
            prefix = next(prefix for name, prefix in PROFILES[profile] if name == "MainActivityLifecycleContractTest")
            _, selected = contract_selection("MainActivityLifecycleContractTest",
                (SOURCES / "MainActivityLifecycleContractTest.kt").read_text(), prefix)
            self.assertIn((BASE + "MainActivityLifecycleContractTest",
                           "narrowVideoEntersPictureInPictureAndKeepsThePausedSession"), selected)

    def test_real_explicit_and_automatic_pip_roundtrips_are_selected_on_graphics_and_latest(self):
        name = "MainActivityLifecycleContractTest"
        for profile in ("graphics", "latest"):
            with self.subTest(profile=profile):
                prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                self.assertIn((BASE + name, "narrowVideoEntersPictureInPictureAndKeepsThePausedSession"), selected)
                self.assertIn((BASE + name, "pictureInPictureRoundTripKeepsTheSessionAndReturnsToTheSameActivity"), selected)

    def test_accessible_download_toolbar_and_real_activity_run_in_current_profiles(self):
        for profile in ("standard", "compat", "graphics", "latest"):
            with self.subTest(profile=profile):
                for name, method in (
                    ("GestureIndicatorContractTest", "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable"),
                    ("MainActivityLifecycleContractTest", "visiblePlayerDownloadStartsAndCancelsOnlyInTheDownloadEdition"),
                    ("MainActivityLifecycleContractTest", "videoSpeedSelectorControlsTheRealPlayerAndDoesNotLeakIntoItsReplacement"),
                ):
                    prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                    _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                    self.assertIn((BASE + name, method), selected)

    def test_api28_29_30_replay_the_exact_failed_activity_and_player_contracts(self):
        for profile in ("graphics_legacy", "legacy_player_recovery", "touch"):
            with self.subTest(profile=profile):
                for name, method in (
                    ("MainActivityLifecycleContractTest", "visiblePlayerDownloadStartsAndCancelsOnlyInTheDownloadEdition"),
                    ("MainActivityLifecycleContractTest", "pictureInPictureRoundTripKeepsTheSessionAndReturnsToTheSameActivity"),
                    ("MainActivityLifecycleContractTest", "narrowVideoEntersPictureInPictureAndKeepsThePausedSession"),
                    ("GestureIndicatorContractTest", "playerToolbarShowsCopyAndDownloadOnlyWhenAvailable"),
                ):
                    prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                    _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                    self.assertIn((BASE + name, method), selected)
        self.assertIn(("AirPlayVideoPlayerContractTest", None), PROFILES["legacy_player_recovery"])
        _, methods = contract_selection("AirPlayVideoPlayerContractTest",
            (SOURCES / "AirPlayVideoPlayerContractTest.kt").read_text())
        self.assertIn((BASE + "AirPlayVideoPlayerContractTest", "playbackCanFinishAndReleaseWithoutObservers"), methods)

    def test_compat_replays_whole_lifecycle_class_and_calibration_is_focused(self):
        name = "MainActivityLifecycleContractTest"
        self.assertIn((name, None), PROFILES["compat"])
        _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text())
        self.assertIn((BASE + name, "launchOnConnectBringsBackTheActivityOnlyForTheFirstSender"), selected)
        for profile in ("standard", "compat"):
            self.assertIn(("CalibrationActivityContractTest", None), PROFILES[profile])
            _, selected = contract_selection("CalibrationActivityContractTest",
                (SOURCES / "CalibrationActivityContractTest.kt").read_text())
            self.assertIn((BASE + "CalibrationActivityContractTest",
                           "accessibleDraftChangesAtBothBoundsWithoutPersistingUntilCenter"), selected)

    def test_real_missing_lines_from_all_four_editions_are_selected(self):
        for profile in ("standard", "compat", "graphics", "latest"):
            for name, method in (
                ("DlnaControlBoundaryContractTest", "controlListenerRetiresItsRealPortWhenAcceptorAllocationOrStartFails"),
                ("DlnaControlBoundaryContractTest", "stopIsBoundedAndPreservesCallerInterruptWhileARealAcceptedPeerIsStillRetiring"),
                ("DownloadPublicationContractTest", "failedCancellationStillDeletesTheActualExportAndAllowsANewHttpRequest"),
                ("MainScreenStateContractTest", "compactWelcomeHeaderStacksThenRealignsWithTheRunningReceiver"),
                ("MainScreenStateContractTest", "fullscreenMirrorShowsLiveDebugMeasurementsOnlyWhileEnabled"),
            ):
                with self.subTest(profile=profile, method=method):
                    prefix = next(prefix for group, prefix in PROFILES[profile] if group == name)
                    _, selected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                    self.assertIn((BASE + name, method), selected)

    def test_selection_rejects_empty_or_duplicate_source(self):
        for source, prefix in [("", None), ("@Test fun other() {}", "dlnaSsdp"),
                               ("@Test fun same() {}\n@Test fun same() {}", None)]:
            with self.subTest(source=source), self.assertRaises(AssertionError):
                contract_selection("Fixture", source, prefix)

    def test_multiple_prefixes_are_independently_required_without_duplicates(self):
        source = "@Test fun relayStart() {}\n@Test fun relayStop() {}\n@Test fun other() {}"
        selector, expected = contract_selection("Fixture", source, ("relay", "relayStart"))
        self.assertEqual({(BASE + "Fixture", "relayStart"), (BASE + "Fixture", "relayStop")}, expected)
        self.assertEqual(2, len(selector.split(",")))
        with self.assertRaises(AssertionError):
            contract_selection("Fixture", source, ("relay", "missing"))

    def test_transcript_requires_exact_identities_and_no_skips(self):
        cases = {(BASE + "Fixture", "alpha"), (BASE + "Fixture", "beta")}
        self.assertEqual(2, verify_contracts(cases, transcript(*sorted(cases))))
        for bad in [transcript(*sorted(cases)[:1]),
                    transcript((BASE + "Fixture", "alpha"), (BASE + "Fixture", "unexpected")),
                    transcript(*sorted(cases)).replace("STATUS_CODE: 0", "STATUS_CODE: -3", 1)]:
            with self.assertRaises(AssertionError):
                verify_contracts(cases, bad)

    def test_diagnostic_ledger_classifies_partial_failed_and_skipped_methods(self):
        qualified = BASE + "Fixture"
        expected = {(qualified, name) for name in
                    ("green", "red", "error", "ignored", "assumption", "interrupted", "missing")}
        def bundle(name, code):
            return (f"INSTRUMENTATION_STATUS: class={qualified}\n"
                    f"INSTRUMENTATION_STATUS: test={name}\nINSTRUMENTATION_STATUS_CODE: {code}\n")
        output = ("".join(bundle(name, 1) + bundle(name, code) for name, code in
                          (("green", 0), ("red", -2), ("error", -1), ("assumption", -4))) +
                  bundle("ignored", -3) + bundle("interrupted", 1))
        result = diagnostic_outcomes(expected, output)
        self.assertEqual([qualified + "#green"], result["passed"])
        self.assertEqual([qualified + "#error", qualified + "#red"], result["failed"])
        self.assertEqual([qualified + "#assumption", qualified + "#ignored"], result["skipped"])
        self.assertEqual([qualified + "#interrupted"], result["incomplete"])
        self.assertEqual([qualified + "#missing"], result["not_run"])
        self.assertIn("| Fixture | 7 | 1 | 2 | 2 | 1 | 1 | FAIL |", diagnostic_summary([
            {"class": qualified, "expected": 7, "passed": False, "outcomes": result}]))
        with self.assertRaises(AssertionError):
            verify_contracts(expected, output)

    def test_diagnostic_ledger_rejects_untrusted_terminal_evidence(self):
        case = (BASE + "Fixture", "green")
        valid = transcript(case)
        for bad in (valid + valid, valid.replace("STATUS_CODE: 0", "STATUS_CODE: 99"),
                    valid.replace("test=green", "test=unexpected"),
                    valid[valid.index("INSTRUMENTATION_STATUS:", 1):],
                    valid.replace("STATUS_CODE: 1", "STATUS_CODE: 0")):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                diagnostic_outcomes({case}, bad)
        self.assertIn("1 selected methods have invalid/unclassified evidence",
                      diagnostic_summary([{"class": case[0], "expected": 1, "passed": False}]))

    def test_every_profile_initializes_exact_not_run_inventory_without_adb(self):
        for profile, suites in PROFILES.items():
            with self.subTest(profile=profile), TemporaryDirectory() as directory, \
                    patch("sys.argv", ["contracts", "--serial", "emulator-5554", "--output", directory,
                                       "--profile", profile, "--initialize-report"]), \
                    patch("ci_android_contracts.subprocess.run") as adb:
                main()
                adb.assert_not_called()
                output = Path(directory)
                results = json.loads((output / "results.json").read_text())
                self.assertEqual(planned_results(suites), results)
                total = 0
                for (name, prefix), entry in zip(suites, results):
                    _, expected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                    self.assertEqual(sorted("#".join(case) for case in expected), entry["outcomes"]["not_run"])
                    self.assertEqual("not_run", entry["state"])
                    self.assertFalse(entry["passed"])
                    self.assertNotIn("profiles", entry)
                    total += len(expected)
                self.assertIn(f"| **Total** | {total} | 0 | 0 | 0 | 0 | {total} | NOT RUN |",
                              (output / "summary.md").read_text())
                self.assertEqual({"results.json", "summary.md"}, {path.name for path in output.iterdir()})

    def test_interruption_retains_completed_active_and_remaining_group_identities(self):
        suites = PROFILES["touch"]
        with TemporaryDirectory() as directory, \
                patch("sys.argv", ["contracts", "--serial", "emulator-5554", "--output", directory,
                                   "--profile", "touch"]):
            output = Path(directory)
            count = 0
            def run(serial, target, name, prefix, coverage=False, variant="normal"):
                nonlocal count
                self.assertEqual(output, target)
                snapshot = json.loads((output / "results.json").read_text())
                self.assertEqual(len(suites), len(snapshot))
                self.assertEqual("running", snapshot[count]["state"])
                self.assertNotIn("outcomes", snapshot[count])
                self.assertTrue(all(entry["state"] == "not_run" for entry in snapshot[count + 1:]))
                if count == 1:
                    raise KeyboardInterrupt()
                _, expected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                count += 1
                return {"class": BASE + name, "expected": len(expected), "executed": len(expected),
                        "passed": True, "outcomes": diagnostic_outcomes(expected, transcript(*sorted(expected)))}
            with patch("ci_android_contracts.run_contract_group", side_effect=run), self.assertRaises(KeyboardInterrupt):
                main()
            results = json.loads((output / "results.json").read_text())
            self.assertTrue(results[0]["passed"])
            self.assertEqual("running", results[1]["state"])
            self.assertFalse(results[1]["passed"])
            self.assertEqual("not_run", results[2]["state"])
            summary = (output / "summary.md").read_text()
            self.assertIn("UNCONFIRMED: no finalized evidence", summary)
            self.assertIn("NOT RUN", summary)
            self.assertIn("invalid/unclassified evidence", summary)

    def test_failed_group_does_not_stop_remaining_groups_or_make_the_cohort_green(self):
        suites = PROFILES["touch"]
        with TemporaryDirectory() as directory, \
                patch("sys.argv", ["contracts", "--serial", "emulator-5554", "--output", directory,
                                   "--profile", "touch"]):
            def run(serial, output, name, prefix, coverage=False, variant="normal"):
                _, expected = contract_selection(name, (SOURCES / f"{name}.kt").read_text(), prefix)
                valid = transcript(*sorted(expected))
                passed = name != suites[1][0]
                observed = valid if passed else valid.replace("STATUS_CODE: 0", "STATUS_CODE: -2", 1)
                return {"class": BASE + name, "expected": len(expected), "passed": passed,
                        "outcomes": diagnostic_outcomes(expected, observed)}
            with patch("ci_android_contracts.run_contract_group", side_effect=run) as groups, \
                    self.assertRaises(SystemExit) as failure:
                main()
            self.assertEqual(1, failure.exception.code)
            self.assertEqual(len(suites), groups.call_count)
            results = json.loads((Path(directory) / "results.json").read_text())
            self.assertEqual([True, False] + [True] * (len(suites) - 2),
                             [entry["passed"] for entry in results])
            self.assertFalse(any(entry.get("state") or entry["outcomes"]["not_run"] for entry in results))
            total = sum(entry["expected"] for entry in results)
            self.assertIn(f"| **Total** | {total} | {total - 1} | 1 | 0 | 0 | 0 | FAIL |",
                          (Path(directory) / "summary.md").read_text())

    def test_all_four_focused_builds_use_explicit_edition_flags_and_public_fixture(self):
        for variant, legacy, regional in (("normal", False, False), ("compat", True, False),
                                          ("deat", False, True), ("compat-deat", True, True)):
            with self.subTest(variant=variant), TemporaryDirectory() as directory, \
                    patch.dict(os.environ, {"ORG_GRADLE_PROJECT_buzinRegionalAppstoreAssets": "/external",
                                            "ORG_GRADLE_PROJECT_buzinNoDownload": "true"}), \
                    patch("ci_android_contracts.run_gradle_build") as build:
                root = Path(directory)
                key = root / "app/src/main/assets/AppstoreAuthenticationKey.pem"
                key.parent.mkdir(parents=True)
                key.write_bytes(b"test public key")
                output = root / "diagnostic"
                compile_apks(output, variant, root)
                command, log = build.call_args.args
                kwargs = build.call_args.kwargs
                self.assertEqual(output / "build.log", log)
                self.assertEqual(root, kwargs["cwd"])
                self.assertNotIn("ORG_GRADLE_PROJECT_buzinRegionalAppstoreAssets", kwargs["env"])
                self.assertNotIn("ORG_GRADLE_PROJECT_buzinNoDownload", kwargs["env"])
                for name, value in (("Legacy", legacy), ("NoDownload", regional), ("Coverage", legacy)):
                    self.assertIn(f"-Pbuzin{name}={str(value).lower()}", command)
                self.assertIn(":app:assembleDebug", command)
                self.assertIn(":app:assembleDebugAndroidTest", command)
                assets = [arg.split("=", 1)[1] for arg in command if arg.startswith("-PbuzinRegionalAppstoreAssets=")]
                self.assertEqual(regional, bool(assets))
                if regional:
                    fixture = Path(assets[0])
                    self.assertEqual(root / "build/regional-debug-assets", fixture.parent)
                    self.assertEqual(key.read_bytes(), (fixture / key.name).read_bytes())
                suffix = ("-legacy" if legacy else "") + ("-nodownload" if regional else "") + ("-coverage" if legacy else "")
                self.assertEqual(root / ("app/build" + suffix), focused_build_directory(root, variant))

    def test_regional_native_profiles_use_only_their_own_runner_and_run_as_package(self):
        name = "NativeAlacContractTest"
        _, cases = contract_selection(name, (SOURCES / f"{name}.kt").read_text())
        commands = []
        def emulator(command, **kwargs):
            commands.append(command)
            if "instrument" in command:
                kwargs["stdout"].write(transcript(*sorted(cases)).encode())
            elif "stdout" in kwargs:
                kwargs["stdout"].write(b"regional raw evidence")
            return subprocess.CompletedProcess(command, 0)
        with TemporaryDirectory() as directory, patch("ci_android_contracts.subprocess.run", side_effect=emulator):
            result = run_contract_group("emulator-5554", Path(directory), name, None,
                                        coverage=True, variant="compat-deat")
        self.assertTrue(result["passed"])
        package = variant_package("compat-deat")
        self.assertEqual("com.buzincast.tv.deat", package)
        instrument = next(command for command in commands if "instrument" in command)
        self.assertEqual(package + ".test/androidx.test.runner.AndroidJUnitRunner", instrument[-1])
        self.assertEqual(3, sum("run-as" in command for command in commands))
        for command in commands:
            if "run-as" in command:
                self.assertEqual(package, command[command.index("run-as") + 1])
        self.assertFalse(any("com.buzincast.tv" in command for command in commands))

    def test_failed_profile_reset_cannot_attribute_a_stale_transcript_to_the_new_run(self):
        name = "NativeAlacContractTest"
        _, expected = contract_selection(name, (SOURCES / f"{name}.kt").read_text())
        def emulator(command, **kwargs):
            if "rm" in command:
                raise subprocess.CalledProcessError(1, command)
            kwargs["stdout"].write(b"logcat")
            return subprocess.CompletedProcess(command, 0)
        with TemporaryDirectory() as directory, patch("ci_android_contracts.subprocess.run", side_effect=emulator):
            output = Path(directory)
            (output / f"{name}.txt").write_text(transcript(*sorted(expected)))
            result = run_contract_group("emulator-5554", output, name, None, coverage=True)
            self.assertFalse(result["passed"])
            self.assertFalse(result["outcomes"]["passed"])
            self.assertEqual(len(expected), len(result["outcomes"]["not_run"]))
            self.assertNotIn("profiles", result)
            self.assertFalse((output / f"{name}.txt").exists())

    def test_compat_profiles_are_captured_before_next_process_even_on_failed_method(self):
        name = "NativeAlacContractTest"
        _, expected = contract_selection(name, (SOURCES / f"{name}.kt").read_text())
        commands = []
        def emulator(command, **kwargs):
            commands.append(command)
            if "instrument" in command:
                kwargs["stdout"].write(transcript(*sorted(expected)).replace("OK (", "FAILURES!!! (").encode())
            elif "logcat" in command:
                kwargs["stdout"].write(b"first process diagnostics")
            elif "exec-out" in command:
                kwargs["stdout"].write(b"raw process profile")
            return subprocess.CompletedProcess(command, 0)

        with TemporaryDirectory() as directory, patch("ci_android_contracts.subprocess.run", side_effect=emulator):
            output = Path(directory)
            result = run_contract_group("emulator-5554", output, name, None, coverage=True)
            self.assertFalse(result["passed"])
            self.assertEqual({"android.ec", "native.profraw"}, set(result["profiles"]))
            self.assertTrue((output / f"{name}-logcat.txt").is_file())
            self.assertEqual(b"raw process profile", (output / "coverage" / f"{name}-native.profraw").read_bytes())
        self.assertIn("rm", commands[0])
        self.assertIn("instrument", commands[1])
        self.assertIn("logcat", commands[2])
        self.assertEqual(2, sum("exec-out" in cmd for cmd in commands))

    def test_green_compat_transcript_cannot_pass_without_fresh_raw_pair(self):
        name = "NativeAlacContractTest"
        _, expected = contract_selection(name, (SOURCES / f"{name}.kt").read_text())
        def emulator(command, **kwargs):
            if "instrument" in command:
                kwargs["stdout"].write(transcript(*sorted(expected)).encode())
            elif "logcat" in command or command[-1].endswith("android.ec"):
                if "stdout" in kwargs:
                    kwargs["stdout"].write(b"evidence")
            elif "exec-out" in command:
                # A successful adb command producing zero bytes is not a profile.
                pass
            return subprocess.CompletedProcess(command, 0)

        with TemporaryDirectory() as directory, patch("ci_android_contracts.subprocess.run", side_effect=emulator):
            result = run_contract_group("emulator-5554", Path(directory), name, None, coverage=True)
        self.assertEqual(len(expected), result["executed"])
        self.assertFalse(result["passed"])
        self.assertIn("native.profraw", result["profile_errors"])
        self.assertEqual({"android.ec"}, set(result["profiles"]))

    def test_standard_diagnostic_retains_class_log_without_requesting_coverage(self):
        name = "NativeAlacContractTest"
        _, expected = contract_selection(name, (SOURCES / f"{name}.kt").read_text())
        commands = []
        def emulator(command, **kwargs):
            commands.append(command)
            kwargs["stdout"].write(transcript(*sorted(expected)).encode() if "instrument" in command else b"logcat")
            return subprocess.CompletedProcess(command, 0)

        with TemporaryDirectory() as directory, patch("ci_android_contracts.subprocess.run", side_effect=emulator):
            result = run_contract_group("emulator-5554", Path(directory), name, None)
        self.assertTrue(result["passed"])
        self.assertEqual(2, len(commands))
        self.assertNotIn("profiles", result)
        self.assertFalse(any("exec-out" in cmd or "rm" in cmd for cmd in commands))
