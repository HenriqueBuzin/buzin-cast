"""Verify the two signed API17 candidates independently of the other work fronts.

The release plan stays shared. Previous APK files must be supplied by the
maintainer; this tool never contacts the Appstore or handles a signing key.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
from zipfile import BadZipFile

from check_fireos_release import (
    ROOT, DEVICE_ABIS, SMOKE_APIS, expected, load_plan, read_apk, receiver_abis,
    signer_fingerprint, verify_smoke,
)

LEGACY_EDITIONS = ("legacy.general", "legacy.nodownload")
PREVIOUS_EDITIONS = ("compat.general", "compat.nodownload", "modern.general", "modern.nodownload")


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def candidate(edition, path, plan, aapt, apksigner):
    actual = read_apk(path, aapt)
    wanted = expected(plan, edition)
    if actual != wanted:
        raise ValueError(f"{edition}: candidate identity differs; expected {wanted}, found {actual}")
    abis = receiver_abis(path, "legacy")
    if not DEVICE_ABIS["legacy"].issubset(abis):
        raise ValueError(f"{edition}: missing the ARMv7 receiver library")
    # Verification starting at API17 requires a valid v1 signature, even when
    # additional signing schemes are present in the APK.
    certificate = signer_fingerprint(path, apksigner, 17)
    return {"edition": edition, **actual, "sha256": sha256(path),
            "nativeReceiverAbis": sorted(abis), "certificate_sha256": certificate}


def previous_release(edition, path, candidates, aapt, apksigner):
    target, region = edition.split(".")
    destination = candidates["legacy." + region]
    actual = read_apk(path, aapt)
    if (actual["package"] != destination["package"] or actual["debuggable"] or
            actual["minSdk"] != {"compat": 22, "modern": 25}[target]):
        raise ValueError(f"{edition}: previous APK is not the expected published edition")
    if not 0 < actual["versionCode"] < destination["versionCode"]:
        raise ValueError(f"{edition}: legacy candidate must have a higher version code than the previous APK")
    certificate = signer_fingerprint(path, apksigner, actual["minSdk"])
    if certificate != destination["certificate_sha256"]:
        raise ValueError(f"{edition}: previous and legacy candidate signing certificates differ")
    return {"edition": edition, **actual, "sha256": sha256(path),
            "certificate_sha256": certificate, "candidate": destination["edition"],
            "versionCodeIncrease": destination["versionCode"] - actual["versionCode"]}


def check(args):
    # Keep partial results meaningful; no static check claims store/device readiness.
    report = {"status": "failed", "candidates": [], "previousApks": [],
              "previousIdentityVerified": False, "emulatorSmokeComplete": False,
              "legacyGateMet": False, "submissionReady": False,
              "scope": "API17 legacy pair only; no physical Fire TV or Appstore/LAT validation"}
    try:
        plan = load_plan(args.plan)
        report["plan_sha256"] = sha256(args.plan)
        candidates = {}
        for edition, path in zip(LEGACY_EDITIONS, (args.general, args.nodownload)):
            item = candidate(edition, path, plan, args.aapt, args.apksigner_jar)
            candidates[edition] = item
            report["candidates"].append(item)
        seen = set()
        for specification in args.previous:
            edition, filename = specification.split("=", 1)
            if edition not in PREVIOUS_EDITIONS or edition in seen:
                raise ValueError("Unknown or repeated previous APK edition: " + edition)
            seen.add(edition)
            report["previousApks"].append(previous_release(edition, Path(filename), candidates,
                                                          args.aapt, args.apksigner_jar))
        report["previousIdentityVerified"] = seen == set(PREVIOUS_EDITIONS)
        if args.require_previous and not report["previousIdentityVerified"]:
            raise ValueError("Missing official previous APKs: " + ", ".join(sorted(set(PREVIOUS_EDITIONS) - seen)))
        smoke, executions = verify_smoke(args.smoke, candidates, False)
        report["emulatorSmoke"] = smoke
        report["emulatorExecutions"] = executions
        missing_smoke = [f"{edition} API{api}" for edition in LEGACY_EDITIONS for api in SMOKE_APIS["legacy"]
                         if api not in smoke.get(edition, [])]
        report["emulatorSmokeComplete"] = not missing_smoke
        if args.require_smoke and missing_smoke:
            raise ValueError("Missing legacy emulator evidence: " + ", ".join(missing_smoke))
        report["legacyGateMet"] = report["previousIdentityVerified"] and report["emulatorSmokeComplete"]
        report["status"] = "pass"
    except (ValueError, KeyError, TypeError, OSError, BadZipFile, subprocess.SubprocessError) as error:
        report["error"] = str(error)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--plan", type=Path, default=ROOT / "gradle/fireos-release.properties")
    parser.add_argument("--general", type=Path, required=True)
    parser.add_argument("--nodownload", type=Path, required=True)
    parser.add_argument("--aapt", required=True)
    parser.add_argument("--apksigner-jar", type=Path, required=True)
    parser.add_argument("--previous", action="append", default=[], metavar="EDITION=APK",
                        help="One of the four actual previously published APK files; repeat for each edition")
    parser.add_argument("--require-previous", action="store_true", help="Require all four signed previous APKs")
    parser.add_argument("--smoke", action="append", default=[], metavar="LEGACY_EDITION=JSON")
    parser.add_argument("--require-smoke", action="store_true", help="Require passing API17 and API22 smoke for both candidates")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    report = check(args)
    result = json.dumps(report, indent=2) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(result, encoding="utf-8")
    print(result, end="")
    return 0 if report["status"] == "pass" else 1


if __name__ == "__main__":
    raise SystemExit(main())
