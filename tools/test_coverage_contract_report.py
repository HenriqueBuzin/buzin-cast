"""Focused coverage measurement never accepts failed or mismatched evidence."""
import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from ci_android_contracts import BASE
from ci_contract_report import PLATFORM, selected_profiles, verify_origin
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
        identity = {"apk_sha256": "a" * 64, "test_apk_sha256": "b" * 64, "class_files_sha256": "c" * 64}
        (self.output / "platform.txt").write_text(PLATFORM)
        (self.output / "coverage-build-identity.json").write_text(json.dumps(identity))
        path = self.output / "apk-sha256.txt"
        original = (identity["apk_sha256"] + "  app/build-legacy-coverage/outputs/apk/debug/app-debug.apk\n"
                    + identity["test_apk_sha256"] + "  app/build-legacy-coverage/outputs/apk/androidTest/debug/app-debug-androidTest.apk\n")
        path.write_text(original)
        verify_origin(self.output, identity)
        with self.assertRaisesRegex(ValueError, "identity changed"):
            verify_origin(self.output, identity | {"class_files_sha256": "d" * 64})
        path.write_text(original.replace("b" * 64, "e" * 64))
        with self.assertRaisesRegex(ValueError, "Installed APK identity"):
            verify_origin(self.output, identity)
        path.write_text(original)
        (self.output / "platform.txt").write_text(PLATFORM.replace("22", "25"))
        with self.assertRaisesRegex(ValueError, "Only the API22"):
            verify_origin(self.output, identity)


if __name__ == "__main__":
    unittest.main()
