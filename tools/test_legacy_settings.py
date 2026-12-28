"""Real, permission-protected settings round trip for a fresh, isolated preview."""
import plistlib
import re
import secrets
import socket
import time

from check_legacy_settings import CHANGES, INVALID, validate_listing, validate_settings
from test_legacy_upgrade import (LEGACY_LAUNCHER, SETTINGS_RECEIVER, list_settings, receiver_snapshot,
                                 rtsp_info, wait_for_stopped)


def write_setting(adb, package, key, value, valid=True):
    text = str(value).lower() if isinstance(value, bool) else str(value)
    result = adb("shell", "am", "broadcast", "-n", package+"/"+SETTINGS_RECEIVER, "-a",
                 "io.github.jqssun.airplay.SET_SETTING", "--es", "key", key, "--es", "value", text)
    codes = re.findall(r"(?m)^Broadcast completed: result=(-?\d+)(?:,|\s*$)", result)
    if codes != (["-1"] if valid else ["0"]):
        raise AssertionError("Unexpected settings result for "+key)
    if not valid and ("unknown key: " if key=="fallback_mac_address" else "invalid value for ")+key not in result:
        raise AssertionError("Missing explicit rejection for "+key)


def options(sock, seq):
    sock.sendall(f"OPTIONS * RTSP/1.0\r\nCSeq: {seq}\r\nContent-Length: 0\r\n\r\n".encode("ascii"))
    data = b""
    while not data.endswith(b"\r\n\r\n") and len(data) < 16384:
        chunk = sock.recv(4096)
        if not chunk:
            raise AssertionError("Live settings change closed the active receiver")
        data += chunk
    if (not data.startswith(b"RTSP/1.0 200 ") or not data.endswith(b"\r\n\r\n")
            or re.findall(rb"(?im)^CSeq: *(\d+)\r$", data) != [str(seq).encode()]):
        raise AssertionError("Missing continuous OPTIONS response")


def wait_for_native(local, comparison, name, fps, timeout=60):
    """Retry during startup without copying identifiers or exception payloads into CI."""
    deadline = time.monotonic()+timeout
    reason = "no response"
    while time.monotonic() < deadline:
        try:
            info = rtsp_info(local)
        except (ValueError, plistlib.InvalidFileException):
            reason = "invalid RTSP /info response or display"
        except OSError:
            reason = "RTSP connection unavailable"
        else:
            try:
                item = receiver_snapshot(info, comparison, port=7000)
            except ValueError:
                reason = "invalid AirPlay device ID or public key"
            else:
                if item["name"] != name:
                    reason = "server_name differs"
                elif item["max_fps"] != fps:
                    reason = "max_fps differs"
                else:
                    return item
        time.sleep(.25)
    raise AssertionError("Settings not reflected by native receiver: "+reason)


def exercise(adb, package, local, expect, ready):
    evidence = {}
    def observe(stage, changes):
        values = list_settings(adb, package)
        # Validate the exact allowlist before retaining any result.
        validate_listing(values, changes)
        evidence[stage] = values

    comparison = secrets.token_bytes(32)
    observations = []
    def native(name, fps):
        observations.append(wait_for_native(local, comparison, name, fps))

    observe("initial", {})
    native("Buzin Cast", 30)
    for key, value in INVALID.items():
        write_setting(adb, package, key, value, valid=False)
    observe("rejected", {})
    evidence["invalid_keys_rejected"] = sorted(INVALID)
    name = CHANGES["server_name"]
    write_setting(adb, package, "server_name", name)
    native(name, 30)
    expect(ready, name)
    evidence["live_ui"] = "pass"
    write_setting(adb, package, "max_fps", 24)
    native(name, 24)
    with socket.create_connection(("127.0.0.1", local), timeout=5) as sock:
        options(sock, 1)
        for key in ("tv_margin", "sync_client_volume", "max_fps"):
            write_setting(adb, package, key, CHANGES[key])
        observe("live", CHANGES)
        time.sleep(.7)
        options(sock, 2)
    evidence["continuous_rtsp"] = "pass"
    adb("shell", "am", "force-stop", package)
    wait_for_stopped(local)
    adb("shell", "am", "start", "-n", package+"/"+LEGACY_LAUNCHER, "--es", "buzin_test_locale", "en")
    expect(ready, name)
    observe("reopened", CHANGES)
    native(name, 24)
    evidence["observations"] = observations
    validate_settings(evidence)
    return evidence
