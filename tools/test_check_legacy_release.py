"""Regression checks for the API17 pair release gate (no store credentials)."""
import argparse
import json
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from check_fireos_release import ROOT, expected, load_plan
from check_legacy_release import LEGACY_EDITIONS, PREVIOUS_EDITIONS, check, sha256


class LegacyReleaseGateTest(unittest.TestCase):
    def setUp(self):
        self.directory = TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.plan_path = ROOT / "gradle/fireos-release.properties"
        plan = load_plan(self.plan_path)
        self.apk = {}
        self.metadata = {}
        self.certificates = {}
        for edition in LEGACY_EDITIONS + PREVIOUS_EDITIONS:
            path = self.root / f"{edition}.apk"
            path.write_bytes(edition.encode())
            self.apk[edition] = path
            metadata = expected(plan, edition)
            if edition in PREVIOUS_EDITIONS:
                metadata["versionCode"] = 42 if edition.startswith("compat") else 44
            self.metadata[path] = metadata
            self.certificates[path] = ("a" if edition.endswith("general") else "b") * 64
        self.args = argparse.Namespace(plan=self.plan_path, general=self.apk["legacy.general"],
                                      nodownload=self.apk["legacy.nodownload"], aapt="aapt", apksigner_jar=Path("apksigner.jar"),
                                      previous=[], smoke=[], require_previous=False, require_smoke=False)
        for name, value in (("read_apk", lambda path, _: self.metadata[path]),
                            ("signer_fingerprint", lambda path, *_: self.certificates[path]),
                            ("receiver_abis", lambda *_: {"armeabi-v7a", "x86"})):
            mock = patch("check_legacy_release." + name, side_effect=value)
            mock.start()
            self.addCleanup(mock.stop)

    def previous_files(self):
        self.args.previous = [f"{edition}={self.apk[edition]}" for edition in PREVIOUS_EDITIONS]

    def smoke_files(self):
        for edition in LEGACY_EDITIONS:
            for api in (17, 22):
                path = self.root / f"{edition}-{api}.json"
                apk = self.apk[edition]
                path.write_text(json.dumps({"device_sdk": api, "target": "legacy", "apk_sha256": sha256(apk),
                                            "package": self.metadata[apk]["package"], "status": "pass", "native_rtsp": "pass",
                                            "matching_public_key": "pass", "certificate_sha256": self.certificates[apk],
                                            "device_abi": "x86", "installed_abi": "x86"}))
                self.args.smoke.append(f"{edition}={path}")

    def test_static_check_does_not_claim_upgrade_or_runtime_readiness(self):
        report = check(self.args)
        self.assertEqual("pass", report["status"])
        self.assertFalse(report["legacyGateMet"])
        self.assertFalse(report["previousIdentityVerified"])
        self.assertFalse(report["emulatorSmokeComplete"])
        self.assertFalse(report["submissionReady"])

    def test_complete_legacy_pair_accepts_all_four_previous_apks_and_both_apis(self):
        self.previous_files()
        self.smoke_files()
        self.args.require_previous = self.args.require_smoke = True
        report = check(self.args)
        self.assertEqual("pass", report["status"], report)
        self.assertTrue(report["legacyGateMet"])
        self.assertEqual(4, len(report["previousApks"]))
        self.assertEqual({edition: [17, 22] for edition in LEGACY_EDITIONS}, report["emulatorSmoke"])
        self.assertFalse(report["submissionReady"])

    def test_missing_previous_or_smoke_fails_strict_gates(self):
        self.previous_files()
        self.args.previous.pop()
        self.args.require_previous = True
        self.assertIn("Missing official previous APKs", check(self.args)["error"])
        self.previous_files()
        self.smoke_files()
        self.args.smoke.pop()
        self.args.require_smoke = True
        report = check(self.args)
        self.assertIn("Missing legacy emulator evidence", report["error"])
        self.assertFalse(report["legacyGateMet"])

    def test_rejects_previous_certificate_mismatch_nonincreasing_code_and_wrong_package(self):
        self.previous_files()
        path = self.apk["modern.general"]
        self.certificates[path] = "c" * 64
        self.assertIn("certificates differ", check(self.args)["error"])
        self.certificates[path] = "a" * 64
        self.metadata[path]["versionCode"] = self.metadata[self.apk["legacy.general"]]["versionCode"]
        self.assertIn("higher version code", check(self.args)["error"])
        self.metadata[path]["versionCode"] -= 1
        self.metadata[path]["package"] = "com.buzincast.tv.deat"
        self.assertIn("not the expected published edition", check(self.args)["error"])

    def test_rejects_wrong_candidate_identity_and_armv7_missing(self):
        path = self.apk["legacy.general"]
        self.metadata[path]["minSdk"] = 22
        self.assertIn("candidate identity differs", check(self.args)["error"])
        self.metadata[path]["minSdk"] = 17
        with patch("check_legacy_release.receiver_abis", return_value={"x86"}):
            self.assertIn("missing the ARMv7 receiver", check(self.args)["error"])

    def test_rejects_signature_verification_failure(self):
        with patch("check_legacy_release.signer_fingerprint", side_effect=subprocess.CalledProcessError(1, "apksigner")):
            report = check(self.args)
        self.assertEqual("failed", report["status"])
        self.assertFalse(report["legacyGateMet"])

    def test_rejects_failed_smoke_even_if_apk_identity_matches(self):
        self.previous_files()
        self.smoke_files()
        path = Path(self.args.smoke[0].split("=", 1)[1])
        evidence = json.loads(path.read_text())
        evidence["native_rtsp"] = "fail"
        path.write_text(json.dumps(evidence))
        report = check(self.args)
        self.assertEqual("failed", report["status"])
        self.assertIn("did not pass all required checks", report["error"])
        self.assertFalse(report["emulatorSmokeComplete"])

    def test_rejects_smoke_from_different_candidate_and_duplicate_previous_edition(self):
        self.previous_files()
        self.args.previous.append(self.args.previous[0])
        self.assertIn("repeated previous APK", check(self.args)["error"])
        self.previous_files()
        self.smoke_files()
        self.apk["legacy.general"].write_bytes(b"different signed bytes")
        self.assertIn("different APK", check(self.args)["error"])


if __name__ == "__main__":
    unittest.main()
