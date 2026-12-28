"""Verify an official API22 APK -> signed legacy APK update on an isolated emulator.

Uses permission-protected settings receivers and observes the real RTSP
identity and non-default media settings on both sides of a replacement.
Never force a downgrade, clear application data, access private app files,
or operate on a preinstalled store package. No Appstore license test.
"""
import argparse
import hmac
import json
from pathlib import Path
import plistlib
import re
import secrets
import socket
import subprocess
import time
from zipfile import BadZipFile

from check_fireos_release import ROOT, load_plan, receiver_abis
from check_legacy_release import (
    LEGACY_EDITIONS, UPGRADE_PORT, candidate, previous_release, sha256,
    upgrade_settings, verify_upgrade_observations,
)
from check_legacy_wire_settings import display

PORT = UPGRADE_PORT
PACKAGES = ("com.buzincast.tv", "com.buzincast.tv.deat")
PREVIOUS_LAUNCHER = "io.github.jqssun.airplay.TvLauncher"
LEGACY_LAUNCHER = "io.buzincast.legacy.LegacyActivity"
SETTINGS_RECEIVER = "io.github.jqssun.airplay.SettingsReceiver"


def emulator_serial(serial):
    match = re.fullmatch(r"emulator-(\d{4})", serial)
    local = re.fullmatch(r"127\.0\.0\.1:(\d{4})", serial)
    port = int(match[1]) if match else int(local[1])-1 if local else 0
    return 5554 <= port <= 5682 and port % 2 == 0


def installed_package(adb, package, expected, abi):
    """Use PackageManager's installed identity, not the requested ADB flags."""
    output = adb("shell", "dumpsys", "package", package)
    def one(pattern, label):
        values = set(re.findall(pattern, output, re.M))
        if len(values) != 1:
            raise AssertionError("Missing or ambiguous installed "+label)
        return values.pop()
    info = {
        "versionCode": int(one(r"^\s*versionCode=(\d+)\b", "versionCode")),
        "uid": int(one(r"^\s*userId=(\d+)\b", "UID")),
        "firstInstallTime": one(r"^\s*firstInstallTime=([^\r\n]+)", "firstInstallTime").strip(),
        "abi": one(r"^\s*primaryCpuAbi=([^\s]+)", "native ABI"),
    }
    if info["versionCode"] != expected or info["abi"] != abi or info["uid"] <= 0 or not info["firstInstallTime"]:
        raise AssertionError("Installed version or native ABI differs: "+str(info))
    return info


def rtsp_info(port):
    """Read a bounded, real RTSP /info response from an ADB-forwarded socket."""
    with socket.create_connection(("127.0.0.1", port), timeout=3) as connection:
        connection.sendall(b"GET /info RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n")
        with connection.makefile("rb") as stream:
            status = stream.readline(1024)
            if not status:
                raise ConnectionError("Receiver connection closed without a response")
            if not status.startswith(b"RTSP/1.0 200 "):
                raise ValueError("Receiver did not return RTSP 200: "+repr(status))
            headers = {}
            for _ in range(64):
                line = stream.readline(1024)
                if line == b"\r\n":
                    break
                if not line or not line.endswith(b"\r\n") or b":" not in line:
                    raise ValueError("Invalid RTSP header")
                key, value = line.split(b":", 1)
                key = key.lower()
                if key in headers:
                    raise ValueError("Duplicate RTSP header")
                headers[key] = value.strip()
            else:
                raise ValueError("Too many RTSP headers")
            size = int(headers.get(b"content-length", b"0"))
            if headers.get(b"cseq") != b"1" or not 0 < size <= 65536:
                raise ValueError("Unexpected RTSP sequence or body size")
            data = stream.read(size)
            if len(data) != size:
                raise ValueError("Truncated receiver info")
            result = plistlib.loads(data)
            if not isinstance(result, dict) or not isinstance(result.get("name"), str):
                raise ValueError("Receiver info has no name")
            result["_display"] = display(data)
            return result


def wait_for_identity(port, name, timeout=60):
    deadline = time.monotonic()+timeout
    last = "no response"
    while time.monotonic() < deadline:
        try:
            info = rtsp_info(port)
            if info["name"] == name:
                return info
            last = "receiver name differs"
        except (OSError, ValueError, plistlib.InvalidFileException) as error:
            last = str(error)
        time.sleep(.25)
    raise AssertionError("Expected receiver identity did not become ready: "+last)


def wait_for_stopped(port, timeout=15):
    deadline = time.monotonic()+timeout
    while time.monotonic() < deadline:
        try:
            rtsp_info(port)
        except OSError:
            return
        time.sleep(.2)
    raise AssertionError("Previous receiver remained active after force-stop")


def receiver_snapshot(info, comparison_key, port=PORT):
    # Neither raw identifier goes into the report. A fresh, unrecorded key
    # permits comparison only within this run, not across emulator installs.
    device, pk = info.get("deviceID"), info.get("pk")
    if (not isinstance(device, str) or not re.fullmatch(r"(?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}", device)
            or device in ("00:00:00:00:00:00", "02:00:00:00:00:00")
            or not isinstance(pk, bytes) or len(pk) != 32 or not any(pk)):
        raise ValueError("Missing or invalid native AirPlay identity")
    screen = info["_display"]
    return {"name": info["name"], "port": port, "native_rtsp": "pass",
            "max_fps": screen["fps"], "overscanned": screen["overscanned"],
            "device_id_token": hmac.digest(comparison_key, device.upper().encode("ascii"), "sha256").hex(),
            "public_key_token": hmac.digest(comparison_key, pk, "sha256").hex()}


def parse_settings_response(response):
    """Read am's ordered broadcast reply without logging private settings."""
    matches = re.findall(r'(?m)^Broadcast completed: result=-1, data=([^\r\n]+)', response)
    if len(matches) != 1:
        raise ValueError("Missing successful LIST_SETTINGS result")
    data = matches[0].strip()
    # Android am normally wraps the JSON in quotes without escaping its
    # internal quotes. Also accept plain JSON and an escaped JSON string.
    if data.startswith('"{') and data.endswith('}"') and not data.startswith('"{\\"'):
        data = data[1:-1]
    try:
        result = json.loads(data)
        if isinstance(result, str):
            result = json.loads(result)
    except ValueError:
        raise ValueError("Malformed LIST_SETTINGS JSON") from None
    if (not isinstance(result, dict) or not result or
            any(not isinstance(item, dict) or "value" not in item or "default" not in item
                for item in result.values())):
        raise ValueError("Invalid LIST_SETTINGS snapshot")
    return result


def list_settings(adb, package):
    return parse_settings_response(adb("shell", "am", "broadcast", "-n", package+"/"+SETTINGS_RECEIVER,
                                       "-a", "io.github.jqssun.airplay.LIST_SETTINGS"))


def read_upgrade_settings(adb, package, name):
    listed = list_settings(adb, package)
    expected = upgrade_settings(name)
    for key, value in expected.items():
        actual = listed.get(key, {}).get("value")
        if type(actual) is not type(value) or actual != value:
            raise AssertionError("Unexpected persisted preference: "+key)
    return {key: listed[key]["value"] for key in expected}


def configure_previous(adb, package, name):
    for key, setting in dict(upgrade_settings(name), auto_start=True).items():
        value = str(setting).lower() if isinstance(setting, bool) else str(setting)
        response = adb("shell", "am", "broadcast", "-n", package+"/"+SETTINGS_RECEIVER,
                       "-a", "io.github.jqssun.airplay.SET_SETTING", "--es", "key", key,
                       "--es", "value", value)
        if not re.search(r"(?m)^Broadcast completed: result=-1(?:,|\s*$)", response):
            raise AssertionError(f"Published APK did not accept the supported setting {key}: {response.strip()}")


def launch(adb, package, launcher):
    response = adb("shell", "am", "start", "-W", "-a", "android.intent.action.MAIN",
                   "-n", package+"/"+launcher, timeout=90)
    if "Status: ok" not in response or "Error:" in response:
        raise AssertionError("Store APK launch failed: "+response.strip())


def run(args, report, adb):
    """Preflight all identities before making a change to the emulator."""
    if not emulator_serial(args.serial) or not 1 <= args.adb_server_port <= 65535:
        raise ValueError("Only a local isolated emulator is accepted")
    if (adb("shell","getprop","ro.kernel.qemu").strip() != "1" or
            adb("shell","getprop","ro.build.version.sdk").strip() != "22"):
        raise ValueError("The published API22 APK must be tested on an isolated API22 emulator")
    abis = adb("shell","getprop","ro.product.cpu.abilist").strip().split(",")
    if args.abi not in abis:
        raise ValueError("Emulator does not expose the selected native ABI")
    plan = load_plan(args.plan)
    target = candidate(args.edition, args.candidate_apk, plan, args.aapt, args.apksigner_jar)
    source_edition = "compat."+args.edition.split(".")[1]
    source = previous_release(source_edition, args.previous_apk, {args.edition: target},
                              args.aapt, args.apksigner_jar)
    if (args.abi not in receiver_abis(args.previous_apk, "compat") or
            args.abi not in target["nativeReceiverAbis"]):
        raise ValueError("The two APKs do not share the requested native receiver ABI")
    package = target["package"]
    installed = set(adb("shell","pm","list","packages").splitlines())
    if any("package:"+name in installed for name in PACKAGES):
        raise ValueError("A Buzin Cast store package is already installed; use a clean emulator")
    report.update(edition=args.edition, previous_edition=source_edition, package=package,
                  device_sdk=22, device_abi=adb("shell","getprop","ro.product.cpu.abi").strip(),
                  installed_abi=args.abi, previous_apk_sha256=source["sha256"],
                  candidate_apk_sha256=target["sha256"], certificate_sha256=target["certificate_sha256"])
    owned, forward = False, None
    install_attempted = False
    try:
        if sha256(args.previous_apk) != source["sha256"]:
            raise ValueError("Previous APK changed after signature verification")
        install_attempted = True
        result = adb("install","--abi",args.abi,str(args.previous_apk.resolve()),timeout=180)
        if not re.search(r"(?m)^Success\s*$", result):
            raise AssertionError("Published APK install failed: "+result.strip())
        owned = True
        before = installed_package(adb, package, source["versionCode"], args.abi)
        report["previous_install"] = before
        adb("shell","input","keyevent","82")
        launch(adb,package,PREVIOUS_LAUNCHER)
        name = "BuzinUpgrade-"+secrets.token_hex(6)
        configure_previous(adb,package,name)
        adb("shell","am","force-stop",package)
        launch(adb,package,PREVIOUS_LAUNCHER)
        forward = int(adb("forward","tcp:0","tcp:"+str(PORT)).strip())
        if not 0 < forward < 65536:
            forward = None
            raise AssertionError("ADB did not allocate a valid forward port")
        comparison_key = secrets.token_bytes(32)
        report["previous_rtsp"] = receiver_snapshot(wait_for_identity(forward,name), comparison_key)
        report["previous_settings"] = read_upgrade_settings(adb, package, name)
        adb("shell","am","force-stop",package)
        wait_for_stopped(forward)
        if sha256(args.candidate_apk) != target["sha256"]:
            raise ValueError("Legacy APK changed after signature verification")
        # Deliberately no -d, -k, pm clear or uninstall between installs.
        result = adb("install","-r","--abi",args.abi,str(args.candidate_apk.resolve()),timeout=180)
        if not re.search(r"(?m)^Success\s*$",result):
            raise AssertionError("In-place legacy update failed: "+result.strip())
        report["replacement_install"] = "pass"
        after = installed_package(adb,package,target["versionCode"],args.abi)
        report["legacy_install"] = after
        if after["uid"] != before["uid"] or after["firstInstallTime"] != before["firstInstallTime"]:
            raise AssertionError("The update did not retain the installed application identity")
        launch(adb,package,LEGACY_LAUNCHER)
        info = wait_for_identity(forward,name)
        report["legacy_rtsp"] = receiver_snapshot(info, comparison_key)
        if type(info.get("features")) is not int:
            raise ValueError("Missing native AirPlay feature flags")
        report["legacy_features"] = info["features"]
        report["legacy_settings"] = read_upgrade_settings(adb, package, name)
        report["preferences_preserved"] = verify_upgrade_observations(report)
        report["status"] = "pass"
    finally:
        cleanup = []
        if forward is not None:
            try:adb("forward","--remove","tcp:"+str(forward))
            except (OSError,subprocess.SubprocessError) as error:cleanup.append("forward: "+str(error))
        if owned:
            try:
                result = adb("uninstall",package)
                if not re.search(r"(?m)^Success\s*$",result):
                    raise AssertionError(result.strip())
                report["cleanup"] = "uninstalled"
            except (OSError,subprocess.SubprocessError,AssertionError) as error:cleanup.append("uninstall: "+str(error))
        elif install_attempted:
            # A failed or timed-out initial install may have completed. Never
            # blindly uninstall an app when ownership has not been established.
            report["cleanup"] = "initial install failed; check emulator"
        if cleanup:
            report["cleanup_errors"] = cleanup
            report["status"] = "failed"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--edition",choices=LEGACY_EDITIONS,required=True)
    parser.add_argument("--previous-apk",type=Path,required=True)
    parser.add_argument("--candidate-apk",type=Path,required=True)
    parser.add_argument("--plan",type=Path,default=ROOT/"gradle/fireos-release.properties")
    parser.add_argument("--aapt",required=True)
    parser.add_argument("--apksigner-jar",type=Path,required=True)
    parser.add_argument("--adb",required=True)
    parser.add_argument("--adb-server-port",type=int,default=5037)
    parser.add_argument("--serial",required=True)
    parser.add_argument("--abi",choices=("armeabi-v7a","x86"),default="armeabi-v7a")
    parser.add_argument("--output",type=Path,required=True,help="Report directory")
    args=parser.parse_args()
    args.output.mkdir(parents=True,exist_ok=True)
    report={"status":"failed","scope":"Signed API22 emulator replacement; no physical device or Appstore license test"}
    def adb(*command,timeout=60):
        return subprocess.check_output([args.adb,"-P",str(args.adb_server_port),"-s",args.serial,*command],
                                       stderr=subprocess.STDOUT,timeout=timeout).decode("utf-8","replace")
    try:
        run(args,report,adb)
    except (ValueError,KeyError,TypeError,OSError,BadZipFile,subprocess.SubprocessError,AssertionError) as error:
        report.update(status="failed",error=str(error))
    result=json.dumps(report,indent=2)+"\n"
    (args.output/"report.json").write_text(result,encoding="utf-8")
    print(result,end="")
    return 0 if report["status"]=="pass" else 1


if __name__=="__main__":
    raise SystemExit(main())
