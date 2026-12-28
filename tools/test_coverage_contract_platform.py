"""Check the workflow's actual platform tuples and shell dispatch without a device."""
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest

from ci_android_contracts import PROFILES

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github/workflows/buzin-relay-contract.yml"
SCRIPT = ROOT / "tools/ci_relay_contract.sh"
REQUIRED = {
    ("22", "compat", "true"),
    ("25", "standard", "false"),
    ("28", "graphics_legacy", "false"),
    ("30", "touch", "false"),
    ("31", "graphics", "false"),
    ("32", "graphics", "false"),
    ("37", "latest", "false"),
}


def workflow_platforms():
    # Read the deliberately simple matrix include block without introducing a
    # PyYAML dependency to the standard-library-only local automation suite.
    matrix = WORKFLOW.read_text().split("      matrix:\n", 1)[1].split("    env:\n", 1)[0]
    return re.findall(r"^          - api: (\d+)\n"
                      r"            profile: (\w+)\n"
                      r"            legacy: (true|false)$", matrix, re.M)


class FocusedPlatformTests(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.trace = self.root / "trace"
        self.bin = self.root / "bin"
        self.bin.mkdir()
        # Simulate only the host/ADB boundary. The production Bash script,
        # preflight, root helper, app paths and sha256sum are actually run.
        self.executable("adb", r"""#!/bin/bash
printf 'adb %s\n' "$*" >> "$TRACE"
[[ "$1 $2" == '-s emulator-5554' ]] || exit 9
shift 2
case "$*" in
    wait-for-device|root) ;;
    'shell getprop ro.build.version.sdk') printf '%s\r\n' "$OBSERVED_API" ;;
    'shell id') printf 'uid=0(root) gid=0(root)\n' ;;
    'install '*|'shell settings '*|'shell svc '*|'shell input '*) ;;
    'logcat -d -t 1500') printf 'fixture logcat\n' ;;
    *) exit 8 ;;
esac
""")
        self.executable("python3", r"""#!/bin/bash
printf 'python3 %s\n' "$*" >> "$TRACE"
case "$1" in
    tools/ci_contract_report.py|tools/ci_android_contracts.py) ;;
    *) exit 7 ;;
esac
""")
        tools = self.root / "tools"
        tools.mkdir()
        shutil.copy2(ROOT / "tools/ci_emulator_root.sh", tools)
        for build_dir in ("build", "build-legacy-coverage"):
            for apk in ("outputs/apk/debug/app-debug.apk",
                        "outputs/apk/androidTest/debug/app-debug-androidTest.apk"):
                path = self.root / "app" / build_dir / apk
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(f"fixture:{build_dir}:{apk}".encode())

    def executable(self, name, contents):
        path = self.bin / name
        path.write_text(contents)
        path.chmod(0o755)

    def run_platform(self, api, profile, legacy, *args, observed=None):
        self.trace.unlink(missing_ok=True)
        env = dict(os.environ, PATH=str(self.bin) + os.pathsep + os.environ["PATH"],
                   TRACE=str(self.trace), CONTRACT_API=api,
                   CONTRACT_PROFILE=profile, CONTRACT_LEGACY=legacy,
                   OBSERVED_API=observed if observed is not None else api)
        result = subprocess.run(["bash", str(SCRIPT), *args], cwd=self.root,
                                env=env, capture_output=True, text=True, timeout=10)
        return result, self.trace.read_text() if self.trace.exists() else ""

    def test_every_required_workflow_row_is_unique_supported_and_preflight_is_host_only(self):
        rows = workflow_platforms()
        self.assertEqual(REQUIRED, set(rows))
        self.assertEqual(len(REQUIRED), len(rows))
        self.assertEqual(set(PROFILES), {profile for _, profile, _ in rows})
        for api, profile, legacy in rows:
            with self.subTest(api=api, profile=profile):
                result, trace = self.run_platform(api, profile, legacy, "--validate-platform")
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertIn(f"{api}/{profile}/{legacy}", result.stdout)
                self.assertEqual("", trace)
                self.assertFalse((self.root / "build").exists())
        workflow = WORKFLOW.read_text()
        self.assertLess(workflow.index("--initialize-report"),
                        workflow.index("bash tools/ci_relay_contract.sh --validate-platform"))
        self.assertLess(workflow.index("bash tools/ci_relay_contract.sh --validate-platform"),
                        workflow.index(":app:assembleDebug"))
        self.assertRegex(workflow, r"Publish the focused method ledger[^\n]*\n        if: always\(\)")
        self.assertIn('cat build/android-contracts/summary.md >> "$GITHUB_STEP_SUMMARY"', workflow)

    def test_every_workflow_row_dispatches_the_intended_profile_and_apks(self):
        rows = workflow_platforms()
        for api, profile, legacy in rows:
            with self.subTest(api=api, profile=profile):
                result, trace = self.run_platform(api, profile, legacy)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertIn(f"python3 tools/ci_android_contracts.py --serial emulator-5554 "
                              f"--output build/android-contracts --profile {profile}\n", trace)
                build = "build-legacy-coverage" if legacy == "true" else "build"
                flags = "-r" if api == "22" else "-r -g"
                self.assertIn(f"adb -s emulator-5554 install {flags} app/{build}/outputs/apk/debug/app-debug.apk\n", trace)
                self.assertIn(f"adb -s emulator-5554 install {flags} app/{build}/outputs/apk/androidTest/debug/app-debug-androidTest.apk\n", trace)
                self.assertEqual(api == "22", "adb -s emulator-5554 root\n" in trace)
                self.assertEqual(profile == "compat", "python3 tools/ci_contract_report.py record" in trace)
                self.assertEqual(f"api={api}\nprofile={profile}\nlegacy={legacy}\n",
                                 (self.root / "build/android-contracts/platform.txt").read_text())
                hashes = (self.root / "build/android-contracts/apk-sha256.txt").read_text()
                self.assertEqual(2, len(hashes.splitlines()))
                self.assertIn(f"app/{build}/outputs/apk/debug/app-debug.apk", hashes)

    def test_rejects_wrong_profile_legacy_build_or_observed_sdk(self):
        for api, profile, legacy in (
            ("28", "graphics", "false"), ("30", "standard", "false"),
            ("22", "compat", "false"), ("25", "standard", "true"),
            ("36", "latest", "false"), ("37", "unknown", "false"),
        ):
            with self.subTest(api=api, profile=profile, legacy=legacy):
                for args in ((), ("--validate-platform",)):
                    result, trace = self.run_platform(api, profile, legacy, *args)
                    self.assertNotEqual(0, result.returncode)
                    self.assertIn("Unsupported focused contract platform", result.stderr)
                    self.assertEqual("", trace)
        result, trace = self.run_platform("28", "graphics_legacy", "false", observed="30")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("shell getprop ro.build.version.sdk", trace)
        self.assertNotIn(" install ", trace)
        self.assertNotIn("python3 ", trace)
        result, trace = self.run_platform("30", "touch", "false", "--invalid")
        self.assertEqual(2, result.returncode)
        self.assertEqual("", trace)


if __name__ == "__main__":
    unittest.main()
