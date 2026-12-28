"""Verify the shell CI dispatch without an Android SDK or emulator."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("ci_legacy_preview.sh").resolve()
SCENARIOS = ("about", "appearance", "tools", "settings", "discovery", "media_settings", "hevc_transport", "advertisement", "orientation", "controls", "metadata", "dlna", "fcast", "url_service", "native_url", "recording", "download")


class PreviewMatrixDispatchTest(unittest.TestCase):
    def run_matrix(self, api, fail=""):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            bin_dir = work / "bin"
            bin_dir.mkdir()
            stub = bin_dir / "python3"
            stub.write_text("""#!/bin/bash
printf '%s\\n' "$*" >> "$CALLS"
for arg in "$@"; do
    if [[ "$arg" == "$FAIL_FLAG" ]]; then exit 1; fi
done
""")
            stub.chmod(0o755)
            for executable in ("ffmpeg", "ffprobe"):
                path = bin_dir / executable
                path.write_text("#!/bin/bash\nexit 0\n")
                path.chmod(0o755)
            calls = work / "calls"
            process = subprocess.run(["bash", str(SCRIPT), str(api)], cwd=work, env=dict(
                os.environ, PATH=f'{bin_dir}:{os.environ["PATH"]}', ANDROID_HOME=str(work/"sdk"),
                APK_BUILD="legacy-build", PACKAGE="com.buzincast.tv.legacy.preview",
                CALLS=str(calls), FAIL_FLAG=fail
            ), capture_output=True, text=True, timeout=10)
            return process, calls.read_text().splitlines() if calls.exists() else []

    def test_every_core_scenario_runs_for_each_api(self):
        for api in (17, 22):
            with self.subTest(api=api):
                process, calls = self.run_matrix(api)
                self.assertEqual(0, process.returncode, process.stderr)
                self.assertEqual(len(SCENARIOS), len(calls))
                for scenario, call in zip(SCENARIOS, calls):
                    self.assertIn(f"--device-sdk {api}", call)
                    self.assertIn(f"--output build/legacy-ci/api{api}/{scenario}", call)
                    self.assertIn("--apk legacy-build/outputs/apk/debug/fireos-legacy-debug.apk", call)
                self.assertIn("--metadata", calls[SCENARIOS.index("metadata")].split())
                for name in ("controls", "url_service", "native_url"):
                    self.assertIn("--"+name.replace("_", "-"), calls[SCENARIOS.index(name)].split())
                self.assertIn("--ffprobe", calls[SCENARIOS.index("hevc_transport")])
                self.assertIn("--ffmpeg", calls[SCENARIOS.index("hevc_transport")])
                self.assertIn("--ffprobe", calls[-1])
                self.assertIn("--ffmpeg", calls[-1])

    def test_failed_scenario_does_not_skip_remaining_evidence(self):
        process, calls = self.run_matrix(22, "--dlna")
        self.assertNotEqual(0, process.returncode)
        self.assertEqual(len(SCENARIOS), len(calls))
        self.assertIn("Failed API 22 scenarios: dlna", process.stderr)

    def test_unsupported_api_fails_before_dispatch(self):
        process, calls = self.run_matrix(23)
        self.assertEqual(2, process.returncode)
        self.assertFalse(calls)


if __name__ == "__main__":
    unittest.main()
