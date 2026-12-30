"""Regression checks for coverage automation's device and evidence boundaries."""
import argparse
import io
import json
import os
import shutil
import subprocess
import sys
import unittest
import xml.etree.ElementTree as ET
from contextlib import redirect_stderr
from tempfile import TemporaryDirectory
from pathlib import Path
from unittest.mock import Mock, call, patch
from zipfile import ZipFile

from test_emulator import (
    COVERAGE_REQUIRED_RESULTS, LOCAL_NETWORK_CHECKS, NOTIFICATION_CHECK, NOTIFICATION_PERMISSION, RELAY_CONTRACT, Suite, UiUnavailable,
    instrumentation_cases, plan_instrumentation_shards, validate_full_instrumentation, validate_instrumentation_output,
)
from run_android_coverage import (
    COMPILED_MANIFEST, archive_compiled_inputs, compiled_auxiliary_hashes, coverage_identity, coverage_subprocess_environment,
    filesystem_path, regional_debug_assets, seal_compiled_snapshot, source_identity, verify_packaged_native_library,
    gradle_plugin_resolution_failed, run_gradle_build,
)
from merge_android_coverage import IDENTITY_KEYS, validate_snapshots
from report_coverage import coverage_target_met
from replay_android_coverage import copy_compiled_snapshot, replay_source


class CoverageAutomationTest(unittest.TestCase):

    # Actual failure shape from GitHub Actions #747, seal (compat).
    MISSING_PLUGIN = (
        "Plugin [id: 'org.jetbrains.kotlin.jvm', version: '2.4.21', apply: false] "
        "was not found in any of the following sources:\n"
        "- Plugin Repositories (could not resolve plugin artifact "
        "'org.jetbrains.kotlin.jvm:org.jetbrains.kotlin.jvm.gradle.plugin:2.4.21')\n"
        "BUILD FAILED in 17s\n"
    )

    def test_gradle_retry_is_limited_to_missing_plugin_at_configuration_time(self):
        self.assertTrue(gradle_plugin_resolution_failed(self.MISSING_PLUGIN))
        self.assertFalse(gradle_plugin_resolution_failed("Could not resolve dependency"))
        self.assertFalse(gradle_plugin_resolution_failed("> Task :app:compileDebugKotlin FAILED\n"))
        self.assertFalse(gradle_plugin_resolution_failed(self.MISSING_PLUGIN + "> Task :app:testDebugUnitTest FAILED\n"))
        self.assertFalse(gradle_plugin_resolution_failed(self.MISSING_PLUGIN.replace(
            "could not resolve plugin artifact", "unexpected error")))

    def exercise_gradle_build_attempts(self, messages, *, successful):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            log = root / "build.log"
            command = ["gradlew", ":app:assembleDebugAndroidTest", ":app:lintDebug"]
            env = {"ANDROID_HOME": "sdk"}
            attempts = iter(messages)

            def fake_run(args, *, cwd, env, stdout, stderr, check):
                self.assertEqual(root, cwd)
                self.assertEqual({"ANDROID_HOME": "sdk"}, env)
                self.assertEqual(subprocess.STDOUT, stderr)
                self.assertTrue(check)
                code, output = next(attempts)
                stdout.write(output)
                if code:
                    raise subprocess.CalledProcessError(code, args)

            with patch("run_android_coverage.subprocess.run", side_effect=fake_run) as run, \
                 patch("run_android_coverage.time.sleep") as sleep, patch("sys.stdout", new=io.StringIO()):
                if successful:
                    run_gradle_build(command, log, cwd=root, env=env)
                else:
                    with self.assertRaises(subprocess.CalledProcessError):
                        run_gradle_build(command, log, cwd=root, env=env)

            self.assertEqual(len(messages), run.call_count)
            self.assertEqual(command, run.call_args_list[0].args[0])
            for attempt in run.call_args_list[1:]:
                self.assertEqual(command + ["--refresh-dependencies"], attempt.args[0])
            self.assertEqual(messages[-1][1], log.read_text())
            for attempt, (_, message) in enumerate(messages[:-1], start=1):
                self.assertEqual(message, (root / f"build-attempt-{attempt}.log").read_text())
            self.assertEqual([call(delay) for delay in (10, 30)[:len(messages)-1]], sleep.call_args_list)

    def test_gradle_retry_succeeds_with_the_same_pinned_build_and_retains_failed_log(self):
        self.exercise_gradle_build_attempts([(1, self.MISSING_PLUGIN), (0, "BUILD SUCCESSFUL")], successful=True)

    def test_gradle_retry_exhaustion_preserves_all_diagnostics_and_remains_failed(self):
        self.exercise_gradle_build_attempts([(1, self.MISSING_PLUGIN)] * 3, successful=False)

    def test_gradle_compile_and_test_errors_never_trigger_a_retry(self):
        self.exercise_gradle_build_attempts([(1, "> Task :app:compileDebugKotlin FAILED")], successful=False)
        self.exercise_gradle_build_attempts([(1, self.MISSING_PLUGIN),
            (1, "> Task :receiver-core:test FAILED")], successful=False)

    def test_gradle_success_does_not_refresh_dependencies_or_retry(self):
        self.exercise_gradle_build_attempts([(0, "BUILD SUCCESSFUL")], successful=True)

    def test_regional_fixture_stays_under_the_checkout_and_tracks_the_public_key(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            key = root / "app/src/main/assets/AppstoreAuthenticationKey.pem"
            key.parent.mkdir(parents=True)
            key.write_bytes(b"first public debug key")
            fixture = regional_debug_assets(root)
            self.assertEqual(root / "build/regional-debug-assets", fixture.parent)
            self.assertEqual(key.read_bytes(), (fixture / key.name).read_bytes())
            self.assertEqual(fixture, regional_debug_assets(root))

            key.write_bytes(b"second public debug key")
            updated = regional_debug_assets(root)
            self.assertNotEqual(fixture, updated)
            self.assertEqual(b"first public debug key", (fixture / key.name).read_bytes())
            self.assertEqual(b"second public debug key", (updated / key.name).read_bytes())

    def test_coverage_subprocesses_ignore_an_incomplete_git_configuration_batch(self):
        env = {"GIT_CONFIG_COUNT": "1", "GIT_CONFIG_KEY_0": "user.email", "ANDROID_HOME": "sdk"}
        with patch.dict(os.environ, env, clear=True):
            child = coverage_subprocess_environment()
            self.assertNotIn("GIT_CONFIG_COUNT", child)
            self.assertEqual("sdk", child["ANDROID_HOME"])
            self.assertEqual("1", os.environ["GIT_CONFIG_COUNT"])

    def test_coverage_subprocesses_preserve_complete_git_configuration(self):
        env = {"GIT_CONFIG_COUNT": "1", "GIT_CONFIG_KEY_0": "core.autocrlf", "GIT_CONFIG_VALUE_0": "false"}
        with patch.dict(os.environ, env, clear=True):
            self.assertEqual(env, coverage_subprocess_environment())

    def test_empty_indexed_git_config_is_only_dropped_for_the_windows_wrapper(self):
        env = {"GIT_CONFIG_COUNT": "1", "GIT_CONFIG_KEY_0": "user.email", "GIT_CONFIG_VALUE_0": ""}
        with patch.dict(os.environ, env, clear=True):
            with patch("run_android_coverage.os.name", "nt"):
                self.assertNotIn("GIT_CONFIG_COUNT", coverage_subprocess_environment())
            with patch("run_android_coverage.os.name", "posix"):
                self.assertEqual(env, coverage_subprocess_environment())

    def test_coverage_requires_the_apk_to_match_its_native_mapping(self):
        with TemporaryDirectory() as directory:
            apk = Path(directory) / "app.apk"
            mapping = Path(directory) / "libairplay_native.so"
            mapping.write_bytes(b"unstripped library")
            with ZipFile(apk, "w") as package:
                package.writestr("lib/x86_64/libairplay_native.so", b"packaged library")

            def strip(contents):
                def run(command, *, check):
                    self.assertTrue(check)
                    self.assertEqual(["--strip-unneeded", "-o"], command[1:3])
                    self.assertEqual(mapping, Path(command[4]))
                    Path(command[3]).write_bytes(contents)
                return run

            with patch("run_android_coverage.subprocess.run", side_effect=strip(b"packaged library")):
                verify_packaged_native_library(apk, mapping, "llvm-strip")
            with patch("run_android_coverage.subprocess.run", side_effect=strip(b"a different library")):
                with self.assertRaisesRegex(RuntimeError, "does not match"):
                    verify_packaged_native_library(apk, mapping, "llvm-strip")
            mapping.write_bytes(b"packaged library")
            with patch("run_android_coverage.subprocess.run") as run:
                verify_packaged_native_library(apk, mapping, "llvm-strip")
            run.assert_not_called()

    def instrumentation_fixture(self, directory, timeout=None, coverage=False):
        suite=Suite.__new__(Suite)
        suite.args=argparse.Namespace(adb="adb",serial="emulator-5558",test_apk="fixture.apk",
                                      test_class=None,coverage=coverage)
        if timeout is not None:
            suite.args.instrumentation_timeout=timeout
        suite.out=Path(directory);suite.package="com.buzincast.tv"
        suite.results=[];suite.checkpoint=0;suite.adb=Mock(return_value="Success")
        return suite

    def test_network_diagnostics_use_the_supported_modes_and_restore_radios(self):
        cases = (
            (22, ["offline-legacy"], ["offline"]),
            (37, ["vpn", "offline"], ["vpn", "offline"]),
        )
        for api, states, expected_keys in cases:
            with self.subTest(api=api), TemporaryDirectory() as directory:
                suite = self.instrumentation_fixture(directory, coverage=True)
                suite.results = [{"test": "Android socket integration", "passed": True}]
                suite.run_instrumentation = Mock(return_value="OK (1 test)")
                connectivity = iter(("Active default network: 100", "Active default network: none", "Active default network: 100"))

                def adb(*args):
                    if args == ("shell", "dumpsys", "connectivity"):
                        return next(connectivity)
                    if args[-2:] == ("global", "wifi_on"):
                        return "0"
                    if args[-2:] == ("global", "mobile_data"):
                        return "1"
                    if args == ("shell", "ip", "link", "show"):
                        return "2: eth0: <BROADCAST,MULTICAST,UP,LOWER_UP> mtu 1500"
                    return "ACTIVATE_VPN: ignore"

                suite.adb = Mock(side_effect=adb)
                with patch("sys.stdout", new=io.StringIO()):
                    suite.diagnostic_networks(api)
                self.assertEqual(states, [item.args[-1] for item in suite.run_instrumentation.call_args_list])
                self.assertEqual(expected_keys, list(suite.results[0]["diagnostic_networks"]))
                commands = suite.adb.call_args_list
                self.assertIn(call("shell", "svc", "data", "enable"), commands)
                self.assertEqual(2, commands.count(call("shell", "svc", "wifi", "disable")))
                link_calls = [item for item in commands if item.args[:3] == ("shell", "ip", "link")]
                self.assertEqual([
                    call("shell", "ip", "link", "show"),
                    call("shell", "ip", "link", "set", "dev", "eth0", "down"),
                    call("shell", "ip", "link", "set", "dev", "eth0", "up"),
                ] if api == 22 else [], link_calls)
                vpn_calls = [item for item in commands if item.args[:3] == ("shell", "cmd", "appops")]
                self.assertEqual([] if api == 22 else [
                    call("shell", "cmd", "appops", "get", suite.package, "ACTIVATE_VPN"),
                    call("shell", "cmd", "appops", "set", suite.package, "ACTIVATE_VPN", "allow"),
                    call("shell", "cmd", "appops", "set", suite.package, "ACTIVATE_VPN", "ignore"),
                ], vpn_calls)

    def test_suite_keeps_the_original_failure_when_emulator_cleanup_also_fails(self):
        with TemporaryDirectory() as directory:
            suite = self.instrumentation_fixture(directory)
            suite.args.apk = suite.args.native_tests = None
            suite.setting = Mock()
            primary = RuntimeError("Instrumentation aborted because Android crashed")
            suite.check_system_ui = Mock(side_effect=primary)
            suite.shot = Mock(side_effect=RuntimeError("display service unavailable"))

            def adb(*args):
                if args == ("shell", "getprop", "sys.boot_completed"):
                    return "1"
                if args == ("shell", "getprop", "ro.build.version.sdk"):
                    return "28"
                if args == ("logcat", "-d", "-t", "1500"):
                    return "Emulator system crash"
                if args == ("logcat", "-b", "crash", "-d"):
                    return "AndroidRuntime: FATAL EXCEPTION"
                if args == ("shell", "am", "force-stop", suite.package):
                    raise RuntimeError("activity service unavailable")
                return "Success"

            suite.adb = Mock(side_effect=adb)
            stderr = io.StringIO()
            with redirect_stderr(stderr), self.assertRaises(RuntimeError) as raised:
                suite.run()
            self.assertIs(primary, raised.exception)
            self.assertEqual([], json.loads((suite.out / "results.json").read_text(encoding="utf-8")))
            self.assertEqual("Emulator system crash", (suite.out / "logcat.txt").read_text(encoding="utf-8"))
            self.assertEqual("AndroidRuntime: FATAL EXCEPTION",
                             (suite.out / "logcat-crash.txt").read_text(encoding="utf-8"))
            suite.shot.assert_called_once_with("failure")
            self.assertIn("display service unavailable", stderr.getvalue())
            self.assertIn("activity service unavailable", stderr.getvalue())
            self.assertEqual([
                call("shell", "wm", "size", "reset"),
                call("shell", "wm", "density", "reset"),
            ], suite.adb.call_args_list[-2:])

    def test_setup_failure_saves_android_crash_log_before_instrumentation(self):
        with TemporaryDirectory() as directory:
            suite = self.instrumentation_fixture(directory)
            suite.args.apk = None
            suite.shot = Mock()
            suite.instrumentation = Mock()
            suite.setting = Mock(side_effect=AssertionError("Broadcast completed: result=0"))
            responses = {
                ("shell", "getprop", "sys.boot_completed"): "1",
                ("shell", "getprop", "ro.build.version.sdk"): "25",
                ("logcat", "-b", "crash", "-d"): "AndroidRuntime: FATAL EXCEPTION",
            }
            suite.adb = Mock(side_effect=lambda *args: responses.get(args, "Success"))

            with self.assertRaisesRegex(AssertionError, "Broadcast completed: result=0"):
                suite.run()

            suite.instrumentation.assert_not_called()
            suite.shot.assert_called_once_with("failure")
            self.assertEqual("AndroidRuntime: FATAL EXCEPTION",
                             (suite.out / "logcat-crash.txt").read_text(encoding="utf-8"))
            self.assertEqual([], json.loads((suite.out / "results.json").read_text(encoding="utf-8")))

    def test_api28_shell_checks_use_zero_animator_scale_and_restore_it_on_failure(self):
        for original in ("null", "1.5"):
            with self.subTest(original=original), TemporaryDirectory() as directory:
                suite = self.instrumentation_fixture(directory)
                suite.args.apk = suite.args.native_tests = None
                suite.args.extended = False
                suite.args.case = ["about version"]
                suite.setting = Mock()
                suite.shot = Mock()
                suite.check_system_ui = Mock()
                current_scale = original
                scale_setting = ("global", "animator_duration_scale")

                def adb(*args):
                    nonlocal current_scale
                    if args == ("shell", "getprop", "sys.boot_completed"):
                        return "1"
                    if args == ("shell", "getprop", "ro.build.version.sdk"):
                        return "28"
                    if args == ("shell", "settings", "get", *scale_setting):
                        return current_scale
                    if args[:5] == ("shell", "settings", "put", *scale_setting):
                        current_scale = args[5]
                    if args == ("shell", "settings", "delete", *scale_setting):
                        current_scale = "null"
                    return ""

                def verify_instrumentation(api):
                    self.assertEqual(28, api)
                    self.assertEqual(original, current_scale)

                def fail_after_inspecting_scale():
                    self.assertEqual("0", current_scale)
                    raise RuntimeError("shell check failed")

                suite.adb = Mock(side_effect=adb)
                suite.instrumentation = Mock(side_effect=verify_instrumentation)
                suite.about_version = Mock(side_effect=fail_after_inspecting_scale)
                with self.assertRaisesRegex(RuntimeError, "shell check failed"):
                    suite.run()
                suite.instrumentation.assert_called_once()
                self.assertEqual(original, current_scale)

    def test_cleanup_error_still_fails_an_otherwise_passing_suite(self):
        with TemporaryDirectory() as directory:
            suite = self.instrumentation_fixture(directory)
            missing_log = RuntimeError("logcat unavailable")
            suite.adb.side_effect = [missing_log, "Success", "Success", "Success"]
            with redirect_stderr(io.StringIO()), self.assertRaises(RuntimeError) as raised:
                suite.finish_run(run_failed=False)
            self.assertIs(missing_log, raised.exception)
            self.assertEqual(4, suite.adb.call_count)

    def test_instrumentation_streams_progress_and_honors_default_or_selected_timeout(self):
        output=b"INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\n"
        for selected,expected in ((None,900),(123,123)):
            with self.subTest(timeout=selected), TemporaryDirectory() as directory:
                suite=self.instrumentation_fixture(directory,selected)
                def run(command, **kwargs):
                    self.assertEqual(expected,kwargs["timeout"])
                    self.assertTrue(kwargs["check"])
                    kwargs["stdout"].write(output);kwargs["stdout"].flush()
                    self.assertEqual(output,(suite.out/"instrumentation.txt").read_bytes())
                    return subprocess.CompletedProcess(command,0)
                with patch("test_emulator.subprocess.run",side_effect=run):
                    suite.instrumentation()
                self.assertEqual(1,len(suite.results))
                self.assertEqual("Android socket integration",suite.results[0]["test"])
                self.assertTrue(suite.results[0]["passed"])

    def test_package_manager_failure_stops_before_executing_tests(self):
        for entry in ("run", "instrumentation"):
            with self.subTest(entry=entry), TemporaryDirectory() as directory:
                suite = self.instrumentation_fixture(directory)
                suite.args.apk = "app.apk"
                failure = "Performing Push Install\nFailure [INSTALL_FAILED_DEXOPT]\n"
                suite.shot = Mock()
                def adb(*args):
                    if args[0] == "install":
                        return failure
                    if args == ("shell", "getprop", "sys.boot_completed"):
                        return "1"
                    return ""

                suite.adb.side_effect = adb
                with patch.object(suite, "run_instrumentation") as run:
                    with self.assertRaisesRegex(RuntimeError, "INSTALL_FAILED_DEXOPT"):
                        getattr(suite, entry)()
                run.assert_not_called()
                self.assertEqual([], suite.results)
                if entry == "run":
                    self.assertTrue((suite.out / "logcat-crash.txt").is_file())

    def test_instrumentation_timeout_retains_partial_progress_without_pass_or_profiles(self):
        with TemporaryDirectory() as directory:
            suite=self.instrumentation_fixture(directory,123,coverage=True)
            partial=b"INSTRUMENTATION_STATUS: test=still_running\nINSTRUMENTATION_STATUS_CODE: 1\n"
            def run(command, **kwargs):
                kwargs["stdout"].write(partial);kwargs["stdout"].flush()
                raise subprocess.TimeoutExpired(command,kwargs["timeout"])
            with patch("test_emulator.subprocess.run",side_effect=run), self.assertRaises(subprocess.TimeoutExpired):
                suite.instrumentation()
            self.assertEqual(partial,(suite.out/"instrumentation.txt").read_bytes())
            self.assertEqual([],suite.results);self.assertEqual(0,suite.checkpoint)
            self.assertFalse((suite.out/"coverage").exists())
            self.assertEqual([
                call("install", "--no-streaming", "-r", str(Path("fixture.apk").resolve())),
                call("shell", "run-as", suite.package, "rm", "-f",
                     "files/coverage/android.ec", "files/coverage/native.profraw"),
            ], suite.adb.call_args_list)

    def test_instrumentation_records_a_scoped_test_selection(self):
        with TemporaryDirectory() as directory:
            suite = self.instrumentation_fixture(directory)
            selection = "example.ReceiverContract#singleCase"
            suite.args.test_class = selection
            with patch.object(suite, "run_instrumentation", return_value="OK (1 test)") as run:
                suite.instrumentation()
            run.assert_called_once_with(suite.out / "instrumentation.txt", selection)
            self.assertEqual(selection, suite.results[0]["test_class"])

    @staticmethod
    def case_transcript(*cases):
        output = []
        for cls, test in cases:
            for status in (1, 0):
                output.extend((f"INSTRUMENTATION_STATUS: class={cls}", f"INSTRUMENTATION_STATUS: test={test}",
                               f"INSTRUMENTATION_STATUS_CODE: {status}"))
        return "\n".join([*output, f"OK ({len(cases)} tests)"])

    def test_legacy_api22_split_evidence_remains_readable_without_counting_discovery(self):
        relay = (RELAY_CONTRACT, "rejectsPairing")
        remaining = ("example.ReceiverContract", "startsReceiver")
        transcript = self.case_transcript
        result = {"runner_discovery": transcript(relay, remaining),
                  "runner_relay": transcript(relay), "runner": transcript(remaining)}
        validate_full_instrumentation(result)
        with self.assertRaisesRegex(AssertionError, "complete discovered test suite"):
            validate_full_instrumentation({**result, "runner": transcript((remaining[0], "differentTest"))})
        with self.assertRaisesRegex(AssertionError, "[Dd]uplicate"):
            validate_full_instrumentation({**result, "runner_discovery": transcript(relay, remaining, remaining)})

    def test_instrumentation_start_and_completion_must_have_the_same_identity(self):
        first = ("example.ReceiverContract", "one")
        second = ("example.ReceiverContract", "two")
        transcript = self.case_transcript(first, second)
        self.assertEqual({first, second}, instrumentation_cases(transcript))
        # Counts alone are still 2 starts and 2 completions.
        forged = transcript.replace("test=one", "test=unexpected", 1)
        with self.assertRaises(AssertionError):
            instrumentation_cases(forged)
        duplicated_start = transcript.replace("test=two", "test=one", 1)
        with self.assertRaisesRegex(AssertionError, "[Dd]uplicate"):
            instrumentation_cases(duplicated_start)

    def test_class_shards_are_complete_deterministic_and_isolate_lifecycle_tests(self):
        brand = "io.github.jqssun.airplay.BrandLaunchContractTest"
        cases = {(RELAY_CONTRACT, "relay"), (brand, "signal")}
        cases |= {(f"example.Contract{cls}", f"test{method}") for cls in range(4) for method in range(3)}
        plan = plan_instrumentation_shards(cases, max_cases=6)
        self.assertEqual((RELAY_CONTRACT,), plan[0])
        self.assertIn((brand,), plan)
        self.assertEqual({cls for cls, _ in cases}, {cls for shard in plan for cls in shard})
        self.assertEqual(len({cls for cls, _ in cases}), sum(len(shard) for shard in plan))
        self.assertEqual(plan, plan_instrumentation_shards(list(reversed(sorted(cases))), max_cases=6))
        for shard in plan:
            self.assertLessEqual(sum(cls in shard for cls, _ in cases), 6)

    def test_complete_coverage_shards_match_discovery_and_keep_each_checkpoint(self):
        relay = (RELAY_CONTRACT, "rejectsPairing")
        remaining = ("example.ReceiverContract", "startsReceiver")
        transcript = self.case_transcript
        for api in (22, 25, 37):
            with self.subTest(api=api), TemporaryDirectory() as directory:
                suite = self.instrumentation_fixture(directory, coverage=True)
                def run(path, selector=None, *, discover_only=False, timeout_override=None):
                    self.assertGreater(timeout_override, 0)
                    self.assertLessEqual(timeout_override, 900)
                    if discover_only:
                        return transcript(relay, remaining)
                    suite.checkpoint += 1
                    return transcript(relay if selector == RELAY_CONTRACT else remaining)
                with patch.object(suite, "run_instrumentation", side_effect=run) as mocked:
                    suite.instrumentation(api)
                self.assertEqual(3, mocked.call_count)
                self.assertEqual(RELAY_CONTRACT, mocked.call_args_list[1].args[1])
                self.assertEqual(remaining[0], mocked.call_args_list[2].args[1])
                self.assertEqual(2, suite.adb.call_args_list.count(call("shell", "am", "force-stop", suite.package)))
                result, = suite.results
                self.assertTrue(result["passed"])
                self.assertEqual({1, 2}, validate_full_instrumentation(result))
                progress = json.loads((suite.out/"instrumentation-shards.json").read_text())
                self.assertEqual(["passed", "passed"], [entry["state"] for entry in progress])
                self.assertEqual([1, 2], [entry["checkpoint"] for entry in progress])
                with self.assertRaisesRegex(AssertionError, "complete discovered test suite"):
                    validate_full_instrumentation({**result, "runner_shards": result["runner_shards"][:1]})
                first, second = result["runner_shards"]
                with self.assertRaisesRegex(AssertionError, "[Dd]uplicate"):
                    validate_full_instrumentation({**result, "runner_shards": [first, {**second, "checkpoint": 1}]})
                with self.assertRaisesRegex(AssertionError, "[Mm]issing or duplicate methods"):
                    validate_full_instrumentation({**result, "runner_shards": [first, {**second, "runner": transcript(relay)}]})

    def test_shard_timeout_preserves_partial_log_and_runs_remaining_classes_without_acceptance(self):
        relay = (RELAY_CONTRACT, "rejectsPairing")
        remaining = ("example.ReceiverContract", "startsReceiver")
        transcript = self.case_transcript
        with TemporaryDirectory() as directory:
            suite = self.instrumentation_fixture(directory, 3600, coverage=True)
            partial = "INSTRUMENTATION_STATUS: test=still_running\nINSTRUMENTATION_STATUS_CODE: 1\n"
            def run(path, selector=None, *, discover_only=False, timeout_override=None):
                if discover_only:
                    return transcript(relay, remaining)
                if selector == RELAY_CONTRACT:
                    path.write_text(partial)
                    raise subprocess.TimeoutExpired(["adb", "instrument"], timeout_override)
                suite.checkpoint += 1
                path.write_text(transcript(remaining))
                return transcript(remaining)
            with patch.object(suite, "run_instrumentation", side_effect=run):
                with self.assertRaisesRegex(AssertionError, "1 of 2 instrumentation shards"):
                    suite.instrumentation(28)
            self.assertEqual(partial, (suite.out/"instrumentation-shard-01.txt").read_text())
            self.assertEqual("Success", (suite.out/"instrumentation-shard-01-logcat.txt").read_text())
            suite.adb.assert_any_call("logcat", "-d", "-t", "12000")
            result, = suite.results
            self.assertFalse(result["passed"])
            self.assertEqual(1, len(result["failed_shards"]))
            self.assertEqual(remaining[0], result["runner_shards"][0]["selector"])
            self.assertEqual(1, suite.checkpoint)
            with self.assertRaises(AssertionError):
                validate_full_instrumentation(result)
            progress = json.loads((suite.out/"instrumentation-shards.json").read_text())
            self.assertEqual(["failed", "passed"], [entry["state"] for entry in progress])

    def test_merging_sharded_evidence_requires_every_own_jvm_and_native_profile(self):
        first = ("example.OneContract", "one")
        second = ("example.TwoContract", "two")
        transcript = self.case_transcript
        identity = {key: "a"*64 for key in IDENTITY_KEYS}
        identity["class_counts"] = {"app": 1}
        result = {"test":"Android socket integration", "passed":True,
                  "runner_discovery":transcript(first, second),
                  "runner_shards":[{"selector":first[0],"runner":transcript(first),"checkpoint":1},
                                   {"selector":second[0],"runner":transcript(second),"checkpoint":2}]}
        results = [result] + [{"test":name,"passed":True} for name in COVERAGE_REQUIRED_RESULTS - {result["test"]}]
        with TemporaryDirectory() as directory:
            root = Path(directory)
            (root/"manifest.json").write_text(json.dumps({"variant":"compat","emulator_api":22,**identity}))
            (root/"results.json").write_text(json.dumps(results))
            for index in (1, 2):
                for suffix in ("android.ec", "native.profraw"):
                    (root/f"{index}-{suffix}").write_bytes(b"raw fixture")
            validate_snapshots([root])
            (root/"2-native.profraw").unlink()
            with self.assertRaisesRegex(ValueError, "missing instrumentation shard checkpoint 2-native.profraw"):
                validate_snapshots([root])
            (root/"2-native.profraw").touch()
            with self.assertRaisesRegex(ValueError, "missing instrumentation shard checkpoint 2-native.profraw"):
                validate_snapshots([root])

    def test_system_ui_popup_is_reported_as_an_emulator_failure_only_when_focused(self):
        with TemporaryDirectory() as directory:
            suite = self.instrumentation_fixture(directory)
            dialog = "Window{abc u0 Application Not Responding: com.android.systemui}"
            failure_log = suite.out / "emulator-window-failure.txt"
            suite.adb.return_value = f"  Window #5 {dialog}:\n  mCurrentFocus=Window{{xyz u0 com.buzincast.tv/.MainActivity}}\n"
            suite.check_system_ui()
            self.assertFalse(failure_log.exists())

            suite.adb.return_value = f"  mCurrentFocus={dialog}\n  mFocusedApp=ActivityRecord{{xyz u0 com.buzincast.tv/.MainActivity}}\n"
            with self.assertRaisesRegex(RuntimeError, "System UI is not responding"):
                suite.check_system_ui()
            self.assertEqual(suite.adb.return_value, failure_log.read_text(encoding="utf-8"))
            self.assertEqual([], suite.results)

    def test_startup_wait_only_acts_on_the_focused_emulator_system_dialog(self):
        with TemporaryDirectory() as directory:
            suite = self.instrumentation_fixture(directory)
            blocked = "  mCurrentFocus=Window{123 u0 Application Not Responding: com.android.systemui}\n"
            ready = "  mCurrentFocus=Window{abc u0 com.android.launcher3/.Launcher}\n"
            suite.ui = Mock(return_value=ET.fromstring(
                '<hierarchy><node resource-id="android:id/aerr_wait" bounds="[50,100][250,200]"/></hierarchy>'))
            suite.adb.side_effect = [blocked, blocked, "", ready]
            with patch("sys.stdout", new=io.StringIO()):
                suite.check_system_ui(recover_startup=True)
            self.assertEqual([
                call("shell", "dumpsys", "window"), call("shell", "dumpsys", "window"),
                call("shell", "input", "tap", 150, 150), call("shell", "dumpsys", "window"),
            ], suite.adb.call_args_list)
            self.assertEqual(blocked, (suite.out / "emulator-system-ui-startup.txt").read_text(encoding="utf-8"))

            suite.adb.reset_mock()
            suite.ui.reset_mock()
            suite.adb.side_effect = [blocked.replace("com.android.systemui", suite.package)]
            suite.check_system_ui(recover_startup=True)
            suite.adb.assert_called_once_with("shell", "dumpsys", "window")
            suite.ui.assert_not_called()

    def test_streaming_does_not_allow_skipped_tests_to_create_a_coverage_pass(self):
        with TemporaryDirectory() as directory:
            suite=self.instrumentation_fixture(directory,coverage=True)
            skipped=b"INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: -3\nOK (1 test)\n"
            def run(command, **kwargs):
                kwargs["stdout"].write(skipped)
                return subprocess.CompletedProcess(command,0)
            with patch("test_emulator.subprocess.run",side_effect=run), self.assertRaisesRegex(AssertionError,"without skips"):
                suite.instrumentation()
            self.assertEqual(skipped,(suite.out/"instrumentation.txt").read_bytes())
            self.assertEqual([],suite.results);self.assertEqual(0,suite.checkpoint)
            self.assertFalse((suite.out/"coverage").exists())

    def test_instrumentation_cli_rejects_nonpositive_timeout_before_device_access(self):
        script=Path(__file__).with_name("test_emulator.py")
        for timeout in ("0","-1"):
            with self.subTest(timeout=timeout):
                result=subprocess.run([sys.executable,str(script),"--serial","emulator-5558",
                                       "--instrumentation-timeout",timeout],capture_output=True,text=True)
                self.assertEqual(2,result.returncode)
                self.assertIn("Instrumentation timeout must be positive",result.stderr)
                self.assertNotIn("Traceback",result.stderr)

    def test_replay_rejects_an_incompatible_api_or_abi_before_installing(self):
        from replay_android_coverage import main
        with TemporaryDirectory(prefix="coverage-replay-guard-") as directory:
            source = Path(directory)/"source"
            (source/"inputs").mkdir(parents=True)
            (source/"inputs/native_core_tests").write_bytes(b"native test fixture")
            manifest = {"variant":"normal", "archived_mappings":True, "source_files_sha256":"a"*64}
            for api,abi in ((22,"x86_64"),(28,"arm64-v8a")):
                with self.subTest(api=api,abi=abi), \
                     patch("replay_android_coverage.validate_snapshots",return_value=(manifest,[28])), \
                     patch("replay_android_coverage.subprocess.check_output",side_effect=[str(api),abi]), \
                     patch("replay_android_coverage.subprocess.run") as run, \
                     patch("sys.stderr",new_callable=io.StringIO), \
                     patch.object(sys,"argv",["replay", "--serial","emulator-5558","--snapshot",str(source),
                         "--sdk-root",directory,"--output",str(Path(directory)/"output")]):
                    with self.assertRaises(SystemExit) as error:
                        main()
                    self.assertEqual(2,error.exception.code)
                    run.assert_not_called()
                    self.assertFalse((Path(directory)/"output").exists())

    def test_replay_copies_frozen_inputs_without_prior_runtime_or_success_metadata(self):
        with TemporaryDirectory(prefix="coverage-replay-") as directory:
            source, target = Path(directory)/"source", Path(directory)/"target"
            for name in ("app", "core", "domain"):
                classes = source/"classes"/name
                classes.mkdir(parents=True)
                (classes/"Fixture.class").write_bytes(b"compiled fixture")
                sources = source/"sources"/name
                sources.mkdir(parents=True)
                (sources/"Fixture.kt").write_text("// mapped source")
            native = source/"sources/native/bridge.cpp"
            native.parent.mkdir()
            native.write_text("// mapped native source")
            inputs = source/"inputs"
            inputs.mkdir()
            for name in ("app.apk", "test.apk", "libairplay_native.so", "native_core_tests"):
                (inputs/name).write_bytes(name.encode())
            for name in ("core.exec", "domain.exec", "old.ec", "old.profraw", "results.json", "manifest.json"):
                (source/name).write_bytes(name.encode())
            (inputs/"old.profraw").write_bytes(b"not a compiled input")
            expected = coverage_identity(source,source,inputs/"app.apk",inputs/"test.apk",archive=source)
            identity, native_hash = copy_compiled_snapshot(source,target)
            self.assertEqual(expected,identity)
            self.assertEqual(64,len(native_hash))
            self.assertEqual(source_identity(source,archive=source),source_identity(target,archive=target))
            self.assertEqual({"inputs","classes","sources","core.exec","domain.exec"}, {file.name for file in target.iterdir()})
            self.assertFalse((target/"inputs/old.profraw").exists())
            with self.assertRaises(FileExistsError):
                copy_compiled_snapshot(source,target)

    def test_interrupted_build_can_be_replayed_but_is_not_a_measured_snapshot(self):
        with TemporaryDirectory(prefix="coverage-sealed-build-") as directory:
            source = Path(directory)
            for name in ("app", "core", "domain"):
                classes = source / "classes" / name
                classes.mkdir(parents=True)
                (classes / "Fixture.class").write_bytes(b"compiled fixture")
                sources = source / "sources" / name
                sources.mkdir(parents=True)
                (sources / "Fixture.kt").write_text("// mapped source", encoding="utf-8")
            inputs = source / "inputs"
            inputs.mkdir()
            for name in ("app.apk", "test.apk", "libairplay_native.so", "native_core_tests"):
                (inputs / name).write_bytes(name.encode())
            for name in ("core.exec", "domain.exec"):
                (source / name).write_bytes(b"completed unit coverage")
            identity = coverage_identity(source, source, inputs / "app.apk", inputs / "test.apk", archive=source)
            manifest = seal_compiled_snapshot(source, "compat", identity, source_identity(source, archive=source))

            self.assertTrue((source / COMPILED_MANIFEST).is_file())
            self.assertFalse((source / "manifest.json").exists())
            self.assertEqual((manifest, True), replay_source(source))
            with self.assertRaises(FileNotFoundError):
                validate_snapshots([source])

            (source / "domain.exec").write_bytes(b"stale domain coverage")
            with self.assertRaisesRegex(ValueError, "unit coverage or native test executable changed"):
                replay_source(source)

    def test_compile_only_seals_a_replayable_build_without_contacting_a_device(self):
        import platform
        from run_android_coverage import main

        host_system = platform.system()
        with TemporaryDirectory() as directory:
            root = Path(directory)
            gradle = root / "gradle"
            gradle.mkdir()
            (gradle / "libs.versions.toml").write_text('ndk = "29.0"\n', encoding="utf-8")
            native = root / "app/build-legacy-coverage/native-tests"
            native.mkdir(parents=True)
            (native / "native_core_tests").write_bytes(b"native unit executable")
            output = root / "compiled"

            def archive(_root, _build, _apk, _test_apk, snapshot, _identity, *, expected_sources):
                self.assertEqual("mapped sources", expected_sources)
                (snapshot / "inputs").mkdir()
                for name in ("core.exec", "domain.exec"):
                    (snapshot / name).write_bytes(b"JVM unit coverage")

            with patch("run_android_coverage.__file__", str(root / "tools/run_android_coverage.py")), \
                 patch("run_android_coverage.platform.system", return_value=host_system), \
                 patch("run_android_coverage.subprocess.check_output") as adb, \
                 patch("run_android_coverage.subprocess.run") as run, \
                 patch("run_android_coverage.source_identity", return_value="mapped sources"), \
                 patch("run_android_coverage.coverage_identity", return_value={}), \
                 patch("run_android_coverage.archive_compiled_inputs", side_effect=archive), \
                 patch("run_android_coverage.verify_packaged_native_library"), \
                 patch.object(sys, "argv", ["coverage", "--compile-only", "--variant", "compat",
                     "--sdk-root", str(root / "sdk"), "--output", str(output)]):
                main()
            adb.assert_not_called()
            self.assertEqual(2, run.call_count)
            summary = json.loads((output / "matrix.json").read_text(encoding="utf-8"))
            self.assertIsNone(summary["emulator_api"])
            self.assertFalse(summary["all_four_target_met"])
            entry = summary["variants"]["compat"]
            snapshot = output / entry["compiled_snapshot"]
            self.assertNotIn("raw_snapshot", entry)
            self.assertNotIn("target_met", entry)
            self.assertTrue((snapshot / COMPILED_MANIFEST).is_file())
            self.assertFalse((snapshot / "manifest.json").exists())

    def test_replay_rejects_missing_or_empty_native_library_before_installing(self):
        from replay_android_coverage import main

        with TemporaryDirectory() as directory:
            root = Path(directory)
            source, output = root / "source", root / "output"
            inputs = source / "inputs"
            inputs.mkdir(parents=True)
            (inputs / "native_core_tests").write_bytes(b"fixture")
            manifest = {"variant": "compat", "archived_mappings": True, "source_files_sha256": "mapped"}
            for library in (None, b""):
                with self.subTest(library=library):
                    with ZipFile(inputs / "app.apk", "w") as apk:
                        apk.writestr("lib/x86_64/libandroidx.graphics.path.so", b"other library")
                        if library is not None:
                            apk.writestr("lib/x86_64/libairplay_native.so", library)
                    with patch("replay_android_coverage.validate_snapshots", return_value=(manifest, [22])), \
                         patch("replay_android_coverage.subprocess.check_output", side_effect=["22", "x86_64"]), \
                         patch("replay_android_coverage.subprocess.run") as run, \
                         patch("sys.stderr", new_callable=io.StringIO) as stderr, \
                         patch.object(sys, "argv", ["replay", "--serial", "emulator-5558", "--snapshot",
                             str(source), "--sdk-root", directory, "--output", str(output), "--collect-only"]):
                        with self.assertRaises(SystemExit) as error:
                            main()
                    self.assertEqual(2, error.exception.code)
                    self.assertIn("libairplay_native.so", stderr.getvalue())
                    self.assertFalse(output.exists())
                    run.assert_not_called()

    def test_collect_only_replay_archives_runtime_without_starting_gradle(self):
        for api in (22, 28):
            with self.subTest(api=api):
                self.assert_replay_runtime(api, compiled_only=False)

    def test_sealed_build_replay_reports_only_from_its_completed_runtime(self):
        self.assert_replay_runtime(28, compiled_only=True)

    def test_replay_can_include_api22_offline_diagnostics(self):
        self.assert_replay_runtime(22, compiled_only=True, legacy_offline=True)

    def test_replay_removes_packages_with_retained_data_before_runtime(self):
        self.assert_replay_runtime(37, compiled_only=False, retained=True)

    def assert_replay_runtime(self, api, *, compiled_only, retained=False, legacy_offline=False):
        import hashlib
        from replay_android_coverage import main

        with TemporaryDirectory(prefix="coverage-collect-only-") as directory:
            root = Path(directory)
            source, output = root / "source", root / "output"
            (source / "inputs").mkdir(parents=True)
            native = b"test executable"
            (source / "inputs/native_core_tests").write_bytes(native)
            with ZipFile(source / "inputs/app.apk", "w") as apk:
                apk.writestr("lib/x86_64/libairplay_native.so", b"fixture library")
            identity = dict.fromkeys(IDENTITY_KEYS, "fixture")
            manifest = {**identity, "variant": "compat", "emulator_api": 28,
                        "archived_mappings": True, "source_files_sha256": "mapped"}

            def freeze(_source, target):
                (target / "inputs").mkdir(parents=True)
                (target / "inputs/native_core_tests").write_bytes(native)
                return identity, hashlib.sha256(native).hexdigest()

            removed = []

            def runtime(command, **_options):
                if command[3] == "uninstall":
                    removed.append(command[4])
                    return
                if Path(command[1]).name == "merge_android_coverage.py":
                    self.assertTrue(compiled_only)
                    self.assertEqual(1, command.count("--snapshot"))
                    self.assertNotEqual(source, Path(command[command.index("--snapshot") + 1]))
                    report = Path(command[command.index("--output") + 1])
                    report.mkdir()
                    (report / "summary.json").write_text(json.dumps(
                        {"target_met": False, "android_and_jvm": {}, "native": {}}), encoding="utf-8")
                    return
                self.assertEqual("test_emulator.py", Path(command[1]).name)
                self.assertEqual(["com.buzincast.tv.test", "com.buzincast.tv"] if retained else [], removed)
                self.assertEqual(api >= 23 or legacy_offline, "--diagnostic-networks" in command)
                self.assertEqual("1800", command[command.index("--instrumentation-timeout") + 1])
                execution = Path(command[command.index("--output") + 1])
                profiles = execution / "coverage"
                profiles.mkdir(parents=True)
                (profiles / "run.ec").write_bytes(b"JVM")
                (profiles / "run.profraw").write_bytes(b"native")
                (execution / "results.json").write_text("[]", encoding="utf-8")

            args = ["replay", "--serial", "emulator-5558", "--snapshot", str(source),
                    "--sdk-root", directory, "--output", str(output), "--instrumentation-timeout", "1800"]
            if not compiled_only:
                args.append("--collect-only")
            if legacy_offline:
                args.append("--legacy-offline")
            def query(command, **_options):
                if command[-1] == "ro.build.version.sdk":
                    return str(api)
                if command[-1] == "ro.product.cpu.abi":
                    return "x86_64"
                self.assertEqual(["pm", "list", "packages", "-u", "com.buzincast.tv"], command[-5:])
                return ("package:com.buzincast.tv\npackage:com.buzincast.tv.test\n"
                        "package:com.buzincast.tv.deat\n") if retained else ""

            with patch("replay_android_coverage.replay_source", return_value=(manifest, compiled_only)), \
                 patch("replay_android_coverage.validate_snapshots", return_value=(manifest, [28])), \
                 patch("replay_android_coverage.copy_compiled_snapshot", side_effect=freeze), \
                 patch("replay_android_coverage.coverage_identity", return_value=identity), \
                 patch("replay_android_coverage.source_identity", return_value="mapped"), \
                 patch("replay_android_coverage.subprocess.check_output", side_effect=query), \
                 patch("replay_android_coverage.subprocess.run", side_effect=runtime) as run, \
                 patch.object(sys, "argv", args):
                main()
            self.assertEqual((2 if compiled_only else 1) + (2 if retained else 0), run.call_count)
            result = json.loads((output / "replay.json").read_text(encoding="utf-8"))
            item = result["variants"]["compat"]
            self.assertFalse(result["all_four_target_met"])
            self.assertEqual(compiled_only, "target_met" in item)
            snapshot = output / item["raw_snapshot"]
            self.assertEqual(b"JVM", (snapshot / "run.ec").read_bytes())
            self.assertEqual(b"native", (snapshot / "run.profraw").read_bytes())
            self.assertEqual(api, json.loads((snapshot / "manifest.json").read_text())["emulator_api"])

    def test_replay_rejects_a_physical_serial_before_reading_snapshots_or_sdk(self):
        script=Path(__file__).with_name("replay_android_coverage.py")
        result=subprocess.run([sys.executable,str(script),"--serial","192.0.2.10:5555",
            "--snapshot","missing","--output","unused"],capture_output=True,text=True)
        self.assertEqual(2,result.returncode)
        self.assertIn("Only an explicit emulator-<port> serial is permitted",result.stderr)
        self.assertNotIn("Traceback",result.stderr)

    @patch("test_emulator.time.sleep")
    def test_focus_query_waits_for_a_real_hierarchy_instead_of_empty_focus(self, _sleep):
        suite = Suite.__new__(Suite)
        suite.ui = Mock(side_effect=[UiUnavailable("opening settings"),
            ET.fromstring('<hierarchy><node focused="true" text="Cinema"/></hierarchy>')])
        self.assertEqual("Cinema", suite.focused())
        self.assertEqual(2, suite.ui.call_count)

    @patch("test_emulator.time.sleep")
    def test_cancel_reads_the_same_settled_settings_hierarchy(self, _sleep):
        suite = Suite.__new__(Suite)
        suite.start = Mock()
        suite.profile_focus = Mock()
        suite.key = Mock()
        suite.adb = Mock()
        suite.focused = Mock(return_value="Server name")
        suite.keyboard = Mock(side_effect=[True, False, False] * 3)
        dialog = ET.fromstring('<hierarchy><node class="android.widget.EditText" text="_AUTOTEST"/></hierarchy>')
        settled = ET.fromstring('<hierarchy><node text="Server name"/></hierarchy>')
        suite.ui = Mock(side_effect=[dialog, UiUnavailable("dialog closing"), settled] * 3)

        suite.edit_cancel()

        self.assertEqual(9, suite.ui.call_count)
        self.assertEqual(3, suite.start.call_count)
        self.assertEqual([call("shell", "input", "text", "_AUTOTEST")] * 3, suite.adb.call_args_list)

    @patch("test_emulator.time.sleep")
    def test_about_verifies_visible_details_from_one_hierarchy(self, _sleep):
        suite = Suite.__new__(Suite)
        suite.package = "com.buzincast.tv.deat"
        suite.adb = Mock(return_value="versionName=0.6.7-nodownload")
        suite.start = Mock()
        suite.activate = Mock()
        suite.key = Mock()
        suite.shot = Mock()
        about = ET.fromstring('<hierarchy><node text="Version 0.6.7-nodownload"/><node content-desc="Buzin Solutions®"/>'
                              '<node text="buzin.solutions"/><node text="Close"/></hierarchy>')
        licenses = ET.fromstring('<hierarchy><node text="GNU GPL v3"/><node text="jqssun"/></hierarchy>')
        home = ET.fromstring('<hierarchy><node text="Overview"/></hierarchy>')
        suite.ui = Mock(side_effect=[UiUnavailable("opening About"), about, licenses, about, home, about, home])

        with TemporaryDirectory() as output, patch("test_emulator.verify_about_logo") as verify:
            suite.out = Path(output)
            suite.about_version()
            verify.assert_called_once_with(suite.out / "about-company.png", about)
            self.assertEqual(ET.tostring(about, encoding="unicode"),
                             (suite.out / "about-company.xml").read_text(encoding="utf-8"))

        suite.start.assert_called_once_with("home")
        self.assertEqual([call("about-company"), call("about-licenses")], suite.shot.call_args_list)
        self.assertEqual(7, suite.ui.call_count)
        suite.activate.assert_any_call("Close", "Fechar")
        suite.key.assert_called_once_with(4)

    def test_appearance_modes_persist_verify_artwork_and_restore_preference(self):
        suite = Suite.__new__(Suite)
        suite.start = Mock()
        suite.activate = Mock()
        suite.setting = Mock()
        suite.shot = Mock()
        suite.saved_appearance = Mock(side_effect=["system", "light", "dark", "system"])
        about = ET.fromstring('<hierarchy><node content-desc="Buzin Solutions®" bounds="[10,20][166,74]"/>'
                              '<node text="buzin.solutions"/></hierarchy>')
        suite.ui = Mock(side_effect=[
            item
            for label in ("Light", "Dark", "Automatic (system)")
            for item in (ET.fromstring(f'<hierarchy><node text="{label}" selected="true"/></hierarchy>'), about)
        ])
        with TemporaryDirectory() as output, patch("test_emulator.verify_about_logo") as verify:
            suite.out = Path(output)
            suite.appearance_themes()
            self.assertEqual([call(suite.out / f"about-{mode}.png", about, expected_light=expected)
                              for mode, expected in (("light", True), ("dark", False), ("system", None))],
                             verify.call_args_list)
            self.assertTrue(all((suite.out / f"about-{mode}.xml").is_file()
                                for mode in ("light", "dark", "system")))
        self.assertEqual([call("settings"), call("home")] * 3, suite.start.call_args_list)
        suite.setting.assert_called_once_with("appearance_theme", "system")

    def test_launcher_uses_receiver_status_when_about_starts_below_the_fold(self):
        suite = Suite.__new__(Suite)
        suite.package = "com.buzincast.tv.deat"
        suite.setting = Mock()
        suite.adb = Mock()
        suite.debug = Mock(return_value={"serverState": "RUNNING"})
        suite.keyboard = Mock(return_value=False)
        suite.key = Mock()
        suite.shot = Mock()
        suite.activate = Mock()
        home = ET.fromstring('<hierarchy><node text="Ready to connect"/></hierarchy>')
        about = ET.fromstring('<hierarchy><node text="buzin.solutions"/></hierarchy>')
        suite.ui = Mock(side_effect=[home, home, about, home])

        suite.launcher_entry()

        suite.setting.assert_called_once_with("auto_start", "true")
        self.assertEqual([call("About BuzinCast", "Sobre o BuzinCast"), call("Close", "Fechar")],
                         suite.activate.call_args_list)
        self.assertEqual(4, suite.ui.call_count)

    def test_notification_prompt_denial_requires_android_button_live_receiver_and_restored_grant(self):
        for outcome in ("success", "no dialog", "still granted", "receiver stopped", "restore failed"):
            with self.subTest(outcome=outcome):
                suite = Suite.__new__(Suite)
                suite.package = "com.buzincast.tv.deat"
                suite.setting = Mock()
                suite.debug = Mock(return_value={"serverState": "STOPPED" if outcome == "receiver stopped" else "RUNNING"})
                controller = "com.android.permissioncontroller"
                prompt = ET.fromstring(f'<hierarchy><node package="{suite.package}" enabled="true" '
                    'resource-id="app:id/permission_deny_button" bounds="[1,1][5,5]"/>'
                    f'<node package="{controller}" resource-id="{controller}:id/permission_deny_button" '
                    'enabled="true" bounds="[40,60][60,80]"/></hierarchy>')
                home = ET.fromstring(f'<hierarchy><node package="{suite.package}"/></hierarchy>')
                suite.ui = Mock(side_effect=[home if outcome == "no dialog" else prompt, home])
                def wait(predicate, message, timeout=25):
                    result = predicate()
                    if not result:
                        raise AssertionError(message)
                    return result
                suite.wait = wait
                granted = True
                def adb(*args):
                    nonlocal granted
                    if args[:3] == ("shell", "pm", "grant"):
                        granted = outcome != "restore failed"
                    if args[:3] == ("shell", "pm", "revoke"):
                        granted = False
                    if args[:3] == ("shell", "am", "start"):
                        return "Status: ok"
                    if args[:3] == ("shell", "input", "tap"):
                        granted = outcome == "still granted"
                    if args[:3] == ("shell", "dumpsys", "package"):
                        return f"{NOTIFICATION_PERMISSION}: granted={str(granted).lower()}"
                    return ""
                suite.adb = Mock(side_effect=adb)
                if outcome == "success":
                    suite.notification_permission_dialog()
                else:
                    with self.assertRaisesRegex(AssertionError, {
                        "no dialog": "Missing Android notification prompt",
                        "still granted": "instead of denied",
                        "receiver stopped": "prevented receiver startup",
                        "restore failed": "was not restored",
                    }[outcome]):
                        suite.notification_permission_dialog()
                suite.adb.assert_any_call("shell", "pm", "grant", suite.package, NOTIFICATION_PERMISSION)
                self.assertEqual(outcome != "restore failed", granted)
                taps = [entry for entry in suite.adb.call_args_list if entry.args[:3] == ("shell", "input", "tap")]
                self.assertEqual([] if outcome == "no dialog" else [call("shell", "input", "tap", 50, 70)], taps)

    def test_local_network_case_restores_permission_after_a_failed_precondition(self):
        suite = Suite.__new__(Suite)
        suite.package = "com.buzincast.tv.deat"
        permission = "android.permission.ACCESS_LOCAL_NETWORK"
        suite.adb = Mock(return_value=f"{permission}: granted=true")

        with self.assertRaisesRegex(AssertionError, "granted=False"):
            suite.local_network_service_permission()

        self.assertEqual(call("shell", "pm", "grant", suite.package, permission), suite.adb.call_args)

    def test_local_network_dialog_denies_retries_and_grants_through_the_ui(self):
        suite = Suite.__new__(Suite)
        suite.package = "com.buzincast.tv.deat"
        suite.adb = Mock()
        suite.setting = Mock()
        suite.collect_coverage = Mock()
        suite.debug = Mock(side_effect=[{"serverState": "STOPPED"}, {"serverState": "RUNNING"}])
        suite.ui = Mock(side_effect=[ET.fromstring(tree) for tree in (
            '<hierarchy><node resource-id="controller:id/permission_deny_button" bounds="[0,10][20,30]"/></hierarchy>',
            '<hierarchy><node text="Allow" package="com.buzincast.tv.deat" bounds="[40,50][60,70]"/></hierarchy>',
            '<hierarchy><node resource-id="controller:id/permission_allow_button" bounds="[90,100][110,120]"/></hierarchy>',
        )])

        suite.local_network_permission_dialog()

        self.assertEqual([call("shell", "input", "tap", 10, 20), call("shell", "input", "tap", 50, 60),
                          call("shell", "input", "tap", 100, 110)],
                         [entry for entry in suite.adb.call_args_list if entry.args[:3] == ("shell", "input", "tap")])
        suite.collect_coverage.assert_called_once_with()
        self.assertEqual(2, suite.debug.call_count)

    def test_local_network_dialog_opens_settings_after_two_denials_and_awaits_recovery(self):
        suite = Suite.__new__(Suite)
        suite.package = "com.buzincast.tv.deat"
        permission = "android.permission.ACCESS_LOCAL_NETWORK"
        forbidden = ET.fromstring(
            '<hierarchy><node resource-id="controller:id/permission_deny_button" bounds="[0,10][20,30]"/></hierarchy>')
        suite.ui = Mock(side_effect=[
            forbidden,
            ET.fromstring('<hierarchy><node text="Allow" package="com.buzincast.tv.deat" bounds="[40,50][60,70]"/></hierarchy>'),
            ET.fromstring('<hierarchy><node resource-id="controller:id/permission_deny_and_dont_ask_again_button" bounds="[0,10][20,30]"/></hierarchy>'),
            ET.fromstring('<hierarchy><node text="Open settings" package="com.buzincast.tv.deat" bounds="[90,100][110,120]"/></hierarchy>'),
        ])
        suite.adb = Mock(return_value="mCurrentFocus=Window{com.android.settings/.Settings}")
        suite.setting = Mock()
        suite.collect_coverage = Mock()
        suite.debug = Mock(side_effect=[{"serverState": "STOPPED"}, {"serverState": "STOPPED"}, {"serverState": "RUNNING"}])

        suite.local_network_permission_dialog(open_settings=True)

        self.assertEqual([call("shell", "input", "tap", 10, 20), call("shell", "input", "tap", 50, 60),
                          call("shell", "input", "tap", 10, 20), call("shell", "input", "tap", 100, 110)],
                         [entry for entry in suite.adb.call_args_list if entry.args[:3] == ("shell", "input", "tap")])
        self.assertEqual([
            call("shell", "dumpsys", "window"),
            call("shell", "pm", "grant", suite.package, permission),
            call("shell", "input", "keyevent", 4),
            call("shell", "pm", "grant", suite.package, permission),
        ], suite.adb.call_args_list[-4:])
        self.assertEqual(3, suite.collect_coverage.call_count)
        self.assertEqual(3, suite.debug.call_count)

    def test_permission_cleanup_does_not_hide_the_original_emulator_failure(self):
        suite = Suite.__new__(Suite)
        suite.package = "com.buzincast.tv.deat"
        suite.setting = Mock()
        failed_dialog = RuntimeError("Android permission dialog crashed")
        suite.ui = Mock(side_effect=failed_dialog)

        def adb(*args):
            if args[:3] == ("shell", "pm", "grant"):
                raise RuntimeError("Android package service unavailable")
            return ""

        suite.adb = Mock(side_effect=adb)
        stderr = io.StringIO()
        with redirect_stderr(stderr), self.assertRaises(RuntimeError) as raised:
            suite.local_network_permission_dialog(open_settings=True)
        self.assertIs(failed_dialog, raised.exception)
        self.assertIn("Android package service unavailable", stderr.getvalue())

    @patch("test_emulator.time.sleep")
    @patch("test_emulator.time.monotonic", side_effect=[0, 0, 20])
    def test_persistent_missing_hierarchy_cannot_be_reported_as_empty_focus(self, _clock, _sleep):
        suite = Suite.__new__(Suite)
        suite.ui = Mock(side_effect=UiUnavailable("missing hierarchy"))
        with self.assertRaisesRegex(AssertionError, "Accessibility unavailable while reading focus.*missing hierarchy"):
            suite.focused()

    @patch("test_emulator.time.sleep")
    def test_activation_waits_for_valid_focus_without_sending_blind_navigation(self, _sleep):
        suite = Suite.__new__(Suite)
        focused = ET.fromstring('<hierarchy><node focused="true" focusable="true" content-desc="Next"/></hierarchy>')
        suite.ui = Mock(side_effect=[UiUnavailable("recomposing"), focused])
        suite.key = Mock()
        suite.activate("Next", description=True)
        self.assertEqual(2, suite.ui.call_count)
        suite.key.assert_called_once_with(23)

    @patch("test_emulator.time.sleep")
    @patch("test_emulator.time.monotonic", side_effect=[0, 0, 20])
    def test_activation_still_fails_when_accessibility_never_becomes_available(self, _clock, _sleep):
        suite = Suite.__new__(Suite)
        suite.ui = Mock(side_effect=UiUnavailable("missing hierarchy"))
        suite.key = Mock()
        with self.assertRaisesRegex(AssertionError, "Accessibility unavailable.*missing hierarchy"):
            suite.activate("Next", description=True)
        suite.key.assert_not_called()

    def test_calibration_opens_through_the_tools_control(self):
        suite = Suite.__new__(Suite)
        for operation in ("start", "activate", "wait", "key", "shot", "setting"):
            setattr(suite, operation, Mock())
        suite.debug = Mock(return_value={"margin": 3})

        suite.calibration()

        suite.start.assert_called_once_with("tools")
        self.assertEqual([call("Calibrate picture", "Calibrar imagem", "Bild kalibrieren")] * 4,
                         suite.activate.call_args_list)
        suite.debug.assert_called_once_with()
        self.assertEqual(call("tv_margin", 3), suite.setting.call_args)

    def test_calibration_keys_wait_for_draft_and_restore_original_setting(self):
        suite = Suite.__new__(Suite)
        suite.package = "com.buzincast.tv"
        for operation in ("start", "activate", "key", "shot", "setting"):
            setattr(suite, operation, Mock())
        suite.debug = Mock(return_value={"margin": 3})
        suite.adb = Mock()
        observed = []
        suite.wait = Mock(side_effect=lambda predicate, message, *args, **kwargs: observed.append(message))
        suite.calibration()
        drafts = [message for message in observed if "draft margin" in message]
        expected = [2, 3, 4, 4, 3, 4] + [max(0, 4-i) for i in range(1, 16)] + [0] + [min(10, i) for i in range(1, 16)]
        self.assertEqual([f"Calibration preview did not show draft margin {value}%" for value in expected], drafts)
        self.assertEqual(4, observed.count("Calibration did not return to Tools"))
        self.assertEqual([call("tv_margin", "2"), call("tv_margin", 3)], suite.setting.call_args_list)

    @patch("test_emulator.time.sleep")
    def test_instrumentation_checkpoint_retries_only_reading_same_bytes_after_offline(self, sleep):
        with TemporaryDirectory() as directory:
            suite = Suite.__new__(Suite)
            suite.package = "com.buzincast.tv"
            suite.out = Path(directory)
            suite.checkpoint = 4
            suite.adb = Mock(side_effect=[b"android-five", RuntimeError("ADB failed: error: device offline\n"), b"native-five"])
            suite.instrumentation_checkpoint()
            self.assertEqual(5, suite.checkpoint)
            self.assertEqual(b"android-five", (suite.out / "coverage/5-android.ec").read_bytes())
            self.assertEqual(b"native-five", (suite.out / "coverage/5-native.profraw").read_bytes())
            self.assertEqual(suite.adb.call_args_list[1], suite.adb.call_args_list[2])
            self.assertTrue(all(c.args[:4] == ("exec-out", "run-as", suite.package, "cat")
                                for c in suite.adb.call_args_list))
            sleep.assert_called_once_with(2)

    @patch("test_emulator.time.sleep")
    def test_instrumentation_checkpoint_fails_if_offline_persists_or_data_is_missing(self, sleep):
        for failure, calls in [(RuntimeError("ADB failed: error: device offline"), 5),
                               (RuntimeError("ADB failed: file not found"), 1), (b"", 1)]:
            with self.subTest(failure=failure), TemporaryDirectory() as directory:
                suite = Suite.__new__(Suite)
                suite.package = "com.buzincast.tv"
                suite.out = Path(directory)
                suite.checkpoint = 0
                suite.adb = Mock(side_effect=[failure] * calls)
                with self.assertRaises((RuntimeError, AssertionError)):
                    suite.instrumentation_checkpoint()
                self.assertEqual(calls, suite.adb.call_count)
                self.assertFalse((suite.out / "coverage/1-android.ec").exists())

    def test_archived_source_changes_cannot_keep_a_valid_compilation_fingerprint(self):
        with TemporaryDirectory(prefix="coverage-source-fingerprint-") as directory:
            snapshot = Path(directory)/"original"
            for name in ("app", "core", "domain"):
                classes = snapshot/"classes"/name
                classes.mkdir(parents=True)
                (classes/"Fixture.class").write_bytes(b"compiled fixture")
                sources = snapshot/"sources"/name
                sources.mkdir(parents=True)
                (sources/"Fixture.kt").write_text("// source fixture", encoding="utf-8")
            native = snapshot/"sources/native/bridge.cpp"
            native.parent.mkdir()
            native.write_text("// native fixture", encoding="utf-8")
            inputs = snapshot/"inputs"
            inputs.mkdir()
            for name in ("app.apk", "test.apk", "libairplay_native.so", "native_core_tests"):
                (inputs/name).write_bytes(name.encode())
            identity = coverage_identity(snapshot,snapshot,inputs/"app.apk",inputs/"test.apk",archive=snapshot)
            runner = "INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\n"
            results = [{"test":name,"passed":True,"runner":runner} for name in sorted(COVERAGE_REQUIRED_RESULTS)]
            (snapshot/"results.json").write_text(json.dumps(results),encoding="utf-8")
            # This gate checks identities; the report tools parse execution bytes later.
            for name in ("android.ec","native.profraw","core.exec","domain.exec"):
                (snapshot/name).write_bytes(b"execution fixture")
            manifest = {"variant":"compat","emulator_api":22,"archived_mappings":True,
                "source_files_sha256":source_identity(snapshot,archive=snapshot),
                "compiled_auxiliary_sha256":compiled_auxiliary_hashes(snapshot),**identity}
            (snapshot/"manifest.json").write_text(json.dumps(manifest),encoding="utf-8")
            validate_snapshots([snapshot])

            replay = Path(directory)/"replay"
            shutil.copytree(snapshot, replay)
            replay_manifest = {**manifest,"emulator_api":28}
            (replay/"manifest.json").write_text(json.dumps(replay_manifest),encoding="utf-8")
            self.assertEqual([22,28],validate_snapshots([snapshot,replay])[1])

            replay_native = replay/"sources/native/bridge.cpp"
            replay_native.write_text("// independently archived revision",encoding="utf-8")
            changed_sources = {**replay_manifest,"source_files_sha256":source_identity(replay,archive=replay)}
            (replay/"manifest.json").write_text(json.dumps(changed_sources),encoding="utf-8")
            validate_snapshots([replay])
            with self.assertRaisesRegex(ValueError,"different archived sources or compiled test inputs"):
                validate_snapshots([snapshot,replay])

            shutil.copyfile(native, replay_native)
            (replay/"core.exec").write_bytes(b"different unit test execution")
            changed_tests = {**replay_manifest,"compiled_auxiliary_sha256":compiled_auxiliary_hashes(replay)}
            (replay/"manifest.json").write_text(json.dumps(changed_tests),encoding="utf-8")
            validate_snapshots([replay])
            with self.assertRaisesRegex(ValueError,"different archived sources or compiled test inputs"):
                validate_snapshots([snapshot,replay])

            native.write_text("// changed after compilation",encoding="utf-8")
            with self.assertRaisesRegex(ValueError,"Archived production sources"):
                validate_snapshots([snapshot])

    @patch("test_emulator.time.sleep")
    def test_wait_does_not_accept_an_empty_xml_element_as_ready(self, _sleep):
        suite = Suite.__new__(Suite)
        complete = ET.fromstring("<hierarchy><node/></hierarchy>")
        predicate = Mock(side_effect=[ET.fromstring("<hierarchy/>"), complete])
        self.assertIs(complete, suite.wait(predicate, "Screen did not become ready"))
        self.assertEqual(2, predicate.call_count)

    @patch("test_emulator.time.sleep")
    def test_profile_transition_requires_a_complete_persisted_value(self, _sleep):
        suite = Suite.__new__(Suite)
        suite.package = "com.buzincast.tv"
        suite.adb = Mock(side_effect=["", "<map><string", '<map><string name="experience_profile">Cinema</string></map>'])
        self.assertTrue(suite.wait(lambda: suite.saved_profile() == "Cinema", "Profile not saved"))
        self.assertEqual(3, suite.adb.call_count)
        suite.adb = Mock(return_value="<map/>")
        self.assertEqual("Padrão", suite.saved_profile())
        suite.adb = Mock(return_value="<unexpected/>")
        with self.assertRaises(UiUnavailable):
            suite.saved_profile()
        suite.adb = Mock(side_effect=RuntimeError("device disconnected"))
        with self.assertRaisesRegex(RuntimeError, "device disconnected"):
            suite.saved_profile()

    def test_acceptance_requires_every_metric_and_real_nonzero_mapping(self):
        jvm={name:{"covered":1,"total":1} for name in ("INSTRUCTION","BRANCH","LINE","COMPLEXITY","METHOD","CLASS")}
        native={name:{"covered":1,"total":1} for name in ("branches","functions","instantiations","lines","mcdc","regions")}
        self.assertTrue(coverage_target_met(jvm,native))
        self.assertFalse(coverage_target_met({**jvm,"BRANCH":{"covered":0,"total":1}},native))
        for changed_jvm,changed_native in (({key:value for key,value in jvm.items() if key!="BRANCH"},native),
                                           (jvm,{key:value for key,value in native.items() if key!="mcdc"})):
            with self.assertRaisesRegex(ValueError,"metrics missing"):
                coverage_target_met(changed_jvm,changed_native)
        with self.assertRaisesRegex(ValueError,"no mapped code"):
            coverage_target_met(jvm,{**native,"mcdc":{"covered":0,"total":0}})
        with self.assertRaisesRegex(ValueError,"invalid coverage counters"):
            coverage_target_met(jvm,{**native,"mcdc":{"covered":2,"total":1}})

    def test_merging_rejects_changed_editions_mappings_and_incomplete_test_evidence(self):
        with TemporaryDirectory(prefix="coverage-merge-") as directory:
            snapshots=[Path(directory)/"api22",Path(directory)/"api28"]
            runner="INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\n"
            results=[{"test":"Android socket integration","passed":True,"runner":runner},
                     {"test":"C++ unit concurrency and timing","passed":True},
                     {"test":"media remote controls and rendered captions","passed":True}]
            results += [{"test":name,"passed":True} for name in sorted(
                COVERAGE_REQUIRED_RESULTS - {result["test"] for result in results})]
            identity={key:"a"*64 for key in IDENTITY_KEYS}
            identity["class_counts"]={"app":1,"app-kotlin":0,"core":1,"domain":1}
            for snapshot,api in zip(snapshots,[22,28]):
                snapshot.mkdir()
                (snapshot/"manifest.json").write_text(json.dumps({"variant":"compat","emulator_api":api,**identity}),encoding="utf-8")
                (snapshot/"results.json").write_text(json.dumps(results),encoding="utf-8")
                (snapshot/"android.ec").write_bytes(b"raw data is parsed by JaCoCo later")
                (snapshot/"native.profraw").write_bytes(b"raw data is parsed by LLVM later")
            _,apis=validate_snapshots(snapshots)
            self.assertEqual([22,28],apis)
            manifest_file = snapshots[1] / "manifest.json"
            base_manifest = json.loads(manifest_file.read_text(encoding="utf-8"))
            for api in (32, 33, 37):
                manifest_file.write_text(json.dumps({**base_manifest, "emulator_api": api}), encoding="utf-8")
                if api < 33:
                    self.assertEqual([22, api], validate_snapshots(snapshots)[1])
                else:
                    with self.assertRaisesRegex(ValueError, "notification denial check"):
                        validate_snapshots(snapshots)
            permission_results = [
                {"test": name, "passed": True} for name in (*LOCAL_NETWORK_CHECKS, NOTIFICATION_CHECK)
            ]
            for missing in LOCAL_NETWORK_CHECKS:
                (snapshots[1] / "results.json").write_text(json.dumps(
                    results + [result for result in permission_results if result["test"] != missing]
                ), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "all local network permission checks"):
                    validate_snapshots(snapshots)
            (snapshots[1] / "results.json").write_text(
                json.dumps(results + permission_results), encoding="utf-8"
            )
            self.assertEqual([22, 37], validate_snapshots(snapshots)[1])
            manifest_file.write_text(json.dumps(base_manifest), encoding="utf-8")
            for missing in COVERAGE_REQUIRED_RESULTS:
                (snapshots[1]/"results.json").write_text(json.dumps(
                    [result for result in results if result["test"] != missing]),encoding="utf-8")
                with self.assertRaisesRegex(ValueError,"completed instrumented/native/extended UI run"):
                    validate_snapshots(snapshots)
            (snapshots[1]/"results.json").write_text(json.dumps(results),encoding="utf-8")
            second=snapshots[1]/"manifest.json"
            valid=second.read_text(encoding="utf-8")
            for change in ({"variant":"deat"},{"class_files_sha256":"changed"}):
                second.write_text(json.dumps({**json.loads(valid),**change}),encoding="utf-8")
                with self.assertRaisesRegex(ValueError,"different variants or compiled inputs"):
                    validate_snapshots(snapshots)
            second.write_text(valid,encoding="utf-8")
            results[0]["test_class"] = "example.ReceiverContract#singleCase"
            (snapshots[1]/"results.json").write_text(json.dumps(results),encoding="utf-8")
            with self.assertRaisesRegex(ValueError,"full Android instrumentation suite"):
                validate_snapshots(snapshots)
            del results[0]["test_class"]
            results[0]["runner"]=runner.replace("STATUS_CODE: 0","STATUS_CODE: -4")
            (snapshots[1]/"results.json").write_text(json.dumps(results),encoding="utf-8")
            with self.assertRaisesRegex(ValueError,"skipped tests"):
                validate_snapshots(snapshots)

    def test_provenance_reads_long_live_classes_and_preserves_the_full_inventory(self):
        with TemporaryDirectory(prefix="coverage-live-classes-") as directory:
            root=Path(directory)
            build=root/"app/build-coverage"
            snapshot=root/"snapshot"
            leaf="Dagger"+"GeneratedComponent"*9+"$SwitchingProvider.class"
            app_classes=build/"intermediates/classes/debug/transformDebugClassesWithAsm/dirs"
            long_class=app_classes/"io/github/jqssun/airplay"/leaf
            self.assertGreater(len(str(long_class)),260)
            self.assertLess(len(leaf),256)
            classes=[app_classes/"App.class",long_class,
                     build/"tmp/kotlin-classes/debug/Kotlin.class",
                     root/"receiver-core/build/classes/kotlin/main/Core.class",
                     root/"dlna-domain/build/classes/kotlin/main/Domain.class"]
            apk=build/"app.apk";test_apk=build/"test.apk"
            native=build/"intermediates/cxx/Debug/fixture/obj/x86_64/libairplay_native.so"
            try:
                for file in [apk,test_apk,native,*classes]:
                    actual=filesystem_path(file)
                    actual.parent.mkdir(parents=True,exist_ok=True)
                    actual.write_bytes(b"original compiled content")
                for module in ("app","receiver-core","dlna-domain"):
                    source=root/module/"src/main/kotlin/Source.kt"
                    source.parent.mkdir(parents=True,exist_ok=True)
                    source.write_text("// production source",encoding="utf-8")
                    if module!="app":
                        execution=root/module/"build/jacoco/test.exec"
                        execution.parent.mkdir(parents=True,exist_ok=True)
                        execution.write_bytes(b"unit execution data")
                native_source=root/"app/src/main/cpp/native_bridge.cpp"
                native_source.parent.mkdir(parents=True)
                native_source.write_text("// native production source",encoding="utf-8")
                baseline=coverage_identity(root,build,apk,test_apk)
                self.assertEqual({"app":2,"app-kotlin":1,"core":1,"domain":1},baseline["class_counts"])
                filesystem_path(long_class).write_bytes(b"changed generated class")
                self.assertNotEqual(baseline["class_files_sha256"],
                                    coverage_identity(root,build,apk,test_apk)["class_files_sha256"])
                filesystem_path(long_class).write_bytes(b"original compiled content")
                snapshot.mkdir()
                archive_compiled_inputs(root,build,apk,test_apk,snapshot,baseline,
                                        expected_sources=source_identity(root))
                self.assertEqual(baseline,coverage_identity(root,build,apk,test_apk,archive=snapshot))
            finally:
                # Both trees belong to this temporary fixture, including long children.
                for owned in (build,snapshot):
                    self.assertTrue(owned.resolve().is_relative_to(root.resolve()))
                    if filesystem_path(owned).exists():shutil.rmtree(filesystem_path(owned))

    def test_provenance_detects_changed_compiled_inputs_and_missing_module_inventory(self):
        with TemporaryDirectory(prefix="coverage-provenance-") as directory:
            root=Path(directory)
            build=root/"app/build-coverage"
            apk=build/"app.apk"
            test_apk=build/"test.apk"
            classes=[build/"intermediates/classes/debug/transformDebugClassesWithAsm/dirs/App.class",
                     root/"receiver-core/build/classes/kotlin/main/Core.class",
                     root/"dlna-domain/build/classes/kotlin/main/Domain.class"]
            native=build/"intermediates/cxx/Debug/fixture/obj/x86_64/libairplay_native.so"
            for file in [apk,test_apk,native,*classes]:
                file.parent.mkdir(parents=True,exist_ok=True)
                file.write_bytes(b"original compiled content")
            baseline=coverage_identity(root,build,apk,test_apk)
            for name,module in (("app","app"),("core","receiver-core"),("domain","dlna-domain")):
                source=root/module/"src/main/kotlin/Source.kt"
                source.parent.mkdir(parents=True,exist_ok=True)
                source.write_text("// production source",encoding="utf-8")
                if name!="app":
                    execution=root/module/"build/jacoco/test.exec"
                    execution.parent.mkdir(parents=True,exist_ok=True)
                    execution.write_bytes(b"unit execution data")
            native_source=root/"app/src/main/cpp/native_bridge.cpp"
            native_source.parent.mkdir(parents=True)
            native_source.write_text("// native production source",encoding="utf-8")
            snapshot=root/"snapshot"
            snapshot.mkdir()
            source_fingerprint = source_identity(root)
            archive_compiled_inputs(root,build,apk,test_apk,snapshot,baseline,expected_sources=source_fingerprint)
            self.assertEqual(baseline,coverage_identity(root,build,apk,test_apk,archive=snapshot))
            self.assertEqual(source_fingerprint,source_identity(root,archive=snapshot))
            # Match deep Hilt class names beneath a long user-selected report path.
            long_snapshot=root/('report-'+'x'*95)/('cohort-'+'y'*95)/'snapshot'
            self.assertGreater(len(str(long_snapshot/'classes/app/App.class')),260)
            long_snapshot=filesystem_path(long_snapshot)
            try:
                long_snapshot.mkdir(parents=True)
                archive_compiled_inputs(root,build,apk,test_apk,long_snapshot,baseline,expected_sources=source_fingerprint)
                self.assertEqual(baseline,coverage_identity(root,build,apk,test_apk,archive=long_snapshot))
                self.assertEqual(source_fingerprint,source_identity(root,archive=long_snapshot))
            finally:
                shutil.rmtree(filesystem_path(root/('report-'+'x'*95)))
            native_source.write_text("// changed during compilation",encoding="utf-8")
            changed_snapshot=root/"changed-snapshot"
            changed_snapshot.mkdir()
            with self.assertRaisesRegex(RuntimeError,"Production sources changed during compilation"):
                archive_compiled_inputs(root,build,apk,test_apk,changed_snapshot,baseline,expected_sources=source_fingerprint)
            self.assertFalse((changed_snapshot/"inputs").exists())
            native_source.write_text("// native production source",encoding="utf-8")
            for file in [apk,test_apk,native,*classes]:
                file.write_bytes(b"changed compiled content")
                self.assertNotEqual(baseline,coverage_identity(root,build,apk,test_apk))
                file.write_bytes(b"original compiled content")
            (build/"irrelevant.log").write_text("diagnostic only",encoding="utf-8")
            self.assertEqual(baseline,coverage_identity(root,build,apk,test_apk))
            classes[1].unlink()
            self.assertEqual(baseline,coverage_identity(root,build,apk,test_apk,archive=snapshot))
            with self.assertRaisesRegex(RuntimeError,"Compiled application/core/domain classes"):
                coverage_identity(root,build,apk,test_apk)

    @patch("test_emulator.time.sleep")
    def test_wait_retries_unavailable_ui_without_counting_it_as_dialog_absence(self, _sleep):
        suite=Suite.__new__(Suite)
        predicate=Mock(side_effect=[UiUnavailable("transition"),False,"real screen"])
        self.assertEqual("real screen",suite.wait(predicate,"No stable screen"))
        self.assertEqual(3,predicate.call_count)

    def test_coverage_rejects_ignored_or_assumption_skipped_instrumentation_tests(self):
        for skipped in (-3,-4):
            output=f"INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: {skipped}\nOK (1 test)\n"
            with self.assertRaisesRegex(AssertionError,"without skips or assumptions"):
                validate_instrumentation_output(output,require_all=True)
            validate_instrumentation_output(output,require_all=False)

    def test_coverage_requires_one_success_for_every_started_test(self):
        valid="INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"
        validate_instrumentation_output(valid,require_all=True)
        with self.assertRaises(AssertionError):
            validate_instrumentation_output(valid.replace("OK (1 test)","OK (2 tests)"),require_all=True)
        with self.assertRaises(AssertionError):
            validate_instrumentation_output("FAILURES!!!",require_all=True)

    @patch("test_emulator.time.sleep")
    def test_failed_dump_cannot_return_stale_screen(self, _sleep):
        suite=Suite.__new__(Suite)
        suite.adb=Mock(side_effect=["ERROR: null root node", "UI hierarchy dumped", '<hierarchy><node text="Current screen"/></hierarchy>'])
        tree=suite.ui()
        self.assertEqual("Current screen",Suite.texts(tree).strip())
        # The failed dump must not read the previously written device XML.
        self.assertEqual("uiautomator",suite.adb.call_args_list[1].args[1])

    @patch("test_emulator.time.sleep")
    @patch("test_emulator.subprocess.run")
    def test_silent_dump_exit_retries_but_other_adb_failures_are_reported(self, run, _sleep):
        suite = Suite.__new__(Suite)
        suite.args = argparse.Namespace(adb="adb", serial="emulator-5554")
        silent = subprocess.CompletedProcess([], 1, b"", b"")
        run.side_effect = [
            silent,
            subprocess.CompletedProcess([], 0, b"UI hierarchy dumped", b""),
            subprocess.CompletedProcess([], 0, b'<hierarchy><node text="Fresh screen"/></hierarchy>', b""),
            silent,
            subprocess.CompletedProcess([], 1, b"", b"device offline"),
        ]
        self.assertEqual("Fresh screen", Suite.texts(suite.ui()).strip())
        self.assertEqual("uiautomator", run.call_args_list[1].args[0][4])
        self.assertEqual(["exec-out", "cat", "/data/local/tmp/buzin-test.xml"], run.call_args_list[2].args[0][3:])
        with self.assertRaises(RuntimeError):
            suite.adb("shell", "getprop")
        with self.assertRaisesRegex(RuntimeError, "device offline"):
            suite.ui()

    @patch("test_emulator.time.sleep")
    def test_malformed_or_empty_tree_cannot_prove_dialog_closed(self, _sleep):
        suite=Suite.__new__(Suite)
        suite.adb=Mock(side_effect=["UI hierarchy dumped", "<hierarchy/>", "UI hierarchy dumped", "<broken", "UI hierarchy dumped", '<hierarchy><node text="Dialog remains open"/></hierarchy>'])
        self.assertIn("Dialog remains open",Suite.texts(suite.ui()))

    @patch("test_emulator.time.sleep")
    def test_persistent_dump_failure_is_a_failure_not_empty_success(self, _sleep):
        suite=Suite.__new__(Suite)
        suite.adb=Mock(return_value="ERROR: null root node")
        with self.assertRaisesRegex(AssertionError,"nonempty accessibility hierarchy"):
            suite.ui()

    def test_regional_identity_requires_recording_policy_assertions(self):
        with self.assertRaisesRegex(ValueError,"DE/AT must be tested with --no-download"):
            Suite(argparse.Namespace(serial="emulator-5558",package="com.buzincast.tv.deat",no_download=False))

    def test_matrix_rejects_physical_target_before_any_sdk_or_device_access(self):
        script=Path(__file__).with_name("run_android_coverage.py")
        result=subprocess.run([sys.executable,str(script),"--serial","192.0.2.10:5555"],capture_output=True,text=True)
        self.assertEqual(2,result.returncode)
        self.assertIn("Only an explicit emulator-<port> serial is permitted",result.stderr)
        self.assertNotIn("Traceback",result.stderr)

    def test_matrix_accepts_only_positive_instrumentation_timeouts(self):
        script = Path(__file__).with_name("run_android_coverage.py")
        command = [sys.executable, str(script), "--serial", "192.0.2.10:5555", "--instrumentation-timeout"]
        invalid = subprocess.run([*command, "0"], capture_output=True, text=True)
        self.assertEqual(2, invalid.returncode)
        self.assertIn("argument --instrumentation-timeout", invalid.stderr)

        valid = subprocess.run([*command, "1800"], capture_output=True, text=True)
        self.assertEqual(2, valid.returncode)
        self.assertIn("Only an explicit emulator-<port> serial is permitted", valid.stderr)


if __name__=="__main__":
    unittest.main()
