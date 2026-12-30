"""Transport sealed coverage snapshots across CI jobs without rebuilding them.

Only runtime evidence is exported from emulator jobs; the compiled artifact is
downloaded once per edition for reporting. Never combine percentages or use
partial/failed runtime runs as coverage acceptance.
"""
import argparse
import json
import shutil
import subprocess
import sys
from pathlib import Path

from merge_android_coverage import IDENTITY_KEYS, validate_snapshots
from replay_android_coverage import copy_compiled_snapshot, replay_source
from report_coverage import coverage_target_met
from run_android_coverage import VARIANTS
from test_emulator import validate_instrumentation_output

MODERN_APIS = (25, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37)
# API31 exercises the Android 12-specific IME recovery branch also present
# in the compatibility APKs; 22/25/37 alone cannot cover its true path.
COMPAT_APIS = (22, 25, 31, 37)
IDENTITY_FIELDS = (*IDENTITY_KEYS, "source_files_sha256", "compiled_auxiliary_sha256")


def expected_apis(variant):
    return COMPAT_APIS if VARIANTS[variant][0] else MODERN_APIS


def indexed_snapshot(output, index_name, variant, field):
    output = output.resolve()
    index = json.loads((output / index_name).read_text(encoding="utf-8"))
    if index.get("selected_variants") != [variant]:
        raise ValueError("Expected exactly one edition in the CI index")
    snapshot = (output / index["variants"][variant][field]).resolve()
    if output not in snapshot.parents or not snapshot.is_dir():
        raise ValueError("Snapshot must be a directory inside its CI output")
    return snapshot


def check_diagnostics(snapshot, api):
    results = json.loads((snapshot / "results.json").read_text(encoding="utf-8"))
    runner = next(result for result in results if result["test"] == "Android socket integration")
    diagnostic = runner.get("diagnostic_networks", {})
    required = {"offline"} if api == 22 else {"offline", "vpn"}
    if set(diagnostic) != required:
        raise ValueError(f"API {api}: missing required network diagnostics")
    for transcript in diagnostic.values():
        validate_instrumentation_output(transcript, require_all=True)
        if "OK (1 test)" not in transcript:
            raise ValueError("Each network diagnostic must execute its exact test")


def export_runtime(replay, variant, api, output):
    if api not in expected_apis(variant):
        raise ValueError("Unexpected API for edition")
    snapshot = indexed_snapshot(replay, "replay.json", variant, "raw_snapshot")
    manifest, apis = validate_snapshots([snapshot])
    if manifest["variant"] != variant or apis != [api]:
        raise ValueError("Runtime evidence does not match its CI matrix entry")
    check_diagnostics(snapshot, api)
    output.mkdir(parents=True, exist_ok=False)
    for filename in ("manifest.json", "results.json"):
        shutil.copyfile(snapshot / filename, output / filename)
    for pattern in ("*.ec", "*.profraw"):
        for file in snapshot.glob(pattern):
            shutil.copyfile(file, output / file.name)


def restore_runtime(sealed, runtime, target, variant, api):
    manifest = json.loads((runtime / "manifest.json").read_text(encoding="utf-8"))
    compiled, compiled_only = replay_source(sealed)
    if not compiled_only or manifest.get("variant") != variant or manifest.get("emulator_api") != api:
        raise ValueError("Runtime artifact does not match its sealed build/CI API")
    if compiled["variant"] != variant or any(manifest.get(key) != compiled[key] for key in IDENTITY_FIELDS):
        raise ValueError("Runtime artifact was not collected from the matching sealed build")
    copy_compiled_snapshot(sealed, target)
    for filename in ("manifest.json", "results.json"):
        shutil.copyfile(runtime / filename, target / filename)
    for pattern in ("*.ec", "*.profraw"):
        for file in runtime.glob(pattern):
            shutil.copyfile(file, target / file.name)
    validate_snapshots([target])
    check_diagnostics(target, api)


def normalize_runtime_evidence(evidence, variant):
    """Handle the single-artifact flat extraction used by download-artifact.

    Multiple matching artifacts are extracted into named subdirectories,
    but one match can be extracted directly into the destination. Derive
    the canonical directory only from a valid edition/API manifest; the
    normal sealed-build and runtime checks remain mandatory afterward.
    """
    if not evidence.exists():
        return
    if not evidence.is_dir():
        raise ValueError("Runtime evidence must be a directory")
    entries = list(evidence.iterdir())
    flat = [entry for entry in entries if entry.is_file() and not entry.is_symlink()]
    if not flat:
        return
    if len(flat) != len(entries):
        raise ValueError("Mixed flat and nested runtime evidence")
    names = {entry.name for entry in flat}
    if not {"manifest.json", "results.json"} <= names or any(
        entry.name not in {"manifest.json", "results.json"} and entry.suffix not in {".ec", ".profraw"}
        for entry in flat
    ):
        raise ValueError("Unexpected files in flat runtime evidence")
    manifest = json.loads((evidence / "manifest.json").read_text(encoding="utf-8"))
    api = manifest.get("emulator_api")
    if manifest.get("variant") != variant or type(api) is not int or api not in expected_apis(variant):
        raise ValueError("Flat runtime evidence does not match its edition/API")
    destination = evidence / f"coverage-runtime-{variant}-api-{api}"
    destination.mkdir(exist_ok=False)
    for entry in flat:
        entry.rename(destination / entry.name)


def merge_runtime(sealed, evidence, output, variant):
    normalize_runtime_evidence(evidence, variant)
    output.mkdir(parents=True, exist_ok=False)
    plan = expected_apis(variant)
    snapshots = []
    completed = []
    for api in plan:
        runtime = evidence / f"coverage-runtime-{variant}-api-{api}"
        if not runtime.is_dir():
            continue
        target = output / "snapshots" / str(api)
        restore_runtime(sealed, runtime, target, variant, api)
        snapshots.append(target)
        completed.append(api)
    missing = sorted(set(plan) - set(completed))
    acceptance = {"variant": variant, "required_apis": plan, "completed_apis": completed,
                  "missing_apis": missing, "target_met": False}
    try:
        if snapshots:
            command = [sys.executable, str(Path(__file__).with_name("merge_android_coverage.py"))]
            for snapshot in snapshots:
                command += ["--snapshot", str(snapshot)]
            command += ["--output", str(output / "merged"), "--require-100"]
            result = subprocess.run(command, check=False)
            acceptance["coverage_gate_exit"] = result.returncode
            summary_path = output / "merged" / "summary.json"
            if summary_path.is_file():
                summary = json.loads(summary_path.read_text(encoding="utf-8"))
                metrics_met = coverage_target_met(summary["android_and_jvm"], summary["native"])
                acceptance["metric_target_met"] = metrics_met and summary.get("target_met") is True
            acceptance["target_met"] = (result.returncode == 0 and not missing
                                        and acceptance.get("metric_target_met") is True)
        return acceptance["target_met"]
    finally:
        (output / "acceptance.json").write_text(json.dumps(acceptance, indent=2), encoding="utf-8")
        print(json.dumps(acceptance, indent=2), flush=True)


def coverage_job_summary(output, variant):
    """Display exact counters without confusing a diagnostic subset with acceptance."""
    plan = list(expected_apis(variant))
    lines = [f"## Coverage — {variant}", ""]
    try:
        acceptance = json.loads((output / "acceptance.json").read_text(encoding="utf-8"))
        completed = acceptance["completed_apis"]
        if (acceptance["variant"] != variant or acceptance["required_apis"] != plan
                or not isinstance(completed, list)
                or any(type(api) is not int or api not in plan for api in completed)
                or len(set(completed)) != len(completed)):
            raise ValueError("Incorrect API evidence")
        missing = [api for api in plan if api not in completed]
        if acceptance["missing_apis"] != missing:
            raise ValueError("Inconsistent missing API evidence")
    except (OSError, ValueError, KeyError, TypeError):
        return "\n".join(lines + ["**Not certified — acceptance evidence unavailable.**", "",
                                  f"Required APIs: {', '.join(map(str, plan))}", ""])

    lines += [f"Verified APIs: {len(completed)}/{len(plan)} ({', '.join(map(str, sorted(completed))) or 'none'})",
              f"Missing APIs: {', '.join(map(str, missing)) or 'none'}", ""]
    try:
        summary = json.loads((output / "merged" / "summary.json").read_text(encoding="utf-8"))
        jvm, native = summary["android_and_jvm"], summary["native"]
        metrics_met = coverage_target_met(jvm, native)
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        return "\n".join(lines + ["**Not certified — measured coverage counters unavailable.**", ""])

    accepted = (not missing and metrics_met and acceptance.get("target_met") is True
                and acceptance.get("metric_target_met") is True and acceptance.get("coverage_gate_exit") == 0
                and summary.get("target_met") is True)
    lines += ["**Accepted — all required APIs and metrics reached 100%.**" if accepted
              else "**Not certified — diagnostic coverage only.**", "",
              "| Scope | Metric | Covered / total | Coverage |",
              "|---|---|---:|---:|"]
    for scope, metrics in (("JVM", jvm), ("Native", native)):
        for metric, value in sorted(metrics.items()):
            covered, total = value["covered"], value["total"]
            percent = f"{100 * covered / total:.4f}%" if total else "n/a"
            if covered < total and percent == "100.0000%":
                percent = "&lt;100%"
            lines.append(f"| {scope} | {metric} | {covered}/{total} | {percent} |")
    return "\n".join(lines + [""])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    locate = sub.add_parser("locate")
    locate.add_argument("--sealed", required=True, type=Path)
    export = sub.add_parser("export")
    export.add_argument("--replay", required=True, type=Path)
    export.add_argument("--api", required=True, type=int)
    export.add_argument("--output", required=True, type=Path)
    merge = sub.add_parser("merge")
    merge.add_argument("--sealed", required=True, type=Path)
    merge.add_argument("--evidence", required=True, type=Path)
    merge.add_argument("--output", required=True, type=Path)
    summary = sub.add_parser("summary")
    summary.add_argument("--output", required=True, type=Path)
    normalize = sub.add_parser("normalize")
    normalize.add_argument("--evidence", required=True, type=Path)
    for command in (locate, export, merge, summary, normalize):
        command.add_argument("--variant", choices=VARIANTS, required=True)
    args = parser.parse_args()
    if args.command == "locate":
        snapshot = indexed_snapshot(args.sealed, "matrix.json", args.variant, "compiled_snapshot")
        manifest, compiled_only = replay_source(snapshot)
        if not compiled_only or manifest["variant"] != args.variant:
            raise ValueError("Expected a sealed, not previously executed, snapshot")
        print(snapshot)
    elif args.command == "export":
        export_runtime(args.replay, args.variant, args.api, args.output)
    elif args.command == "summary":
        print(coverage_job_summary(args.output, args.variant))
    elif args.command == "normalize":
        normalize_runtime_evidence(args.evidence, args.variant)
    else:
        sealed = indexed_snapshot(args.sealed, "matrix.json", args.variant, "compiled_snapshot")
        if not merge_runtime(sealed, args.evidence, args.output, args.variant):
            raise SystemExit("100% CI coverage acceptance not met; inspect acceptance.json")


if __name__ == "__main__":
    main()
