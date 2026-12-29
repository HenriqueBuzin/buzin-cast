"""Check the workflow's actual platform tuples and shell dispatch without a device."""
import os
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest

from ci_android_contracts import PROFILES, focused_build_directory, variant_package

ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github/workflows/buzin-relay-contract.yml"
SCRIPT = ROOT / "tools/ci_relay_contract.sh"
REQUIRED = {
    ("22", "compat", "true", "compat"),
    ("22", "compat", "true", "compat-deat"),
    ("25", "standard", "false", "normal"),
    ("28", "graphics_legacy", "false", "normal"),
    ("29", "graphics_receiver_recovery", "false", "deat"),
    ("29", "legacy_player_recovery", "false", "normal"),
    ("30", "touch", "false", "normal"),
    ("31", "graphics", "false", "normal"),
    ("32", "graphics", "false", "normal"),
    ("32", "graphics", "false", "deat"),
    ("35", "media_recovery", "false", "normal"),
    ("37", "latest", "false", "normal"),
    ("37", "latest", "false", "deat"),
}


def workflow_platforms():
    # Read the deliberately simple matrix include block without introducing a
    # PyYAML dependency to the standard-library-only local automation suite.
    matrix = WORKFLOW.read_text().split("      matrix:\n", 1)[1].split("    env:\n", 1)[0]
    return re.findall(r"^          - api: (\d+)\n"
                      r"            profile: (\w+)\n"
                      r"            legacy: (true|false)\n"
                      r"            variant: ([\w-]+)$", matrix, re.M)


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
    'shell pm list instrumentation') printf 'instrumentation:%s.test/androidx.test.runner.AndroidJUnitRunner (target=%s)\r\n' "$OBSERVED_PACKAGE" "$OBSERVED_PACKAGE" ;;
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
        for build_dir in ("build", "build-legacy-coverage", "build-nodownload", "build-legacy-nodownload-coverage"):
            for apk in ("outputs/apk/debug/app-debug.apk",
                        "outputs/apk/androidTest/debug/app-debug-androidTest.apk"):
                path = self.root / "app" / build_dir / apk
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(f"fixture:{build_dir}:{apk}".encode())

    def executable(self, name, contents):
        path = self.bin / name
        path.write_text(contents)
        path.chmod(0o755)

    def run_platform(self, api, profile, legacy, variant, *args, observed=None, observed_package=None):
        self.trace.unlink(missing_ok=True)
        env = dict(os.environ, PATH=str(self.bin) + os.pathsep + os.environ["PATH"],
                   TRACE=str(self.trace), CONTRACT_API=api,
                   CONTRACT_PROFILE=profile, CONTRACT_LEGACY=legacy,
                   CONTRACT_VARIANT=variant, OBSERVED_API=observed if observed is not None else api,
                   OBSERVED_PACKAGE=observed_package or ("com.buzincast.tv.deat" if variant in ("deat", "compat-deat") else "com.buzincast.tv"))
        result = subprocess.run(["bash", str(SCRIPT), *args], cwd=self.root,
                                env=env, capture_output=True, text=True, timeout=10)
        return result, self.trace.read_text() if self.trace.exists() else ""

    def test_every_required_workflow_row_is_unique_supported_and_preflight_is_host_only(self):
        rows = workflow_platforms()
        self.assertEqual(REQUIRED, set(rows))
        self.assertEqual(len(REQUIRED), len(rows))
        self.assertEqual(set(PROFILES), {profile for _, profile, _, _ in rows})
        self.assertEqual({"normal", "deat", "compat", "compat-deat"}, {variant for _, _, _, variant in rows})
        for api, profile, legacy, variant in rows:
            with self.subTest(api=api, profile=profile, variant=variant):
                result, trace = self.run_platform(api, profile, legacy, variant, "--validate-platform")
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertIn(f"{api}/{profile}/{legacy}/{variant}", result.stdout)
                self.assertEqual("", trace)
                self.assertFalse((self.root / "build").exists())
        workflow = WORKFLOW.read_text()
        self.assertLess(workflow.index("--initialize-report"),
                        workflow.index("bash tools/ci_relay_contract.sh --validate-platform"))
        self.assertLess(workflow.index("bash tools/ci_relay_contract.sh --validate-platform"),
                        workflow.index("--compile-apks"))
        self.assertIn('name: android-contracts-${{ matrix.variant }}-api-${{ matrix.api }}', workflow)
        self.assertIn('--variant "$CONTRACT_VARIANT" --initialize-report', workflow)
        self.assertIn('--variant "$CONTRACT_VARIANT" --compile-apks', workflow)
        self.assertIn('measure --output build/android-contracts --variant "$CONTRACT_VARIANT"', workflow)
        self.assertRegex(workflow, r"Publish the focused method ledger[^\n]*\n        if: always\(\)")
        self.assertIn('cat build/android-contracts/summary.md >> "$GITHUB_STEP_SUMMARY"', workflow)

    def test_every_workflow_row_dispatches_the_intended_profile_and_apks(self):
        rows = workflow_platforms()
        for api, profile, legacy, variant in rows:
            with self.subTest(api=api, profile=profile, variant=variant):
                result, trace = self.run_platform(api, profile, legacy, variant)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertIn(f"python3 tools/ci_android_contracts.py --serial emulator-5554 "
                              f"--output build/android-contracts --profile {profile} --variant {variant}\n", trace)
                build = focused_build_directory(Path(), variant).name
                flags = "-r" if api == "22" else "-r -g"
                self.assertIn(f"adb -s emulator-5554 install {flags} app/{build}/outputs/apk/debug/app-debug.apk\n", trace)
                self.assertIn(f"adb -s emulator-5554 install {flags} app/{build}/outputs/apk/androidTest/debug/app-debug-androidTest.apk\n", trace)
                self.assertEqual(api == "22", "adb -s emulator-5554 root\n" in trace)
                self.assertEqual(profile == "compat", "python3 tools/ci_contract_report.py record" in trace)
                if profile == "compat":
                    self.assertIn(f"record --output build/android-contracts --variant {variant}", trace)
                self.assertEqual(f"api={api}\nprofile={profile}\nlegacy={legacy}\nvariant={variant}\n",
                                 (self.root / "build/android-contracts/platform.txt").read_text())
                package = variant_package(variant)
                self.assertIn(f"instrumentation:{package}.test/androidx.test.runner.AndroidJUnitRunner (target={package})",
                              (self.root / "build/android-contracts/installed-instrumentation.txt").read_text())
                hashes = (self.root / "build/android-contracts/apk-sha256.txt").read_text()
                self.assertEqual(2, len(hashes.splitlines()))
                self.assertIn(f"app/{build}/outputs/apk/debug/app-debug.apk", hashes)

    def test_rejects_wrong_profile_legacy_build_or_observed_sdk(self):
        for api, profile, legacy, variant in (
            ("28", "graphics", "false", "normal"), ("30", "standard", "false", "normal"),
            ("22", "compat", "false", "compat"), ("25", "standard", "true", "normal"),
            ("36", "latest", "false", "normal"), ("37", "unknown", "false", "normal"),
            ("32", "graphics", "false", "compat-deat"), ("22", "compat", "true", "deat"),
            ("32", "graphics", "false", "unknown"),
        ):
            with self.subTest(api=api, profile=profile, legacy=legacy):
                for args in ((), ("--validate-platform",)):
                    result, trace = self.run_platform(api, profile, legacy, variant, *args)
                    self.assertNotEqual(0, result.returncode)
                    self.assertIn("Unsupported focused contract platform", result.stderr)
                    self.assertEqual("", trace)
        result, trace = self.run_platform("28", "graphics_legacy", "false", "normal", observed="30")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("shell getprop ro.build.version.sdk", trace)
        self.assertNotIn(" install ", trace)
        self.assertNotIn("python3 ", trace)
        result, trace = self.run_platform("30", "touch", "false", "normal", "--invalid")
        self.assertEqual(2, result.returncode)
        self.assertEqual("", trace)

    def test_wrong_installed_regional_instrumentation_stops_before_runtime(self):
        for api, profile, legacy, variant in (("32", "graphics", "false", "deat"),
                                               ("22", "compat", "true", "compat-deat")):
            with self.subTest(variant=variant):
                result, trace = self.run_platform(api, profile, legacy, variant, observed_package="com.buzincast.tv")
                self.assertNotEqual(0, result.returncode)
                self.assertIn("shell pm list instrumentation", trace)
                self.assertNotIn("python3 tools/ci_android_contracts.py", trace)


if __name__ == "__main__":
    unittest.main()
