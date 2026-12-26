"""Exercise the preview evidence gate with synthetic reports (not device evidence)."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from check_legacy_preview import PACKAGES, INSTRUMENTATION, check, digest


class PreviewGateTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.apk = self.root / "app.apk"
        self.apk.write_bytes(b"preview")
        self.test_apk = self.root / "test.apk"
        self.test_apk.write_bytes(b"instrumentation")

    def write_reports(self, package):
        regional = package == PACKAGES[1]
        base = {"status": "pass", "cleanup": "uninstalled", "package": package,
                "device_abi": "x86", "apk_sha256": digest(self.apk)}
        scenarios = dict(INSTRUMENTATION, recording="recording=restricted_disabled" if regional else
                         "recording=native_h264_pcm_mkv_local_play_export_delete", download="download=restricted_disabled" if regional else
                         "download=mp4_hls_dash_multiperiod_bframes_cancel_local_library")
        for api in (17, 22):
            for scenario in ("about", "tools"):
                self.write(api, scenario, dict(base, device_sdk=api, scenario=scenario, apk_identity="pass",
                                               native_rtsp="pass", locales={"en": "pass"},
                                               recording_ui="disabled" if regional else "prepare_stop_pass"))
        for scenario, result in scenarios.items():
            data = dict(base, device_sdk=17, instrumentation_result=result, test_apk_sha256=digest(self.test_apk))
            if not regional and scenario == "recording":
                data["independent_recording_check"] = {"video_packets": 50, "pcm_packets": 1}
            if not regional and scenario == "download":
                data["download_artifacts"] = [{"file": f"synthetic-download-{i}.mp4", "independent_decode": "pass",
                                               "video_packets": 100, "aac_packets": 300} for i in range(15)]
            self.write(17, scenario, data)

    def path(self, api, scenario):
        return self.root / f"api{api}/{scenario}/report.json"

    def write(self, api, scenario, data):
        path = self.path(api, scenario)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data), encoding="utf-8")

    def modify(self, api, scenario, **fields):
        data = json.loads(self.path(api, scenario).read_text())
        data.update(fields)
        self.write(api, scenario, data)

    def gate(self, package):
        return check(self.apk, self.test_apk, package, self.root)

    def test_complete_general_and_regional_matrices(self):
        for package in PACKAGES:
            self.write_reports(package)
            report = self.gate(package)
            self.assertEqual("pass", report["status"], report)
            self.assertEqual(9, len(report["verified"]))

    def test_rejects_missing_report(self):
        self.write_reports(PACKAGES[0])
        self.path(22, "about").unlink()
        report = self.gate(PACKAGES[0])
        self.assertEqual("failed", report["status"])
        self.assertEqual(8, len(report["verified"]))

    def test_rejects_different_apk_and_instrumentation(self):
        self.write_reports(PACKAGES[0])
        self.modify(22, "about", apk_sha256="wrong")
        self.modify(17, "dlna", test_apk_sha256="wrong")
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))

    def test_rejects_failed_smoke_and_different_api(self):
        self.write_reports(PACKAGES[0])
        self.modify(22, "tools", device_sdk=17)
        self.modify(17, "about", native_rtsp="fail")
        self.modify(17, "controls", cleanup="failed")
        self.assertEqual(3, len(self.gate(PACKAGES[0])["errors"]))

    def test_rejects_regional_recording_or_download_enabled(self):
        self.write_reports(PACKAGES[1])
        self.modify(22, "tools", recording_ui="prepare_stop_pass")
        self.modify(17, "download", instrumentation_result="download=mp4_hls_dash_multiperiod_bframes_cancel_local_library")
        self.assertEqual(2, len(self.gate(PACKAGES[1])["errors"]))

    def test_requires_independent_media_checks_and_complete_matrix(self):
        self.write_reports(PACKAGES[0])
        self.modify(17, "recording", independent_recording_check={})
        self.modify(17, "download", download_artifacts=[])
        self.assertEqual(2, len(self.gate(PACKAGES[0])["errors"]))


if __name__ == "__main__":
    unittest.main()
