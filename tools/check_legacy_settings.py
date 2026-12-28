"""Expected external settings contract for the isolated API17/API22 preview."""
import re

# Review changes against the published frontend's Prefs, independently of the
# generated APK. Only these public preferences may appear in LIST_SETTINGS.
DEFAULTS = {
    "server_name": "Buzin Cast", "server_port": 7000, "auto_start": True,
    "dlna_enabled": False, "fcast_enabled": False, "castv2_enabled": False,
    "boot_auto_start": False, "run_in_background": True, "h265": "off",
    "enforce_sdr": True, "allow-frame-drop": True, "priority": True,
    "low_latency": False, "operating_rate": "auto", "scheduled_output_buffer_release": False,
    "audio_auto_buffer": True, "audio_cushion_ms": 40, "audio_adaptive_step": 3,
    "oboe_buffer_frames": 0, "alac_enabled": False, "force_sw_alac": True,
    "force_sw_aac": False, "aac_enabled": True, "sync_client_volume": True,
    "resolution": "1920x1080", "max_fps": 30, "experience_profile": "Padrão",
    "overscanned": False, "tv_margin": 2, "require_pin": False,
    "approve_connections": False, "network_recovery": True, "allow_new_conn": True,
    "audio_latency_ms": -1, "debug_enabled": False, "developer_options": False,
    "benchmark_log": False, "idle_preview": False, "auto_fullscreen": True,
    "keep_screen_on": True, "advertise_video": True, "advertise_mirroring": True,
    "advertise_audio": True, "launch_on_connect": True, "usb_only": False,
}
CHANGES = {"server_name": "BuzinExternal", "max_fps": 24, "tv_margin": 7, "sync_client_volume": False}
INVALID = {"server_port": "65536", "max_fps": "0", "tv_margin": "11",
           "h265": "enabled", "usb_only": "TRUE", "fallback_mac_address": "invalid"}


def validate_listing(listing, changes):
    if not isinstance(listing, dict) or set(listing) != set(DEFAULTS):
        raise ValueError("Unexpected or missing public settings")
    for key, default in DEFAULTS.items():
        row = listing[key]
        if not isinstance(row, dict) or set(row) != {"value", "default"}:
            raise ValueError("Invalid preference entry for "+key)
        for field, expected in (("default", default), ("value", changes.get(key, default))):
            if type(row[field]) is not type(expected) or row[field] != expected:
                raise ValueError(f"Wrong {field} for {key}")


def validate_settings(item):
    for stage in ("initial", "rejected", "live", "reopened"):
        validate_list = item.get(stage)
        validate_listing(validate_list, {} if stage in ("initial", "rejected") else CHANGES)
    if item.get("invalid_keys_rejected") != sorted(INVALID):
        raise ValueError("Incomplete invalid-setting checks")
    if item.get("continuous_rtsp") != "pass" or item.get("live_ui") != "pass":
        raise ValueError("Missing active receiver or UI evidence")
    observations = item.get("observations")
    if not isinstance(observations, list) or len(observations) != 4:
        raise ValueError("Incomplete external settings observations")
    for observation, (name, fps) in zip(observations, (("Buzin Cast", 30), ("BuzinExternal", 30),
                                                      ("BuzinExternal", 24), ("BuzinExternal", 24))):
        if (not isinstance(observation, dict) or observation.get("name") != name or
                observation.get("port") != 7000 or type(observation.get("max_fps")) is not int or
                observation["max_fps"] != fps or observation.get("native_rtsp") != "pass" or
                observation.get("overscanned") is not False):
            raise ValueError("Incorrect live RTSP display or receiver name")
        for key in ("device_id_token", "public_key_token"):
            token = observation.get(key)
            if not isinstance(token, str) or not re.fullmatch("[a-f0-9]{64}", token) or token != observations[0].get(key):
                raise ValueError("AirPlay identity did not survive a receiver or process restart")
