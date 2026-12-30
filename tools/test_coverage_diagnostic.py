"""Historical diagnostics must not substitute for current CI acceptance."""
import json
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import Mock

from ci_diagnostic import diagnostic_plan, select_source, validate_diagnostic, WORKFLOW

REPO = "owner/buzin-cast"
ROOT = f"/repos/{REPO}/actions"
JVM = ("INSTRUCTION", "BRANCH", "LINE", "COMPLEXITY", "METHOD", "CLASS")
NATIVE = ("branches", "functions", "instantiations", "lines", "mcdc", "regions")


def run(run_id, **overrides):
    return {"id": run_id, "path": WORKFLOW, "head_sha": "a" * 40,
            "head_repository": {"full_name": REPO}, "head_branch": "main", "event": "push", **overrides}


def artifact(name, expired=False):
    return {"name": name, "expired": expired}


class CoverageDiagnosticTest(unittest.TestCase):
    def test_selects_newest_usable_run_without_mixing_artifacts(self):
        listing = f"{ROOT}/workflows/buzin-build.yml/runs?branch=main&event=push&per_page=50"
        routes = {
            listing: {"workflow_runs": [run(3), run(2), run(1)]},
            f"{ROOT}/runs/3/artifacts?per_page=100": {"artifacts": [
                artifact("coverage-sealed-normal"), artifact("coverage-runtime-normal-api-25", expired=True)]},
            f"{ROOT}/runs/2/artifacts?per_page=100": {"artifacts": [
                artifact("coverage-runtime-normal-api-25"), artifact("coverage-sealed-compat")]},
            f"{ROOT}/runs/1/artifacts?per_page=100": {"artifacts": [
                artifact("coverage-sealed-normal"), artifact("coverage-runtime-normal-api-29"),
                artifact("coverage-runtime-normal-api-22"), artifact("coverage-runtime-deat-api-25")]},
        }
        source = select_source(routes.__getitem__, REPO, "normal")
        self.assertEqual(1, source["source_run_id"])
        self.assertEqual([29], source["available_apis_at_selection"])
        self.assertEqual("a" * 40, source["source_sha"])

    def test_sources_can_be_found_beyond_the_first_50_workflow_runs(self):
        listing = f"{ROOT}/workflows/buzin-build.yml/runs?branch=main&event=push&per_page=50"
        routes = {
            listing: {"total_count": 51, "workflow_runs": [
                run(100 + i, head_repository={"full_name": "fork/buzin-cast"}) for i in range(50)]},
            listing + "&page=2": {"total_count": 51, "workflow_runs": [run(1)]},
            f"{ROOT}/runs/1/artifacts?per_page=100": {"artifacts": [
                artifact("coverage-sealed-normal"), artifact("coverage-runtime-normal-api-25")]},
        }
        api = Mock(side_effect=routes.__getitem__)
        source = select_source(api, REPO, "normal")
        self.assertEqual(1, source["source_run_id"])
        self.assertEqual([25], source["available_apis_at_selection"])
        self.assertEqual(3, api.call_count)

    def test_seal_and_runtime_can_be_on_different_artifact_pages_of_one_run(self):
        listing = f"{ROOT}/runs/8/artifacts?per_page=100"
        routes = {
            f"{ROOT}/runs/8": run(8),
            listing: {"total_count": 103, "artifacts": [artifact("coverage-sealed-deat")] +
                      [artifact(f"unrelated-{i}") for i in range(99)]},
            listing + "&page=2": {"total_count": 103, "artifacts": [
                artifact("coverage-runtime-deat-api-36"),
                artifact("coverage-runtime-deat-api-37"),
                artifact("coverage-runtime-deat-api-30", expired=True)]},
        }
        source = select_source(routes.__getitem__, REPO, "deat", requested=8)
        self.assertEqual(8, source["source_run_id"])
        self.assertEqual([36, 37], source["available_apis_at_selection"])

    def test_requested_source_rejects_fork_pull_request_and_other_workflow(self):
        for overrides in ({"head_repository": {"full_name": "fork/buzin-cast"}},
                          {"event": "pull_request"}, {"path": ".github/workflows/other.yml"},
                          {"head_branch": "dev"}, {"head_sha": "not-a-sha"}):
            with self.subTest(overrides=overrides):
                api = Mock(return_value=run(42, **overrides))
                with self.assertRaisesRegex(ValueError, "No trusted"):
                    select_source(api, REPO, "normal", requested=42)
                api.assert_called_once_with(f"{ROOT}/runs/42")

    def test_requested_run_is_bound_to_one_edition(self):
        routes = {
            f"{ROOT}/runs/8": run(8),
            f"{ROOT}/runs/8/artifacts?per_page=100": {"artifacts": [
                artifact("coverage-sealed-compat"), artifact("coverage-runtime-compat-api-22"),
                artifact("coverage-runtime-compat-api-37"), artifact("coverage-runtime-compat-api-25", expired=True),
                artifact("coverage-runtime-normal-api-29")]},
        }
        source = select_source(routes.__getitem__, REPO, "compat", requested=8)
        self.assertEqual([22, 37], source["available_apis_at_selection"])

    def test_all_edition_plan_selects_independent_sources_and_displays_missing(self):
        listing = f"{ROOT}/workflows/buzin-build.yml/runs?branch=main&event=push&per_page=50"
        routes = {
            listing: {"workflow_runs": [run(3), run(2, head_sha="b" * 40)]},
            f"{ROOT}/runs/3/artifacts?per_page=100": {"artifacts": [
                artifact("coverage-sealed-normal"), artifact("coverage-runtime-normal-api-25"),
                artifact("coverage-runtime-deat-api-29"), artifact("coverage-sealed-compat-deat")]},
            f"{ROOT}/runs/2/artifacts?per_page=100": {"artifacts": [
                artifact("coverage-sealed-deat"), artifact("coverage-runtime-deat-api-25"),
                artifact("coverage-sealed-compat"), artifact("coverage-runtime-compat-api-22", expired=True),
                artifact("coverage-runtime-compat-deat-api-37")]},
        }
        api = Mock(side_effect=routes.__getitem__)
        matrix, summary = diagnostic_plan(api, REPO, "all")
        self.assertEqual(3, api.call_count, "The scan must not be repeated independently per edition")
        self.assertEqual(["normal", "deat"], [entry["variant"] for entry in matrix["include"]])
        normal, deat = [json.loads(entry["source_json"]) for entry in matrix["include"]]
        self.assertEqual((3, "a" * 40, [25]), (normal["source_run_id"], normal["source_sha"], normal["available_apis_at_selection"]))
        self.assertEqual((2, "b" * 40, [25]), (deat["source_run_id"], deat["source_sha"], deat["available_apis_at_selection"]))
        self.assertIn("| compat | No trusted evidence available |", summary)
        self.assertIn("| compat-deat | No trusted evidence available |", summary)
        self.assertIn("not current main acceptance", summary)

    def test_requested_run_never_falls_back_to_other_edition_or_run(self):
        routes = {
            f"{ROOT}/runs/8": run(8),
            f"{ROOT}/runs/8/artifacts?per_page=100": {"artifacts": [
                artifact("coverage-sealed-normal"), artifact("coverage-runtime-normal-api-25")]},
        }
        api = Mock(side_effect=routes.__getitem__)
        matrix, summary = diagnostic_plan(api, REPO, "compat", requested=8)
        self.assertEqual({"include": []}, matrix)
        self.assertIn("| compat | No trusted evidence available |", summary)
        self.assertEqual(2, api.call_count)

    def fixture(self, root, *, complete=False):
        merged = root / "merged"
        merged.mkdir()
        apis = [22, 25, 31, 37] if complete else [22, 37]
        source = {"source_run_id": 42, "source_sha": "a" * 40, "variant": "compat",
                  "available_apis_at_selection": [22, 37]}
        counters = {"covered": 4, "total": 4}
        summary = {"android_and_jvm": {metric: dict(counters) for metric in JVM},
                   "native": {metric: dict(counters) for metric in NATIVE}, "target_met": True}
        acceptance = {"variant": "compat", "required_apis": [22, 25, 31, 37], "completed_apis": apis,
                      "missing_apis": [] if complete else [25, 31], "target_met": complete,
                      "coverage_gate_exit": 0, "metric_target_met": True}
        provenance = {"variant": "compat", "emulator_apis": apis, "snapshot_count": len(apis)}
        (root / "acceptance.json").write_text(json.dumps(acceptance))
        (merged / "summary.json").write_text(json.dumps(summary))
        (merged / "merged-inputs.json").write_text(json.dumps(provenance))
        report = ET.Element("report")
        for metric in JVM:
            ET.SubElement(report, "counter", type=metric, covered="4", missed="0")
        ET.ElementTree(report).write(merged / "android.xml")
        (merged / "native.json").write_text(json.dumps({"data": [{"totals": {
            metric: {"covered": 4, "count": 4} for metric in NATIVE}}]}))
        return source

    def test_perfect_partial_diagnostic_is_not_accepted(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = self.fixture(root)
            result = validate_diagnostic(source, root, 1)
            self.assertIn("Not certified", result)
            self.assertIn("Verified APIs: 2/4", result)
            self.assertIn("Missing APIs: 25, 31", result)
            with self.assertRaisesRegex(ValueError, "strict acceptance exit"):
                validate_diagnostic(source, root, 0)

    def test_diagnostic_requires_all_planned_evidence_but_allows_newly_completed_apis(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = self.fixture(root, complete=True)
            self.assertIn("Verified APIs: 4/4", validate_diagnostic(source, root, 0))
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = self.fixture(root)
            source["available_apis_at_selection"] = [22, 25, 37]
            with self.assertRaisesRegex(ValueError, "lost API evidence"):
                validate_diagnostic(source, root, 1)

    def test_summary_cannot_disagree_with_raw_measurement(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = self.fixture(root, complete=True)
            self.assertIn("Accepted", validate_diagnostic(source, root, 0))
            xml = root / "merged" / "android.xml"
            report = ET.parse(xml)
            report.getroot().find("counter").set("missed", "1")
            report.write(xml)
            with self.assertRaisesRegex(ValueError, "measured coverage maps"):
                validate_diagnostic(source, root, 0)


if __name__ == "__main__":
    unittest.main()
