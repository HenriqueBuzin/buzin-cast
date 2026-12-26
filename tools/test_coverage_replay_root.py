"""Test the sealed emulator replay shell's portable root preflight."""
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest

ROOT = Path(__file__).resolve().parents[1]


class ReplayRootPreflightTests(unittest.TestCase):
    def run_replay(self, api, mode):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            scripts = {
                "python3": r"""#!/bin/bash
printf 'python3 %s\n' "$*" >> "$TRACE"
if [[ "$1" == tools/ci_coverage.py ]]; then
    printf 'build/ci-sealed/compat\n'
elif [[ "$1" != tools/replay_android_coverage.py ]]; then
    exit 7
fi
""",
                "adb": r"""#!/bin/bash
printf 'adb %s\n' "$*" >> "$TRACE"
[[ "$1 $2" == '-s emulator-5554' ]] || exit 9
shift 2
case "$*" in
    root) echo 'adbd is already running as root' ;;
    wait-for-device) ;;
    'shell id')
        case "$MODE" in
            legacy) printf 'uid=0(root) gid=0(root) groups=1003(graphics)\r\n' ;;
            modern) printf 'uid=0(root) gid=0(root) context=u:r:su:s0\n' ;;
            reconnect)
                if [[ ! -e "$TRACE.attempted" ]]; then
                    touch "$TRACE.attempted"
                    exit 1
                fi
                printf 'uid=0(root) gid=0(root)\n'
                ;;
            denied) printf 'uid=2000(shell) gid=0(root) groups=0(root)\n' ;;
            unavailable) exit 1 ;;
            *) exit 8 ;;
        esac
        ;;
    *) exit 8 ;;
esac
""",
                "sleep": "#!/bin/bash\nexit 0\n",
            }
            for name, script in scripts.items():
                target = root / name
                target.write_text(script)
                target.chmod(0o755)
            trace = root / "trace"
            env = dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"],
                       TRACE=str(trace), MODE=mode, API=str(api), VARIANT="compat")
            result = subprocess.run(["bash", "tools/ci_replay_android.sh"], cwd=ROOT,
                                    env=env, capture_output=True, text=True, timeout=10)
            return result, trace.read_text()

    def test_legacy_toolbox_uid_and_offline_diagnostic(self):
        result, trace = self.run_replay(22, "legacy")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("adb -s emulator-5554 shell id\n", trace)
        self.assertNotIn("id -u", trace)
        self.assertIn("tools/replay_android_coverage.py --serial emulator-5554", trace)
        self.assertIn("--legacy-offline", trace)

    def test_modern_root_api25_does_not_request_legacy_offline(self):
        result, trace = self.run_replay(25, "modern")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("adb -s emulator-5554 shell id\n", trace)
        self.assertNotIn("--legacy-offline", trace)

    def test_reconnect_rechecks_actual_uid(self):
        result, trace = self.run_replay(22, "reconnect")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(2, trace.count("adb -s emulator-5554 shell id\n"))

    def test_nonroot_or_unavailable_shell_cannot_start_replay(self):
        for mode in ("denied", "unavailable"):
            with self.subTest(mode=mode):
                result, trace = self.run_replay(22, mode)
                self.assertNotEqual(0, result.returncode)
                self.assertIn("did not provide a root shell", result.stderr)
                self.assertEqual(10, trace.count("adb -s emulator-5554 shell id\n"))
                self.assertNotIn("tools/replay_android_coverage.py", trace)

    def test_shared_preflight_rejects_non_emulator_and_unrequested_apis(self):
        for serial, api in (("physical-device", "22"), ("emulator-5554", "37")):
            with self.subTest(serial=serial, api=api):
                result = subprocess.run(
                    ["bash", "-c", 'source tools/ci_emulator_root.sh; require_emulator_root "$1" "$2"',
                     "test", serial, api],
                    cwd=ROOT, capture_output=True, text=True, timeout=5,
                )
                self.assertNotEqual(0, result.returncode)
                self.assertIn("Root is permitted only for disposable API22/API25 emulators", result.stderr)

    def test_other_apis_never_attempt_root(self):
        result, trace = self.run_replay(37, "denied")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("adb ", trace)
        self.assertIn("tools/replay_android_coverage.py", trace)
        self.assertNotIn("--legacy-offline", trace)
