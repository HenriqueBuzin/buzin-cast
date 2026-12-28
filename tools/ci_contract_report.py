"""Measure the focused compatibility run; never produce sealed acceptance."""
import argparse
import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import sys
from pathlib import Path
from tempfile import TemporaryDirectory

from ci_android_contracts import BASE, PROFILES, SOURCES, contract_selection, verify_contracts
from run_android_coverage import coverage_identity, native_library, source_identity, verify_packaged_native_library

ROOT = Path(__file__).resolve().parents[1]
PROFILE_NAMES = ("android.ec", "native.profraw")
PLATFORM = "api=22\nprofile=compat\nlegacy=true\n"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def selected_profiles(output, destination, sources=SOURCES, suites=PROFILES["compat"]):
    """Copy only successful exact transcript/profile pairs, never stale extras."""
    entries = json.loads((output / "results.json").read_text())
    if not isinstance(entries, list) or not entries or len(entries) > len(suites):
        raise ValueError("Invalid focused result inventory")
    # Accept historical prefix ledgers and current complete planned inventories.
    if [entry.get("class") for entry in entries] != [BASE + name for name, _ in suites[:len(entries)]]:
        raise ValueError("Unexpected or duplicate focused result class")
    included, omitted = [], []
    for index, (name, prefix) in enumerate(suites):
        _, expected = contract_selection(name, (sources / f"{name}.kt").read_text(), prefix)
        if index >= len(entries):
            omitted.append({"class": BASE + name, "reason": "not executed", "expected": len(expected)})
            continue
        entry = entries[index]
        if type(entry.get("passed")) is not bool or entry.get("expected") != len(expected):
            raise ValueError(f"Invalid result for {name}")
        if not entry["passed"]:
            reason = ("not executed" if entry.get("state") == "not_run" else
                      "no finalized runtime evidence" if entry.get("state") == "running" else
                      "did not pass")
            omitted.append({"class": BASE + name, "reason": reason, "expected": len(expected)})
            continue
        if entry.get("state") in {"not_run", "running"}:
            raise ValueError(f"Non-terminal result for {name} cannot pass")
        transcript = output / f"{name}.txt"
        count = verify_contracts(expected, transcript.read_text(errors="replace"))
        if entry.get("executed") != count:
            raise ValueError(f"Executed count mismatch for {name}")
        sizes, hashes = entry.get("profiles", {}), entry.get("profile_sha256", {})
        if set(sizes) != set(PROFILE_NAMES) or set(hashes) != set(PROFILE_NAMES):
            raise ValueError(f"Incomplete profile pair for {name}")
        for profile in PROFILE_NAMES:
            source = output / "coverage" / f"{name}-{profile}"
            data = source.read_bytes()
            if not data or type(sizes[profile]) is not int or len(data) != sizes[profile] or hashlib.sha256(data).hexdigest() != hashes[profile]:
                raise ValueError(f"Profile identity mismatch for {name}/{profile}")
            (destination / source.name).write_bytes(data)
        included.append({"class": BASE + name, "executed": count,
                         "transcript_sha256": digest(transcript), "profile_sha256": hashes})
    if not included:
        raise ValueError("No passing focused runtime group supplies coverage")
    return included, omitted


def paths(root):
    build = root / "app/build-legacy-coverage"
    return build, build / "outputs/apk/debug/app-debug.apk", build / "outputs/apk/androidTest/debug/app-debug-androidTest.apk"


def build_identity(root):
    build, apk, test_apk = paths(root)
    return {"commit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
            "source_sha256": source_identity(root),
            **coverage_identity(root, build, apk, test_apk)}


def verify_origin(output, identity):
    if (output / "platform.txt").read_text() != PLATFORM:
        raise ValueError("Only the API22 compatibility diagnostic has raw evidence")
    saved = json.loads((output / "coverage-build-identity.json").read_text())
    if saved != identity:
        raise ValueError("Focused build identity changed after runtime")
    # sha256sum in the emulator runner uses these exact relative APK paths.
    lines = (output / "apk-sha256.txt").read_text().splitlines()
    expected = [
        identity["apk_sha256"] + "  app/build-legacy-coverage/outputs/apk/debug/app-debug.apk",
        identity["test_apk_sha256"] + "  app/build-legacy-coverage/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
    ]
    if lines != expected:
        raise ValueError("Installed APK identity is not the focused build")


def measure(output, root=ROOT):
    identity = build_identity(root)
    verify_origin(output, identity)
    build, apk, _ = paths(root)
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
    ndk = re.search(r'^ndk = "([^"]+)"', (root / "gradle/libs.versions.toml").read_text(), re.M).group(1)
    host = {"Linux": "linux-x86_64", "Darwin": "darwin-x86_64"}[platform.system()]
    llvm = sdk / "ndk" / ndk / "toolchains/llvm/prebuilt" / host / "bin"
    binary = native_library(build)
    verify_packaged_native_library(apk, binary, llvm / "llvm-strip")
    report = output / "partial-coverage"
    # A previous report must never survive a failed retry.
    if report.exists():
        shutil.rmtree(report)
    report.mkdir()
    with TemporaryDirectory(prefix="focused-compat-coverage-") as directory:
        profiles = Path(directory)
        included, omitted = selected_profiles(output, profiles)
        # Run the ordinary module unit tests alongside measured Android
        # profiles. The resulting map uses all production classes unchanged.
        command = ["bash", str(root / "gradlew"), "-PbuzinAbis=x86_64", "-PbuzinLegacy=true",
                   "-PbuzinCoverage=true", "-PbuzinNoDownload=false", f"-PbuzinCoverageData={profiles}",
                   ":app:fullCoverageReport", "--console=plain"]
        with (report / "jacoco.log").open("w") as log:
            subprocess.run(command, cwd=root, stdout=log, stderr=subprocess.STDOUT, check=True)
        if build_identity(root) != identity:
            raise ValueError("Compiled mappings changed during focused reporting")
        xml = report / "android.xml"
        shutil.copyfile(build / "reports/jacoco/fullCoverageReport/fullCoverageReport.xml", xml)
        subprocess.run([sys.executable, str(root / "tools/collect_native_coverage.py"),
                        "--profiles", str(profiles), "--output", str(report), "--legacy",
                        "--native-binary", str(binary), "--jacoco", str(xml)], cwd=root, check=True)
    if build_identity(root) != identity:
        raise ValueError("Focused build changed during measurement")
    summary = json.loads((report / "summary.json").read_text())
    manifest = {"classification": "partial diagnostic only", "certified": False, "variant": "compat",
                "api": 22, "build": identity, "included": included, "omitted": omitted,
                "jvm_module_unit_tests": True, "native_unit_tests": False,
                "report_sha256": {name: digest(report / name) for name in ("android.xml", "native.json", "summary.json")}}
    (report / "diagnostic.json").write_text(json.dumps(manifest, indent=2) + "\n")
    lines = ["**API22 compat — partial diagnostic, NOT acceptance.**", "",
             f"Passing groups measured: {len(included)}/{len(PROFILES['compat'])}; "
             f"methods: {sum(group['executed'] for group in included)}.", "",
             "| Metric | Covered / Total | Percent |", "|---|---:|---:|"]
    for key in ("android_and_jvm", "native"):
        for metric, value in summary[key].items():
            lines.append(f"| {key} / {metric} | {value['covered']}/{value['total']} | {value['percent']}% |")
    message = "\n".join(lines) + "\n"
    print(message)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a") as log:
            log.write(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("record", "measure"))
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    output = args.output.resolve()
    if args.command == "record":
        (output / "coverage-build-identity.json").write_text(json.dumps(build_identity(ROOT), indent=2) + "\n")
    else:
        measure(output)


if __name__ == "__main__":
    main()
