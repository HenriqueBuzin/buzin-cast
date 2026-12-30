"""CI coverage must use identical compiled inputs and complete API evidence."""
import json
import re
import shlex
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from ci_coverage import (coverage_job_summary, export_runtime, indexed_snapshot, merge_runtime,
                         normalize_runtime_evidence, restore_runtime, expected_apis)
from merge_android_coverage import validate_snapshots
from replay_android_coverage import copy_compiled_snapshot
from run_android_coverage import coverage_identity, seal_compiled_snapshot, source_identity
from test_emulator import COVERAGE_REQUIRED_RESULTS, LOCAL_NETWORK_CHECKS, NOTIFICATION_CHECK

RUNNER = "INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\n"


class CiWorkflowCompilationGateTest(unittest.TestCase):
    def test_legacy_graphics_transport_is_identical_for_diagnostic_and_sealed_replay(self):
        root = Path(__file__).resolve().parents[1] / ".github/workflows"
        flags = "matrix.api == 28 && '-feature -GLDMA,-GLDMA2,-GLDirectMem'"
        for workflow in ("buzin-build.yml", "buzin-relay-contract.yml"):
            with self.subTest(workflow=workflow):
                options, = [line for line in (root / workflow).read_text().splitlines()
                            if line.strip().startswith("emulator-options:")]
                self.assertIn(flags, options)
                self.assertIn("(matrix.api == 31 || matrix.api == 32) && '-feature -Vulkan'", options)
                self.assertIn("(matrix.api == 35 || matrix.api == 37) && '-feature -HardwareDecoder'", options)
                self.assertIn("matrix.api == 29 && '-feature -GLDMA,-GLDMA2,-GLDirectMem,-HardwareDecoder'", options)
                self.assertEqual(2, options.count("-GLDMA,-GLDMA2,-GLDirectMem"))
                self.assertIn("-no-window -gpu", options)

    def test_sealed_workflow_matches_every_required_api_including_compat_android12(self):
        workflow = (Path(__file__).resolve().parents[1] /
                    ".github/workflows/buzin-build.yml").read_text()
        matrix = workflow.split("\n  emulator:\n", 1)[1].split("\n    env:\n", 1)[0]
        rows = re.findall(r"^          - variant: ([\w-]+)\n            api: (\d+)$", matrix, re.M)
        required = {(variant, str(api)) for variant in ("normal", "deat", "compat", "compat-deat")
                    for api in expected_apis(variant)}
        self.assertEqual(required, set(rows))
        self.assertEqual(len(required), len(rows))
        self.assertIn(31, expected_apis("compat"))
        self.assertIn(31, expected_apis("compat-deat"))

    def test_primary_apk_gate_compiles_both_android_test_sources_and_retains_failure_logs(self):
        workflow = (Path(__file__).resolve().parents[1] /
                    ".github/workflows/buzin-build.yml").read_text(encoding="utf-8")
        apk = workflow.split("\n  apk:\n", 1)[1].split("\n  seal:\n", 1)[0]
        seal = workflow.split("\n  seal:\n", 1)[1].split("\n  emulator:\n", 1)[0]
        commands = [shlex.split(line.strip()) for line in apk.splitlines()
                    if line.strip().startswith("bash ./gradlew ")]
        self.assertEqual(2, len(commands))
        for command, log in zip(commands, ("modern", "compat")):
            self.assertIn(":app:compileDebugAndroidTestKotlin", command)
            self.assertIn(f"build/ci-apk-checks/{log}.log", command)
            self.assertIn("tee", command)
            self.assertEqual(log == "compat", "-PbuzinLegacy=true" in command)
        # Never let tee hide a failed compiler invocation, or seal without
        # first passing the Android test compilation checks.
        self.assertEqual(2, apk.count("set -o pipefail"))
        self.assertIn("needs: apk", seal)
        upload = apk.split("name: buzin-cast-checks", 1)[1]
        self.assertIn("build/ci-apk-checks/*.log", upload)
        self.assertIn("if: always()", apk)


class CiCoverageTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.sealed = self.root / "sealed" / "raw"
        for group in ("app", "core", "domain"):
            classes = self.sealed / "classes" / group
            classes.mkdir(parents=True)
            (classes / "Fixture.class").write_bytes(group.encode())
            sources = self.sealed / "sources" / group
            sources.mkdir(parents=True)
            (sources / "Fixture.kt").write_text("// source", encoding="utf-8")
        native = self.sealed / "sources/native"
        native.mkdir()
        (native / "bridge.cpp").write_text("// native", encoding="utf-8")
        inputs = self.sealed / "inputs"
        inputs.mkdir()
        for name in ("app.apk", "test.apk", "libairplay_native.so", "native_core_tests"):
            (inputs / name).write_bytes(name.encode())
        for name in ("core.exec", "domain.exec"):
            (self.sealed / name).write_bytes(name.encode())
        identity = coverage_identity(self.sealed, self.sealed, inputs / "app.apk",
                                     inputs / "test.apk", archive=self.sealed)
        self.compiled = seal_compiled_snapshot(self.sealed, "compat", identity,
                                               source_identity(self.sealed, archive=self.sealed))
        self.evidence = self.root / "evidence"

    def runtime(self, api, *, diagnostics=True, passing=True):
        replay = self.root / f"replay-{api}"
        raw = replay / "raw"
        copy_compiled_snapshot(self.sealed, raw)
        records = [{"test": name, "passed": passing} for name in sorted(COVERAGE_REQUIRED_RESULTS)]
        if api >= 33:
            records.append({"test": NOTIFICATION_CHECK, "passed": True})
        if api >= 37:
            records += [{"test": name, "passed": True} for name in LOCAL_NETWORK_CHECKS]
        android = next(record for record in records if record["test"] == "Android socket integration")
        android["runner"] = RUNNER
        if diagnostics:
            android["diagnostic_networks"] = {"offline": RUNNER}
            if api >= 23:
                android["diagnostic_networks"]["vpn"] = RUNNER
        (raw / "results.json").write_text(json.dumps(records), encoding="utf-8")
        (raw / "manifest.json").write_text(json.dumps({**self.compiled, "emulator_api": api}), encoding="utf-8")
        for filename in ("android.ec", "native.profraw"):
            (raw / filename).write_bytes(filename.encode())
        (replay / "replay.json").write_text(json.dumps({"selected_variants": ["compat"],
            "variants": {"compat": {"raw_snapshot": "raw"}}}), encoding="utf-8")
        return replay

    def export(self, api):
        replay = self.runtime(api)
        dest = self.evidence / f"coverage-runtime-compat-api-{api}"
        export_runtime(replay, "compat", api, dest)
        return dest

    def test_exports_only_verified_runtime_then_restores_identical_inputs(self):
        dest = self.export(22)
        self.assertEqual({"manifest.json", "results.json", "android.ec", "native.profraw"},
                         {path.name for path in dest.iterdir()})
        restored = self.root / "restored"
        restore_runtime(self.sealed, dest, restored, "compat", 22)
        self.assertEqual([22], validate_snapshots([restored])[1])
        self.assertEqual((self.sealed / "inputs/app.apk").read_bytes(),
                         (restored / "inputs/app.apk").read_bytes())

    def test_refuses_failed_suite_missing_diagnostics_or_wrong_api(self):
        replay = self.runtime(25, passing=False)
        with self.assertRaisesRegex(ValueError, "completed"):
            export_runtime(replay, "compat", 25, self.root / "failed")
        replay = self.runtime(22, diagnostics=False)
        with self.assertRaisesRegex(ValueError, "diagnostics"):
            export_runtime(replay, "compat", 22, self.root / "missing")
        replay = self.runtime(37)
        with self.assertRaisesRegex(ValueError, "matrix entry"):
            export_runtime(replay, "compat", 25, self.root / "wrong")

    def test_refuses_mismatched_compiled_identity(self):
        dest = self.export(22)
        manifest = dest / "manifest.json"
        altered = json.loads(manifest.read_text(encoding="utf-8"))
        altered["test_apk_sha256"] = "different"
        manifest.write_text(json.dumps(altered), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "matching sealed build"):
            restore_runtime(self.sealed, dest, self.root / "wrong", "compat", 22)

    def test_flat_single_runtime_is_restored_but_missing_apis_still_fail(self):
        dest = self.export(25)
        original = {file.name: file.read_bytes() for file in dest.iterdir()}
        for file in dest.iterdir():
            file.rename(self.evidence / file.name)
        dest.rmdir()
        output = self.root / "report"
        with patch("ci_coverage.subprocess.run", side_effect=self.fake_merge(0)):
            self.assertFalse(merge_runtime(self.sealed, self.evidence, output, "compat"))
        status = json.loads((output / "acceptance.json").read_text())
        self.assertEqual([25], status["completed_apis"])
        self.assertEqual([22, 31, 37], status["missing_apis"])
        self.assertTrue(status["metric_target_met"])
        self.assertFalse(status["target_met"])
        self.assertEqual(original, {file.name: file.read_bytes() for file in dest.iterdir()})
        normalize_runtime_evidence(self.evidence, "compat")
        self.assertEqual([dest], list(self.evidence.iterdir()))

    def test_flat_evidence_rejects_wrong_identity_mixed_layout_and_unknown_files(self):
        for i, (variant, api, extra, message) in enumerate([
            ("normal", 25, None, "edition/API"),
            ("compat", 30, None, "edition/API"),
            ("compat", "25", None, "edition/API"),
            ("compat", 25, "nested", "Mixed flat"),
            ("compat", 25, "unexpected.log", "Unexpected files"),
        ]):
            with self.subTest(variant=variant, api=api, extra=extra):
                root = self.root / f"flat-{i}"
                root.mkdir()
                (root / "manifest.json").write_text(json.dumps({"variant": variant, "emulator_api": api}))
                (root / "results.json").write_text("[]")
                if extra == "nested":
                    (root / "coverage-runtime-compat-api-22").mkdir()
                elif extra:
                    (root / extra).write_text("untrusted")
                with self.assertRaisesRegex(ValueError, message):
                    normalize_runtime_evidence(root, "compat")
                self.assertTrue((root / "manifest.json").is_file())

    def test_normalized_flat_runtime_cannot_bypass_the_sealed_identity(self):
        dest = self.export(25)
        for file in dest.iterdir():
            file.rename(self.evidence / file.name)
        dest.rmdir()
        path = self.evidence / "manifest.json"
        manifest = json.loads(path.read_text())
        manifest["class_files_sha256"] = "incorrect"
        path.write_text(json.dumps(manifest))
        with patch("ci_coverage.subprocess.run") as run:
            with self.assertRaisesRegex(ValueError, "matching sealed build"):
                merge_runtime(self.sealed, self.evidence, self.root / "report", "compat")
            run.assert_not_called()

    def test_missing_api_fails_even_if_available_reports_are_100_percent(self):
        self.export(22)
        output = self.root / "report"
        with patch("ci_coverage.subprocess.run", side_effect=self.fake_merge(0)):
            self.assertFalse(merge_runtime(self.sealed, self.evidence, output, "compat"))
        status = json.loads((output / "acceptance.json").read_text())
        self.assertEqual([25, 31, 37], status["missing_apis"])
        self.assertTrue(status["metric_target_met"])
        self.assertFalse(status["target_met"])

    def test_every_api_and_metric_is_mandatory(self):
        for api in (22, 25, 31, 37):
            self.export(api)
        for result in (0, 1):
            output = self.root / f"report-{result}"
            with patch("ci_coverage.subprocess.run", side_effect=self.fake_merge(result)) as run:
                self.assertEqual(result == 0, merge_runtime(self.sealed, self.evidence, output, "compat"))
            self.assertIn("--require-100", run.call_args.args[0])
            self.assertEqual(4, run.call_args.args[0].count("--snapshot"))

    def test_no_report_never_passes(self):
        output = self.root / "report"
        with patch("ci_coverage.subprocess.run") as run:
            self.assertFalse(merge_runtime(self.sealed, self.evidence, output, "compat"))
            run.assert_not_called()
        self.assertEqual([22, 25, 31, 37], json.loads((output / "acceptance.json").read_text())["missing_apis"])

    def test_job_summary_does_not_certify_a_partial_perfect_report(self):
        self.export(22)
        output = self.root / "report"
        with patch("ci_coverage.subprocess.run", side_effect=self.fake_merge(0)):
            self.assertFalse(merge_runtime(self.sealed, self.evidence, output, "compat"))
        result = coverage_job_summary(output, "compat")
        self.assertIn("Not certified", result)
        self.assertIn("Verified APIs: 1/4 (22)", result)
        self.assertIn("Missing APIs: 25, 31, 37", result)
        self.assertIn("| JVM | BRANCH | 1/1 | 100.0000% |", result)

    def test_job_summary_certifies_only_exact_complete_evidence(self):
        for api in (22, 25, 31, 37):
            self.export(api)
        output = self.root / "report"
        with patch("ci_coverage.subprocess.run", side_effect=self.fake_merge(0)):
            self.assertTrue(merge_runtime(self.sealed, self.evidence, output, "compat"))
        result = coverage_job_summary(output, "compat")
        self.assertIn("Accepted — all required APIs", result)
        self.assertEqual(12, len([row for row in result.splitlines() if row.startswith(("| JVM |", "| Native |"))]))

        # A rounded display must never replace exact coverage counts.
        summary_path = output / "merged" / "summary.json"
        summary = json.loads(summary_path.read_text())
        summary["android_and_jvm"]["BRANCH"] = {"covered": 9_999_999, "total": 10_000_000}
        summary_path.write_text(json.dumps(summary))
        result = coverage_job_summary(output, "compat")
        self.assertIn("Not certified", result)
        self.assertIn("| JVM | BRANCH | 9999999/10000000 | &lt;100% |", result)

    def test_job_summary_missing_or_inconsistent_evidence_is_not_certified(self):
        output = self.root / "report"
        self.assertIn("acceptance evidence unavailable", coverage_job_summary(output, "compat"))
        self.export(22)
        with patch("ci_coverage.subprocess.run", side_effect=self.fake_merge(0)):
            merge_runtime(self.sealed, self.evidence, output, "compat")
        (output / "merged" / "summary.json").unlink()
        result = coverage_job_summary(output, "compat")
        self.assertIn("measured coverage counters unavailable", result)
        self.assertNotIn("100.0000%", result)
        acceptance_path = output / "acceptance.json"
        acceptance = json.loads(acceptance_path.read_text())
        acceptance["missing_apis"] = []
        acceptance_path.write_text(json.dumps(acceptance))
        self.assertIn("acceptance evidence unavailable", coverage_job_summary(output, "compat"))

    def test_index_cannot_escape_artifact(self):
        indexed = self.root / "indexed"
        indexed.mkdir()
        (indexed / "matrix.json").write_text(json.dumps({"selected_variants": ["compat"],
            "variants": {"compat": {"compiled_snapshot": "../sealed/raw"}}}), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "inside"):
            indexed_snapshot(indexed, "matrix.json", "compat", "compiled_snapshot")

    @staticmethod
    def fake_merge(code):
        def merge(command, *, check):
            assert not check
            destination = Path(command[command.index("--output") + 1])
            destination.mkdir()
            counter = {"covered": 1, "total": 1}
            jvm = {metric: dict(counter) for metric in
                   ("INSTRUCTION", "BRANCH", "LINE", "COMPLEXITY", "METHOD", "CLASS")}
            native = {metric: dict(counter) for metric in
                      ("branches", "functions", "instantiations", "lines", "mcdc", "regions")}
            if code:
                jvm["BRANCH"]["covered"] = 0
            (destination / "summary.json").write_text(json.dumps({"android_and_jvm": jvm,
                "native": native, "target_met": code == 0}), encoding="utf-8")
            return subprocess.CompletedProcess(command, code)
        return merge


if __name__ == "__main__":
    unittest.main()
