"""Select and validate historical Android coverage diagnostics, never release acceptance."""

import argparse
import json
import os
import re
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

from ci_coverage import coverage_job_summary, expected_apis
from report_coverage import coverage_target_met
from run_android_coverage import VARIANTS

WORKFLOW = ".github/workflows/buzin-build.yml"


def github_api(token):
    def get(path):
        request = urllib.request.Request("https://api.github.com" + path, headers={
            "Authorization": "Bearer " + token,
            "Accept": "application/vnd.github+json",
            "User-Agent": "Buzin-Cast-coverage-diagnostic",
        })
        with urllib.request.urlopen(request, timeout=45) as response:
            return json.load(response)
    return get


def iter_pages(get, path, key, page_size, max_pages):
    """Yield API results lazily; do not silently stop at the first page."""
    for page in range(1, max_pages + 1):
        endpoint = path if page == 1 else f"{path}&page={page}"
        response = get(endpoint)
        values = response[key]
        yield from values
        total = response.get("total_count")
        if len(values) < page_size or (type(total) is int and page * page_size >= total):
            return


def select_sources(get, repository, variants, requested=None):
    """Choose an independent trusted source for each edition, newest first."""
    variants = tuple(variants)
    if not variants or len(set(variants)) != len(variants) or any(v not in VARIANTS for v in variants):
        raise ValueError("Invalid diagnostic editions")
    selected = {}
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repository):
        raise ValueError("Invalid repository name")
    root = f"/repos/{repository}/actions"
    if requested is not None:
        if type(requested) is not int or requested <= 0:
            raise ValueError("Invalid source workflow run ID")
        runs = [get(f"{root}/runs/{requested}")]
    else:
        # GitHub's filtered workflow-run listing exposes up to 1,000
        # results. A busy main can move a usable run past the first page
        # while that run's seven-day artifacts are still available.
        runs = iter_pages(get, f"{root}/workflows/buzin-build.yml/runs?branch=main&event=push&per_page=50",
                          "workflow_runs", page_size=50, max_pages=20)
    for run in runs:
        # Do not consume PR artifacts, arbitrary workflows, or a fork's commit.
        sha = run.get("head_sha", "")
        run_id = run.get("id")
        if (run.get("path", "").split("@")[0] != WORKFLOW
                or run.get("event") != "push" or run.get("head_branch") != "main"
                or (run.get("head_repository") or {}).get("full_name", "").lower() != repository.lower()
                or not re.fullmatch(r"[0-9a-f]{40}", sha)
                or type(run_id) is not int or run_id <= 0
                or (requested is not None and run_id != requested)):
            continue
        artifacts = iter_pages(get, f"{root}/runs/{run_id}/artifacts?per_page=100",
                               "artifacts", page_size=100, max_pages=20)
        names = {artifact["name"] for artifact in artifacts if artifact.get("expired") is False}
        for variant in variants:
            if variant in selected or f"coverage-sealed-{variant}" not in names:
                continue
            apis = [api for api in expected_apis(variant) if f"coverage-runtime-{variant}-api-{api}" in names]
            if apis:
                selected[variant] = {"source_run_id": run_id, "source_sha": sha, "variant": variant,
                                     "available_apis_at_selection": apis}
        if len(selected) == len(variants):
            break
    return [selected[variant] for variant in variants if variant in selected]


def select_source(get, repository, variant, requested=None):
    sources = select_sources(get, repository, [variant], requested)
    if not sources:
        raise ValueError("No trusted main workflow has a matching seal and unexpired runtime evidence")
    return sources[0]


def diagnostic_plan(get, repository, variant, requested=None):
    variants = tuple(VARIANTS) if variant == "all" else (variant,)
    sources = select_sources(get, repository, variants, requested)
    by_variant = {source["variant"]: source for source in sources}
    lines = ["**Historical diagnostic plan — not current main acceptance.**", "",
             "| Edition | Historical run | Commit | APIs present at selection |",
             "|---|---:|---|---|"]
    for edition in variants:
        if edition in by_variant:
            source = by_variant[edition]
            apis = ", ".join(map(str, source["available_apis_at_selection"]))
            lines.append(f"| {edition} | {source['source_run_id']} | `{source['source_sha']}` | {apis} |")
        else:
            lines.append(f"| {edition} | No trusted evidence available | — | — |")
    # Keep matrix entries scalar; the source manifest remains exact JSON.
    matrix = {"include": [
        {key: source[key] for key in ("variant", "source_run_id", "source_sha")}
        | {"source_json": json.dumps(source, separators=(",", ":"))}
        for source in sources
    ]}
    return matrix, "\n".join(lines) + "\n"


def validate_diagnostic(source, result, gate_exit):
    """Require a real, coherent measured report; a failed strict gate stays failed."""
    variant = source["variant"]
    acceptance = json.loads((result / "acceptance.json").read_text(encoding="utf-8"))
    summary = json.loads((result / "merged" / "summary.json").read_text(encoding="utf-8"))
    provenance = json.loads((result / "merged" / "merged-inputs.json").read_text(encoding="utf-8"))
    plan = list(expected_apis(variant))
    completed = acceptance["completed_apis"]
    selected = source["available_apis_at_selection"]
    if (not isinstance(selected, list) or not selected
            or any(type(api) is not int or api not in plan for api in selected)
            or sorted(set(selected)) != selected
            or any(api not in completed for api in selected)):
        raise ValueError("Diagnostic report lost API evidence present in the historical plan")
    if (acceptance["variant"] != variant or provenance["variant"] != variant
            or acceptance["required_apis"] != plan or not completed
            or sorted(set(completed)) != completed or any(type(api) is not int or api not in plan for api in completed)
            or provenance["emulator_apis"] != completed or provenance["snapshot_count"] != len(completed)
            or acceptance["missing_apis"] != [api for api in plan if api not in completed]):
        raise ValueError("Diagnostic report is inconsistent with its restored API evidence")
    metrics_met = coverage_target_met(summary["android_and_jvm"], summary["native"])
    if summary.get("target_met") is not metrics_met or acceptance.get("metric_target_met") is not metrics_met:
        raise ValueError("Diagnostic metric status contradicts the exact counters")
    expected_certified = (not acceptance["missing_apis"] and metrics_met
                          and acceptance.get("coverage_gate_exit") == 0)
    if (acceptance.get("target_met") is not expected_certified
            or gate_exit != (0 if expected_certified else 1)):
        raise ValueError("Diagnostic report does not agree with the strict acceptance exit")
    # Cross-check the summarized counts against the two actual measurement
    # maps; a self-consistent status JSON alone is not measurement evidence.
    android = ET.parse(result / "merged" / "android.xml").getroot()
    jvm_totals = {node.get("type"): (int(node.get("covered")),
                  int(node.get("covered")) + int(node.get("missed"))) for node in android.findall("counter")}
    native = json.loads((result / "merged" / "native.json").read_text(encoding="utf-8"))
    native_totals = {metric: (value["covered"], value["count"])
                     for metric, value in native["data"][0]["totals"].items() if "covered" in value}
    for totals, metrics in ((jvm_totals, summary["android_and_jvm"]), (native_totals, summary["native"])):
        if totals != {metric: (value["covered"], value["total"]) for metric, value in metrics.items()}:
            raise ValueError("Diagnostic summary counters disagree with the measured coverage maps")
    return coverage_job_summary(result, variant)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    select = sub.add_parser("select")
    select.add_argument("--repository", required=True)
    select.add_argument("--variant", choices=VARIANTS, required=True)
    select.add_argument("--run-id", default="")
    select.add_argument("--output", type=Path, required=True)
    plan = sub.add_parser("plan")
    plan.add_argument("--repository", required=True)
    plan.add_argument("--variant", choices=(*VARIANTS, "all"), default="all")
    plan.add_argument("--run-id", default="")
    validate = sub.add_parser("validate")
    validate.add_argument("--source", type=Path, required=True)
    validate.add_argument("--result", type=Path, required=True)
    validate.add_argument("--gate-exit", type=int, required=True)
    args = parser.parse_args()
    if args.command == "select":
        source = select_source(github_api(os.environ["GITHUB_TOKEN"]), args.repository, args.variant,
                               int(args.run_id) if args.run_id else None)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(source, indent=2), encoding="utf-8")
        print(json.dumps(source, indent=2))
        with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
            output.write(f"run_id={source['source_run_id']}\nsha={source['source_sha']}\n")
    elif args.command == "plan":
        matrix, summary = diagnostic_plan(github_api(os.environ["GITHUB_TOKEN"]), args.repository, args.variant,
                                          int(args.run_id) if args.run_id else None)
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as output:
            output.write(summary)
        print(summary)
        if not matrix["include"]:
            raise ValueError("No trusted main workflow has a matching seal and unexpired runtime evidence")
        with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
            output.write("matrix=" + json.dumps(matrix, separators=(",", ":")) + "\n")
    else:
        source = json.loads(args.source.read_text(encoding="utf-8"))
        summary = validate_diagnostic(source, args.result, args.gate_exit)
        line = (f"**Historical diagnostic: source run {source['source_run_id']}, "
                f"commit `{source['source_sha']}`. This does not certify the current main commit.**\n\n")
        print(line + summary)


if __name__ == "__main__":
    main()
