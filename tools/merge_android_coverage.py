"""Merge raw execution evidence for one unchanged APK across emulator APIs.

Requires immutable snapshots produced by run_android_coverage.py. Refuses to
combine editions or compiled inputs; percentages are never averaged. Reuses
archived class/native mappings (or matching live mappings for older snapshots)
to recalculate every metric.
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import uuid
from pathlib import Path

from run_android_coverage import (
    VARIANTS, compiled_auxiliary_hashes, coverage_identity, coverage_subprocess_environment, regional_debug_assets,
    source_identity,
)
from test_emulator import COVERAGE_REQUIRED_RESULTS, LOCAL_NETWORK_CHECKS, NOTIFICATION_CHECK, validate_full_instrumentation


IDENTITY_KEYS=("apk_sha256","test_apk_sha256","class_files_sha256","class_counts","native_library_sha256")
ARCHIVED_IDENTITY_KEYS = ("source_files_sha256", "compiled_auxiliary_sha256")


def validate_snapshots(snapshots):
    if not snapshots:
        raise ValueError("At least one snapshot is required")
    manifests=[]
    for snapshot in snapshots:
        manifest=json.loads((snapshot/"manifest.json").read_text(encoding="utf-8"))
        if manifest.get("variant") not in VARIANTS or any(key not in manifest for key in IDENTITY_KEYS):
            raise ValueError("Snapshot is missing its variant or compiled-input identity")
        minimum=22 if VARIANTS[manifest["variant"]][0] else 25
        if not isinstance(manifest.get("emulator_api"),int) or manifest["emulator_api"]<minimum:
            raise ValueError("Snapshot has an invalid emulator API for its variant")
        results=json.loads((snapshot/"results.json").read_text(encoding="utf-8"))
        names = {result.get("test") for result in results}
        if not all(result.get("passed") is True for result in results) or not COVERAGE_REQUIRED_RESULTS.issubset(names):
            raise ValueError("Snapshot must contain a completed instrumented/native/extended UI run")
        if manifest["emulator_api"] >= 33 and NOTIFICATION_CHECK not in names:
            raise ValueError("Android API 33+ snapshots must contain the notification denial check")
        if manifest["emulator_api"] >= 37 and not names.issuperset(LOCAL_NETWORK_CHECKS):
            raise ValueError("Android API 37+ snapshots must contain all local network permission checks")
        runner=next(result for result in results if result["test"]=="Android socket integration")
        if runner.get("test_class") is not None:
            raise ValueError("Snapshot must contain the full Android instrumentation suite, without --test-class")
        try:
            checkpoints = validate_full_instrumentation(runner)
        except AssertionError as error:
            raise ValueError("Snapshot instrumentation contains missing, failed or skipped tests") from error
        # A sharded run must include the exact raw JVM/native checkpoint
        # from each successful process; having only another shard's data is
        # not enough even when all method transcripts are green.
        if checkpoints is not None:
            for checkpoint in checkpoints:
                for suffix in ("android.ec", "native.profraw"):
                    profile = snapshot/f"{checkpoint}-{suffix}"
                    if not profile.is_file() or not profile.stat().st_size:
                        raise ValueError(f"Snapshot is missing instrumentation shard checkpoint {profile.name}")
        if not list(snapshot.glob("*.ec")) or not list(snapshot.glob("*.profraw")):
            raise ValueError("Snapshot is missing raw Android or native execution data")
        if manifest.get("archived_mappings"):
            if manifest.get("source_files_sha256") and source_identity(snapshot,archive=snapshot) != manifest["source_files_sha256"]:
                raise ValueError("Archived production sources do not match the compilation fingerprint")
            identity=coverage_identity(snapshot,snapshot,snapshot/"inputs/app.apk",snapshot/"inputs/test.apk",archive=snapshot)
            if any(identity[key]!=manifest[key] for key in IDENTITY_KEYS):
                raise ValueError("Archived compiled inputs do not match snapshot identity")
            if not all((snapshot/file).is_file() for file in ("core.exec","domain.exec")):
                raise ValueError("Archived JVM execution data is missing")
            auxiliary = manifest.get("compiled_auxiliary_sha256")
            if auxiliary is not None and compiled_auxiliary_hashes(snapshot) != auxiliary:
                raise ValueError("Sealed build unit coverage or native test executable changed")
        manifests.append(manifest)
    first=manifests[0]
    for manifest in manifests[1:]:
        if manifest["variant"]!=first["variant"] or any(manifest[key]!=first[key] for key in IDENTITY_KEYS):
            raise ValueError("Cannot merge different variants or compiled inputs")
        if any(manifest.get(key) != first.get(key) for key in ARCHIVED_IDENTITY_KEYS):
            raise ValueError("Cannot merge different archived sources or compiled test inputs")
    return first,sorted({manifest["emulator_api"] for manifest in manifests})


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--snapshot",type=Path,action="append",required=True)
    parser.add_argument("--output",type=Path,required=True)
    parser.add_argument("--sdk-root",type=Path)
    parser.add_argument("--require-100",action="store_true")
    args=parser.parse_args()
    snapshots=list(dict.fromkeys(path.resolve() for path in args.snapshot))
    # Check all metadata before copying profiles or running Gradle.
    manifest,apis=validate_snapshots(snapshots)
    root=Path(__file__).resolve().parents[1]
    legacy,regional=VARIANTS[manifest["variant"]]
    suffix=("-legacy" if legacy else "")+("-nodownload" if regional else "")
    build=root/("app/build"+suffix+"-coverage")
    apk=build/"outputs/apk/debug/app-debug.apk"
    test_apk=build/"outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    expected={key:manifest[key] for key in IDENTITY_KEYS}
    archived=next((snapshot for snapshot in snapshots if (snapshot/"inputs/libairplay_native.so").is_file()),None)
    if manifest.get("archived_mappings") and archived is None:
        raise SystemExit("Snapshot declares archived mappings but its compiled inputs are missing")
    if coverage_identity(root,build,apk,test_apk,archive=archived)!=expected:
        raise SystemExit("Current compiled mappings do not match the snapshots; restore/rebuild the matching APK")
    output=args.output.resolve()
    execution=output/"execution"/uuid.uuid4().hex
    execution.mkdir(parents=True)
    for index,snapshot in enumerate(snapshots):
        target=execution/str(index)
        target.mkdir()
        for pattern in ("*.ec","*.profraw","*.exec"):
            for file in snapshot.glob(pattern):
                shutil.copyfile(file,target/file.name)
    env=coverage_subprocess_environment()
    if args.sdk_root:
        env["ANDROID_HOME"]=str(args.sdk_root.resolve())
    for name in ("buzinLegacy","buzinNoDownload","buzinRegionalAppstoreAssets"):
        env.pop("ORG_GRADLE_PROJECT_"+name,None)
    env["BUZIN_LEGACY"]=str(legacy).lower()
    env["BUZIN_NODOWNLOAD"]=str(regional).lower()
    flags=["-PbuzinCoverage=true","-PbuzinAbis=x86_64","-PbuzinLegacy="+str(legacy).lower(),"-PbuzinNoDownload="+str(regional).lower(),"-PbuzinCoverageData="+str(execution)]
    if archived is not None:
        flags.append("-PbuzinCoverageMappings="+str(archived))
    if regional:
        flags.append("-PbuzinRegionalAppstoreAssets="+str(regional_debug_assets(root)))
    gradle=[str(root/"gradlew.bat")] if os.name=="nt" else ["bash",str(root/"gradlew")]
    with (output/"jacoco.log").open("w",encoding="utf-8") as log:
        checks=[] if archived is not None else [":receiver-core:check",":dlna-domain:check"]
        subprocess.run(gradle+flags+checks+[":app:fullCoverageReport","--console=plain"],cwd=root,env=env,stdout=log,stderr=subprocess.STDOUT,check=True)
    if coverage_identity(root,build,apk,test_apk,archive=archived)!=expected:
        raise SystemExit("Compiled mappings changed while reporting; merged result is invalid")
    shutil.copyfile(build/"reports/jacoco/fullCoverageReport/fullCoverageReport.xml",output/"android.xml")
    command=[sys.executable,str(root/"tools/collect_native_coverage.py"),"--profiles",str(execution),"--output",str(output)]
    if archived is not None:
        command += ["--native-binary",str(archived/"inputs/libairplay_native.so"),"--native-source-dir",str(archived/"sources/native"),"--jacoco",str(output/"android.xml")]
    if legacy: command.append("--legacy")
    if regional: command.append("--no-download")
    if args.require_100: command.append("--require-100")
    # Retain provenance even when the strict metric check returns nonzero.
    archived_identity = {key: manifest[key] for key in ARCHIVED_IDENTITY_KEYS if key in manifest}
    provenance = {"variant": manifest["variant"], "emulator_apis": apis, "snapshot_count": len(snapshots),
                  **expected, **archived_identity}
    (output/"merged-inputs.json").write_text(json.dumps(provenance, indent=2), encoding="utf-8")
    subprocess.run(command,cwd=root,env=env,check=True)


if __name__=="__main__":
    main()
