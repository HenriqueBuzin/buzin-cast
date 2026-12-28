"""Exercise the external settings harness without claiming emulator evidence."""
import json
import plistlib
import socket
import unittest
from unittest.mock import patch
from check_legacy_settings import CHANGES, DEFAULTS, INVALID
from test_legacy_settings import exercise, options, wait_for_native, write_setting


class SettingsHarnessTest(unittest.TestCase):
    def test_live_and_reopened_snapshots_are_read_independently(self):
        prefs = dict(DEFAULTS)
        stages = []
        writes = []
        def adb(*args):
            if args[2] in ("force-stop", "start"):
                stages.append(args[2])
                return ""
            if args[-1].endswith("LIST_SETTINGS"):
                listing = {key: {"value": value, "default": DEFAULTS[key]} for key, value in prefs.items()}
                return 'Broadcast completed: result=-1, data="'+json.dumps(listing)+'"\r\n'
            key, raw = args[-4], args[-1]
            writes.append(key)
            if INVALID.get(key) == raw:
                reason = "unknown key: " if key not in DEFAULTS else "invalid value for "
                return f'Broadcast completed: result=0, data="{reason}{key}"\n'
            prefs[key] = raw if key == "server_name" else json.loads(raw)
            return "Broadcast completed: result=-1\r\n"
        def info(_):
            return dict(deviceID="A0:BB:CC:DD:EE:FF", pk=bytes(range(32)), name=prefs["server_name"],
                        _display=dict(overscanned=False, fps=prefs["max_fps"]))
        seen = []
        with patch("test_legacy_settings.rtsp_info", side_effect=info), \
             patch("test_legacy_settings.wait_for_stopped") as stopped, \
             patch("test_legacy_settings.socket.create_connection"), \
             patch("test_legacy_settings.options") as requests, patch("test_legacy_settings.time.sleep"):
            result = exercise(adb, "example", 1234, lambda *labels: seen.append(labels), "Ready")
        stopped.assert_called_once_with(1234)
        self.assertEqual(["force-stop", "start"], stages)
        self.assertEqual([("Ready", "BuzinExternal")]*2, seen)
        self.assertEqual(2, requests.call_count)
        self.assertIs(requests.call_args_list[0].args[0], requests.call_args_list[1].args[0])
        self.assertEqual(2, writes.count("max_fps")-1)  # Two valid writes, including the identical value.
        self.assertEqual(dict(DEFAULTS, **CHANGES), prefs)
        self.assertNotIn("A0:BB", json.dumps(result))
        self.assertEqual(45, len(result["initial"]))

    def test_native_timeout_names_the_failed_check_without_raw_values(self):
        valid = dict(deviceID="A0:BB:CC:DD:EE:FF", pk=bytes(range(32)), name="Ready",
                     _display=dict(overscanned=False, fps=30))
        for response, cause in (
            (ConnectionError("private"), "connection unavailable"),
            (ValueError("private"), "invalid RTSP"),
            (plistlib.InvalidFileException("private"), "invalid RTSP"),
            (dict(valid, pk=b"private"), "invalid AirPlay"),
            (dict(valid, name="private"), "server_name differs"),
            (valid, "max_fps differs"),
        ):
            with self.subTest(cause=cause), patch("test_legacy_settings.rtsp_info", side_effect=[response]), \
                 patch("test_legacy_settings.time.monotonic", side_effect=[0, 0, 61]), \
                 patch("test_legacy_settings.time.sleep"), self.assertRaisesRegex(AssertionError, cause) as caught:
                wait_for_native(1234, b"key", "Ready", 24)
            self.assertNotIn("private", str(caught.exception))
            self.assertNotIn(valid["deviceID"], str(caught.exception))

    def test_rejected_setting_must_have_explicit_reason(self):
        for response in ("Broadcast completed: result=0", "Broadcast completed: result=-1", "No receivers"):
            with self.assertRaises(AssertionError):
                write_setting(lambda *args:response, "example", "max_fps", "0", valid=False)

    def test_stale_or_closed_rtsp_socket_is_not_continuity(self):
        for response in (b"", b"RTSP/1.0 200 OK\r\nCSeq: 1\r\n\r\n"):
            client, server = socket.socketpair()
            with client, server:
                server.sendall(response)
                server.shutdown(socket.SHUT_WR)
                with self.assertRaises(AssertionError):
                    options(client, 2)
