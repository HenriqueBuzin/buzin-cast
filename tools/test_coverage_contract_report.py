"""Focused coverage measurement never accepts failed or mismatched evidence."""
import hashlib
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from ci_android_contracts import BASE, variant_package
from ci_contract_report import selected_profiles, verify_origin, expected_platform, paths, measure
from test_coverage_contracts import transcript


class FocusedCoverageReportTests(unittest.TestCase):
    def setUp(self):
        self.directory = TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.output = Path(self.directory.name)
        self.sources = self.output / "source"
        self.destination = self.output / "selected"
        for directory in (self.sources, self.destination, self.output / "coverage"):
            directory.mkdir()
        self.suites = (("First", None), ("Second", "chosen"), ("Third", None))
        self.entries = []
        for name, _ in self.suites:
            (self.sources / f"{name}.kt").write_text("@Test fun chosen() {}")
            (self.output / f"{name}.txt").write_text(transcript((BASE + name, "chosen")))
            entry = {"class": BASE + name, "passed": True, "expected": 1, "executed": 1,
                     "profiles": {}, "profile_sha256": {}}
            for profile in ("android.ec", "native.profraw"):
                data = f"{name}/{profile}".encode()
                (self.output / "coverage" / f"{name}-{profile}").write_bytes(data)
                entry["profiles"][profile] = len(data)
                entry["profile_sha256"][profile] = hashlib.sha256(data).hexdigest()
            self.entries.append(entry)

    def select(self):
        (self.output / "results.json").write_text(json.dumps(self.entries))
        return selected_profiles(self.output, self.destination, self.sources, self.suites)

    def test_partial_result_uses_only_successful_sealed_pairs(self):
        self.entries[1]["passed"] = False
        self.entries.pop()
        (self.output / "coverage" / "stale.android.ec").write_bytes(b"stale")
        included, omitted = self.select()
        self.assertEqual([BASE + "First"], [entry["class"] for entry in included])
        self.assertEqual(["did not pass", "not executed"], [entry["reason"] for entry in omitted])
        self.assertEqual({"First-android.ec", "First-native.profraw"},
                         {file.name for file in self.destination.iterdir()})

    def test_planned_or_interrupted_groups_cannot_measure_even_with_stale_raw_pairs(self):
        self.entries[1].update(state="running", passed=False)
        self.entries[2].update(state="not_run", passed=False)
        included, omitted = self.select()
        self.assertEqual([BASE + "First"], [entry["class"] for entry in included])
        self.assertEqual(["no finalized runtime evidence", "not executed"],
                         [entry["reason"] for entry in omitted])
        self.assertEqual({"First-android.ec", "First-native.profraw"},
                         {file.name for file in self.destination.iterdir()})
        for index in (1, 2):
            self.entries[index]["passed"] = True
            with self.assertRaisesRegex(ValueError, "Non-terminal result"):
                self.select()
            self.entries[index]["passed"] = False

    def test_rejects_substituted_bytes_even_at_same_size(self):
        path = self.output / "coverage" / "First-native.profraw"
        path.write_bytes(b"X" * path.stat().st_size)
        with self.assertRaisesRegex(ValueError, "Profile identity mismatch"):
            self.select()

    def test_rejects_missing_pair_and_duplicate_inventory(self):
        self.entries[0]["profile_sha256"].pop("android.ec")
        with self.assertRaisesRegex(ValueError, "Incomplete profile pair"):
            self.select()
        self.entries[1] = self.entries[0]
        with self.assertRaisesRegex(ValueError, "Unexpected or duplicate"):
            self.select()

    def test_green_entry_does_not_override_failed_transcript(self):
        path = self.output / "First.txt"
        path.write_text(path.read_text().replace("STATUS_CODE: 0", "STATUS_CODE: -3"))
        with self.assertRaises(AssertionError):
            self.select()

    def test_no_passes_cannot_be_measured(self):
        for entry in self.entries:
            entry["passed"] = False
        with self.assertRaisesRegex(ValueError, "No passing"):
            self.select()

    def test_origin_requires_exact_platform_and_installed_build(self):
        for variant in ("compat", "compat-deat"):
            with self.subTest(variant=variant):
                identity = {"variant": variant, "apk_sha256": "a" * 64,
                            "test_apk_sha256": "b" * 64, "class_files_sha256": "c" * 64}
                platform_file = self.output / "platform.txt"
                platform_file.write_text(expected_platform(variant))
                (self.output / "coverage-build-identity.json").write_text(json.dumps(identity))
                path = self.output / "apk-sha256.txt"
                _, apk, test_apk = paths(Path(), variant)
                original = (identity["apk_sha256"] + f"  {apk.as_posix()}\n" +
                            identity["test_apk_sha256"] + f"  {test_apk.as_posix()}\n")
                path.write_text(original)
                package = variant_package(variant)
                instrumentation = self.output / "installed-instrumentation.txt"
                runner = f"instrumentation:{package}.test/androidx.test.runner.AndroidJUnitRunner (target={package})\n"
                instrumentation.write_text(runner)
                verify_origin(self.output, identity, variant)
                with self.assertRaisesRegex(ValueError, "identity changed"):
                    verify_origin(self.output, identity | {"class_files_sha256": "d" * 64}, variant)
                other = "compat-deat" if variant == "compat" else "compat"
                with self.assertRaisesRegex(ValueError, "Only the API22"):
                    verify_origin(self.output, identity, other)
                with self.assertRaisesRegex(ValueError, "build variant"):
                    verify_origin(self.output, identity | {"variant": other}, variant)
                path.write_text(original.replace("b" * 64, "e" * 64))
                with self.assertRaisesRegex(ValueError, "Installed APK identity"):
                    verify_origin(self.output, identity, variant)
                path.write_text(original)
                instrumentation.write_text(runner.replace(package, variant_package(other)))
                with self.assertRaisesRegex(ValueError, "Installed instrumentation"):
                    verify_origin(self.output, identity, variant)
                instrumentation.write_text(runner)
                platform_file.write_text(expected_platform(variant).replace("22", "25"))
                with self.assertRaisesRegex(ValueError, "Only the API22"):
                    verify_origin(self.output, identity, variant)

    def test_measurement_uses_matching_regional_gradle_and_native_arguments(self):
        for variant in ("compat", "compat-deat"):
            with self.subTest(variant=variant), TemporaryDirectory() as directory:
                root = Path(directory)
                regional = variant == "compat-deat"
                output = root / "evidence"
                output.mkdir()
                (root / "gradle").mkdir()
                (root / "gradle/libs.versions.toml").write_text('ndk = "fixture"\n')
                key = root / "app/src/main/assets/AppstoreAuthenticationKey.pem"
                key.parent.mkdir(parents=True)
                key.write_bytes(b"public debug fixture")
                build, apk, test_apk = paths(root, variant)
                xml = build / "reports/jacoco/fullCoverageReport/fullCoverageReport.xml"
                xml.parent.mkdir(parents=True)
                xml.write_text("<report/>")
                identity = {"variant": variant, "apk_sha256": "a" * 64, "test_apk_sha256": "b" * 64}
                (output / "platform.txt").write_text(expected_platform(variant))
                (output / "coverage-build-identity.json").write_text(json.dumps(identity))
                (output / "apk-sha256.txt").write_text(
                    identity["apk_sha256"] + f"  {apk.relative_to(root).as_posix()}\n" +
                    identity["test_apk_sha256"] + f"  {test_apk.relative_to(root).as_posix()}\n")
                package = variant_package(variant)
                (output / "installed-instrumentation.txt").write_text(
                    f"instrumentation:{package}.test/androidx.test.runner.AndroidJUnitRunner (target={package})\n")
                binary = build / "libairplay_native.so"
                commands = []
                def run(command, **kwargs):
                    commands.append((command, kwargs))
                    if "collect_native_coverage.py" in command[1]:
                        report = output / "partial-coverage"
                        (report / "native.json").write_text("{}")
                        metric = {"sample": {"covered": 1, "total": 2, "percent": 50}}
                        (report / "summary.json").write_text(json.dumps({"android_and_jvm": metric, "native": metric}))
                with patch.dict(os.environ, {"ANDROID_HOME": str(root / "sdk"), "GITHUB_STEP_SUMMARY": ""}), \
                        patch("ci_contract_report.build_identity", return_value=identity), \
                        patch("ci_contract_report.native_library", return_value=binary), \
                        patch("ci_contract_report.verify_packaged_native_library"), \
                        patch("ci_contract_report.selected_profiles", return_value=([{"executed": 1}], [])), \
                        patch("ci_contract_report.subprocess.run", side_effect=run):
                    measure(output, root, variant)
                self.assertEqual(2, len(commands))
                gradle, _ = commands[0]
                native, native_kwargs = commands[1]
                self.assertIn(f"-PbuzinNoDownload={str(regional).lower()}", gradle)
                self.assertIn("-PbuzinCoverage=true", gradle)
                self.assertEqual(regional, any(arg.startswith("-PbuzinRegionalAppstoreAssets=") for arg in gradle))
                self.assertEqual(regional, "--no-download" in native)
                self.assertEqual(str(regional).lower(), native_kwargs["env"]["BUZIN_NODOWNLOAD"])
                self.assertIn(str(binary), native)
                manifest = json.loads((output / "partial-coverage/diagnostic.json").read_text())
                self.assertEqual(variant, manifest["variant"])
                self.assertFalse(manifest["certified"])
                self.assertEqual("partial diagnostic only", manifest["classification"])

    def test_origin_failure_cannot_leave_a_previous_edition_report(self):
        report = self.output / "partial-coverage"
        report.mkdir()
        (report / "diagnostic.json").write_text('{"variant": "compat", "certified": false}')
        with patch("ci_contract_report.build_identity", side_effect=ValueError("Wrong edition")):
            with self.assertRaisesRegex(ValueError, "Wrong edition"):
                measure(self.output, variant="compat-deat")
        self.assertFalse(report.exists())


if __name__ == "__main__":
    unittest.main()
