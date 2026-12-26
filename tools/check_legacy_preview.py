"""Bind both emulator API matrices to the exact API17 preview APK and test APK.

This is a development gate. It does not accept signed store candidates, prove
physical Fire TV behavior, or imply that every supported transport was tested.
"""
import argparse
import hashlib
import json
from pathlib import Path

PACKAGES = ("com.buzincast.tv.legacy.preview", "com.buzincast.tv.deat.legacy.preview")
INSTRUMENTATION = {
    "controls": "controls=native_rtsp_mdns_http_touch_media_keys_and_sender_replacement",
    "dlna": "dlna=shared_soap_playback_photos_and_lifecycle",
    "fcast": "fcast=shared_transport_dns_txt_tcp_http_controls_and_lifecycle",
}


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check(apk, test_apk, package, evidence):
    if package not in PACKAGES:
        raise ValueError("Expected a separate debug preview package")
    apk_hash, test_hash = digest(apk), digest(test_apk)
    restricted = package == PACKAGES[1]
    expected_ui = "disabled" if restricted else "prepare_stop_pass"
    scenarios = dict(INSTRUMENTATION, recording=(
        "recording=restricted_disabled" if restricted else "recording=native_h264_pcm_mkv_local_play_export_delete"
    ), download=(
        "download=restricted_disabled" if restricted else "download=mp4_hls_dash_multiperiod_bframes_cancel_local_library"
    ))
    reports = [(api, scenario) for api in (17, 22) for scenario in ("about", "tools")]
    reports.extend((17, scenario) for scenario in scenarios)
    verified, errors = [], []
    for api, scenario in reports:
        name = f"api{api}/{scenario}"
        try:
            item = json.loads((evidence / name / "report.json").read_text(encoding="utf-8"))
            if not isinstance(item, dict):
                raise ValueError("Not a JSON object")
            if (item.get("status"), item.get("cleanup")) != ("pass", "uninstalled"):
                raise ValueError("Execution or cleanup did not pass")
            if (item.get("device_sdk"), item.get("package"), item.get("apk_sha256")) != (api, package, apk_hash):
                raise ValueError("Report is for a different API, package or APK")
            if item.get("device_abi") != "x86":
                raise ValueError("Expected the x86 emulator used by this CI")
            if scenario in ("about", "tools"):
                if (item.get("scenario"), item.get("apk_identity"), item.get("native_rtsp")) != (scenario, "pass", "pass"):
                    raise ValueError("Missing UI, preview identity or native RTSP evidence")
                if item.get("locales", {}).get("en") != "pass":
                    raise ValueError("Missing English UI smoke")
                if scenario == "tools" and item.get("recording_ui") != expected_ui:
                    raise ValueError("Recording UI differs from the selected edition")
            else:
                if (item.get("test_apk_sha256"), item.get("instrumentation_result")) != (test_hash, scenarios[scenario]):
                    raise ValueError("Wrong instrumentation APK or scenario")
                if not restricted and scenario == "recording":
                    result = item.get("independent_recording_check", {})
                    if not (result.get("video_packets", 0) >= 50 and result.get("pcm_packets", 0) >= 1):
                        raise ValueError("Independent recording packet check missing")
                if not restricted and scenario == "download":
                    artifacts = item.get("download_artifacts", [])
                    if not isinstance(artifacts, list) or len(artifacts) != 15:
                        raise ValueError("Incomplete download artifact matrix")
                    if any(not isinstance(a, dict) or a.get("file") != f"synthetic-download-{i}.mp4" or a.get("independent_decode") != "pass" or a.get("video_packets", 0) < 100 or a.get("aac_packets", 0) < 300 for i, a in enumerate(artifacts)):
                        raise ValueError("Independent download packet check missing")
            verified.append(name)
        except (OSError, ValueError, TypeError, AttributeError) as error:
            errors.append(f"{name}: {error}")
    return {"status": "failed" if errors else "pass", "package": package,
            "apk_sha256": apk_hash, "test_apk_sha256": test_hash,
            "verified": verified, "errors": errors,
            "scope": "debug preview; API17 x86 transport/export, API17/22 x86 UI and RTSP; not physical or signed release"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--test-apk", type=Path, required=True)
    parser.add_argument("--package", choices=PACKAGES, required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        report = check(args.apk, args.test_apk, args.package, args.evidence)
    except (OSError, ValueError) as error:
        report = {"status": "failed", "errors": [str(error)]}
    serialized = json.dumps(report, indent=2) + "\n"
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(serialized, encoding="utf-8")
    print(serialized, end="")
    return 0 if report["status"] == "pass" else 1


if __name__ == "__main__":
    raise SystemExit(main())
