"""Verify the two signed API17 candidates independently of the other work fronts.

The release plan stays shared. Previous APK files must be supplied by the
maintainer; this tool never contacts the Appstore or handles a signing key.
"""
import argparse
import hashlib
import json
import re
from pathlib import Path
import subprocess
from zipfile import BadZipFile

from check_fireos_release import (
    ROOT, DEVICE_ABIS, SMOKE_APIS, expected, load_plan, read_apk, receiver_abis,
    signer_fingerprint, verify_smoke,
)
from check_legacy_wire_settings import ALAC_FEATURE, CODEC_FEATURES, PCM_FEATURE

LEGACY_EDITIONS = ("legacy.general", "legacy.nodownload")
PREVIOUS_EDITIONS = ("compat.general", "compat.nodownload", "modern.general", "modern.nodownload")
UPGRADE_PORT = 17070
UPGRADE_MEDIA = {"max_fps": 24, "overscanned": True, "alac_enabled": True, "aac_enabled": False}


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


def upgrade_settings(name):
    return {"server_name": name, "server_port": UPGRADE_PORT, **UPGRADE_MEDIA}


def verify_upgrade_observations(evidence):
    """Check actual non-default values, not just equality of two snapshots."""
    before, after = evidence.get("previous_rtsp"), evidence.get("legacy_rtsp")
    if not isinstance(before, dict) or not isinstance(after, dict):
        raise ValueError("Missing RTSP observations")
    name = before.get("name")
    if not isinstance(name, str) or not re.fullmatch(r"BuzinUpgrade-[0-9a-f]{12}", name):
        raise ValueError("Missing synthetic receiver name")
    for snapshot in (before, after):
        if (snapshot.get("name") != name or type(snapshot.get("port")) is not int or
                snapshot["port"] != UPGRADE_PORT or snapshot.get("native_rtsp") != "pass"):
            raise ValueError("Update did not preserve the observed receiver name and port")
        if (type(snapshot.get("max_fps")) is not int or snapshot["max_fps"] != UPGRADE_MEDIA["max_fps"] or
                snapshot.get("overscanned") is not UPGRADE_MEDIA["overscanned"]):
            raise ValueError("Update did not preserve native FPS and overscan")
        for field in ("device_id_token", "public_key_token"):
            token = snapshot.get(field)
            if not isinstance(token, str) or not re.fullmatch(r"[0-9a-f]{64}", token):
                raise ValueError("Missing per-run AirPlay identity evidence")
    if before != after:
        raise ValueError("Update changed the AirPlay receiver identity")
    expected = upgrade_settings(name)
    for field in ("previous_settings", "legacy_settings"):
        stored = evidence.get(field)
        if (not isinstance(stored, dict) or stored != expected or
                any(type(stored[key]) is not type(value) for key, value in expected.items())):
            raise ValueError("APK did not retain the requested settings: "+field)
    # The previous Android build exposes codec choices through LIST_SETTINGS.
    # The legacy runtime additionally sets the matching RAOP feature bits.
    features = evidence.get("legacy_features")
    if (type(features) is not int or not 0 <= features < 1 << 64 or
            (features & CODEC_FEATURES) != (PCM_FEATURE | ALAC_FEATURE)):
        raise ValueError("Legacy RTSP codec offer does not match the previous settings")
    return list(expected)


def verify_upgrades(inputs, candidates, previous):
    """Bind real API22 replacement evidence to the exact two signed files."""
    verified = {}
    for specification in inputs:
        edition, filename = specification.split("=", 1)
        if edition not in candidates or edition in verified:
            raise ValueError("Unknown or repeated upgrade edition: "+edition)
        destination = candidates[edition]
        source_edition = "compat."+edition.split(".")[1]
        source = previous.get(source_edition)
        if source is None:
            raise ValueError("Upgrade evidence requires the actual previous API22 APK: "+source_edition)
        evidence = json.loads(Path(filename).read_text(encoding="utf-8"))
        if not isinstance(evidence, dict):
            raise ValueError("Expected a JSON object in upgrade report: "+edition)
        required = {"status":"pass","cleanup":"uninstalled","replacement_install":"pass",
                    "edition":edition,"previous_edition":source_edition,"device_sdk":22,
                    "package":destination["package"],"candidate_apk_sha256":destination["sha256"],
                    "previous_apk_sha256":source["sha256"],"certificate_sha256":destination["certificate_sha256"]}
        if any(evidence.get(key) != value for key,value in required.items()):
            raise ValueError("Upgrade did not pass or refers to different APKs/device: "+edition)
        abi = evidence.get("installed_abi")
        if abi not in ("armeabi-v7a","x86") or abi not in destination["nativeReceiverAbis"]:
            raise ValueError("Upgrade native ABI differs from the candidate: "+edition)
        old, new = evidence.get("previous_install"), evidence.get("legacy_install")
        if (not isinstance(old,dict) or not isinstance(new,dict) or
                old.get("versionCode") != source["versionCode"] or new.get("versionCode") != destination["versionCode"] or
                old.get("abi") != abi or new.get("abi") != abi or
                type(old.get("uid")) is not int or old["uid"] <= 0 or old["uid"] != new.get("uid") or
                not isinstance(old.get("firstInstallTime"),str) or not old["firstInstallTime"] or
                old["firstInstallTime"] != new.get("firstInstallTime")):
            raise ValueError("Update did not preserve installed package identity: "+edition)
        preserved = verify_upgrade_observations(evidence)
        if evidence.get("preferences_preserved") != preserved:
            raise ValueError("Missing verified upgrade preferences: "+edition)
        verified[edition] = {"device_sdk":22,"installed_abi":abi,"previous_sha256":source["sha256"],
                             "candidate_sha256":destination["sha256"],"preferences_preserved":preserved}
    return verified


def check(args):
    # Keep partial results meaningful; no static check claims store/device readiness.
    report = {"status": "failed", "candidates": [], "previousApks": [],
              "previousIdentityVerified": False, "emulatorSmokeComplete": False,
              "legacyGateMet": False, "emulatorUpgradeComplete": False, "upgradeGateMet": False, "submissionReady": False,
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
        previous = {}
        for specification in args.previous:
            edition, filename = specification.split("=", 1)
            if edition not in PREVIOUS_EDITIONS or edition in seen:
                raise ValueError("Unknown or repeated previous APK edition: " + edition)
            seen.add(edition)
            item = previous_release(edition, Path(filename), candidates, args.aapt, args.apksigner_jar)
            previous[edition] = item
            report["previousApks"].append(item)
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
        upgrades = verify_upgrades(args.upgrade, candidates, previous)
        report["emulatorUpgrades"] = upgrades
        report["emulatorUpgradeComplete"] = set(upgrades) == set(LEGACY_EDITIONS)
        if args.require_upgrade and not report["emulatorUpgradeComplete"]:
            raise ValueError("Missing API22 replacement evidence: "+", ".join(sorted(set(LEGACY_EDITIONS)-set(upgrades))))
        report["upgradeGateMet"] = report["legacyGateMet"] and report["emulatorUpgradeComplete"]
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
    parser.add_argument("--upgrade", action="append", default=[], metavar="LEGACY_EDITION=JSON",
                        help="API22 in-place replacement report from test_legacy_upgrade.py")
    parser.add_argument("--require-upgrade", action="store_true", help="Require real compatible APK replacement evidence for both editions")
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
