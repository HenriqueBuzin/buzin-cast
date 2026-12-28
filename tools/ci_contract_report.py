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

from ci_android_contracts import (BASE, PROFILES, SOURCES, contract_selection, verify_contracts,
                                  focused_build_directory, focused_gradle_flags, focused_build_environment,
                                  variant_package)
from run_android_coverage import coverage_identity, native_library, source_identity, verify_packaged_native_library

ROOT = Path(__file__).resolve().parents[1]
PROFILE_NAMES = ("android.ec", "native.profraw")
COMPAT_VARIANTS = ("compat", "compat-deat")


def expected_platform(variant):
    if variant not in COMPAT_VARIANTS:
        raise ValueError("Only the API22 compatibility diagnostics have raw evidence")
    return f"api=22\nprofile=compat\nlegacy=true\nvariant={variant}\n"


PLATFORM = expected_platform("compat")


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


def paths(root, variant="compat"):
    expected_platform(variant)
    build = focused_build_directory(root, variant)
    return build, build / "outputs/apk/debug/app-debug.apk", build / "outputs/apk/androidTest/debug/app-debug-androidTest.apk"


def build_identity(root, variant="compat"):
    build, apk, test_apk = paths(root, variant)
    return {"variant": variant, "commit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
            "source_sha256": source_identity(root),
            **coverage_identity(root, build, apk, test_apk)}


def verify_origin(output, identity, variant="compat"):
    if (output / "platform.txt").read_text() != expected_platform(variant):
        raise ValueError("Only the API22 compatibility diagnostic of the selected edition has raw evidence")
    if identity.get("variant") != variant:
        raise ValueError("Focused build variant does not match the selected edition")
    saved = json.loads((output / "coverage-build-identity.json").read_text())
    if saved != identity:
        raise ValueError("Focused build identity changed after runtime")
    # sha256sum in the emulator runner uses these exact relative APK paths.
    lines = (output / "apk-sha256.txt").read_text().splitlines()
    _, apk, test_apk = paths(Path(), variant)
    expected = [identity["apk_sha256"] + "  " + apk.as_posix(),
                identity["test_apk_sha256"] + "  " + test_apk.as_posix()]
    if lines != expected:
        raise ValueError("Installed APK identity is not the focused build")
    package = variant_package(variant)
    runner = f"instrumentation:{package}.test/androidx.test.runner.AndroidJUnitRunner (target={package})"
    if runner not in (output / "installed-instrumentation.txt").read_text().splitlines():
        raise ValueError("Installed instrumentation does not target the selected edition")


def measure(output, root=ROOT, variant="compat"):
    report = output / "partial-coverage"
    # A previous edition's result must not survive even an origin rejection.
    if report.exists():
        shutil.rmtree(report)
    identity = build_identity(root, variant)
    verify_origin(output, identity, variant)
    build, apk, _ = paths(root, variant)
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
    ndk = re.search(r'^ndk = "([^"]+)"', (root / "gradle/libs.versions.toml").read_text(), re.M).group(1)
    host = {"Linux": "linux-x86_64", "Darwin": "darwin-x86_64"}[platform.system()]
    llvm = sdk / "ndk" / ndk / "toolchains/llvm/prebuilt" / host / "bin"
    binary = native_library(build)
    verify_packaged_native_library(apk, binary, llvm / "llvm-strip")
    report.mkdir()
    with TemporaryDirectory(prefix="focused-compat-coverage-") as directory:
        profiles = Path(directory)
        included, omitted = selected_profiles(output, profiles)
        # Run the ordinary module unit tests alongside measured Android
        # profiles. The resulting map uses all production classes unchanged.
        command = ["bash", str(root / "gradlew"), *focused_gradle_flags(root, variant),
                   f"-PbuzinCoverageData={profiles}",
                   ":app:fullCoverageReport", "--console=plain"]
        with (report / "jacoco.log").open("w") as log:
            subprocess.run(command, cwd=root, env=focused_build_environment(), stdout=log, stderr=subprocess.STDOUT, check=True)
        if build_identity(root, variant) != identity:
            raise ValueError("Compiled mappings changed during focused reporting")
        xml = report / "android.xml"
        shutil.copyfile(build / "reports/jacoco/fullCoverageReport/fullCoverageReport.xml", xml)
        command = [sys.executable, str(root / "tools/collect_native_coverage.py"),
                        "--profiles", str(profiles), "--output", str(report), "--legacy",
                        "--native-binary", str(binary), "--jacoco", str(xml)]
        if variant == "compat-deat":
            command.append("--no-download")
        env = focused_build_environment()
        env["BUZIN_LEGACY"] = "true"
        env["BUZIN_NODOWNLOAD"] = str(variant == "compat-deat").lower()
        subprocess.run(command, cwd=root, env=env, check=True)
    if build_identity(root, variant) != identity:
        raise ValueError("Focused build changed during measurement")
    summary = json.loads((report / "summary.json").read_text())
    manifest = {"classification": "partial diagnostic only", "certified": False, "variant": variant,
                "api": 22, "build": identity, "included": included, "omitted": omitted,
                "jvm_module_unit_tests": True, "native_unit_tests": False,
                "report_sha256": {name: digest(report / name) for name in ("android.xml", "native.json", "summary.json")}}
    (report / "diagnostic.json").write_text(json.dumps(manifest, indent=2) + "\n")
    lines = [f"**API22 {variant} — partial diagnostic, NOT acceptance.**", "",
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
    parser.add_argument("--variant", choices=COMPAT_VARIANTS, default="compat")
    args = parser.parse_args()
    output = args.output.resolve()
    if args.command == "record":
        (output / "coverage-build-identity.json").write_text(json.dumps(build_identity(ROOT, args.variant), indent=2) + "\n")
    else:
        measure(output, variant=args.variant)


if __name__ == "__main__":
    main()
