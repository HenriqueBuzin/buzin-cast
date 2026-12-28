"""Bind both emulator API matrices to the exact API17 preview APK and test APK.

This is a development gate. It does not accept signed store candidates, prove
physical Fire TV behavior, or imply that every supported transport was tested.
"""
import argparse
import hashlib
import json
from pathlib import Path
from check_legacy_settings import validate_settings
import re
import xml.etree.ElementTree as ET
from check_about_brand import read_png, verify_about_logo
from check_legacy_wire_settings import evidence as wire_evidence, hevc_setting_states, native_hevc_evidence

PACKAGES = ("com.buzincast.tv.legacy.preview", "com.buzincast.tv.deat.legacy.preview")
UI_SCENARIOS = ("about", "tools", "appearance", "settings")
APPEARANCES = ("light", "dark", "system")
APPEARANCE_CONFIGURATION_PROOF = "manual_and_auto_focus_modal_deferred_night_mode_same_receiver"
INSTRUMENTATION = {
    "orientation": "orientation=rtsp_display_modes_live_orientation_same_native_receiver_and_surface",
    "advertisement": "advertisement=wire_dnssd_and_native_info_advertisement_restart_and_sender_settings",
    "media_settings": "media_settings=manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration_connected_idle_preview_real_stream_diagnostics_live_hardware_output_buffer_aligned_frame_pacing_effective_software_audio_api_gated_decoder_hints_focus_safe_calibration_local_hevc",
    "discovery": "discovery=usb_no_fallback_wire_listener_retirement_and_launch_policy",
    "controls": "controls=native_rtsp_mdns_http_touch_media_keys_and_sender_replacement",
    "metadata": "metadata=synthetic_native_worker_packets_artwork_progress_pause_ui_and_sender_cleanup",
    "dlna": "dlna=shared_soap_playback_photos_and_lifecycle",
    "fcast": "fcast=shared_transport_dns_txt_tcp_http_controls_and_lifecycle",
    "url_service": "url_service=native_handoff_http_controls_error_recovery_and_cleanup",
    "native_url": "native_url=native_http_play_info_rate_seek_stop_and_lifecycle",
    "hevc_transport": "hevc_scenario=authenticated_relay_codec_switch_avc_recovery_mkv_local_playback",
}


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def in_range(value, minimum, maximum):
    # Comparisons also reject NaN and infinities. bool is not a measurement.
    return type(value) in (float, int) and minimum <= value <= maximum


def check_url_output(scenario, item, folder):
    path = folder / "instrumentation.txt"
    if item.get("url_instrumentation_sha256") != digest(path):
        raise ValueError("URL instrumentation digest mismatch")
    evidence = {
        "url_service": {
            "native_output": "same_receiver_rtsp_surface_gate_and_native_audio_takeover",
            "post_url_audio": "native_decode_focus_after_url_shutdown_in_same_process",
            "subtitles": "content_import_srt_vtt_pause_caption_disable_and_bounds",
            "url_selector": "paused_selection_focus_back_and_close",
            "url_initial": "hidden_paused_and_media_pause_reveal",
        },
        "native_url": {
            "native_fcup": "reverse_upgrade_playlists_local_hls_playback_and_controls",
            "native_url_audio": "active_track_parked_during_url_restored_on_stop",
            "video_controls": "loading_audio_focus_remote_keys_taps_drag_timeout_and_wire_position",
            "video_scale": "centered_fit_stretch_crop_original_pinch_reset_and_timeout",
        },
    }[scenario]
    evidence[scenario] = INSTRUMENTATION[scenario].split("=", 1)[1]
    evidence["status"] = "pass"
    lines = path.read_text(encoding="utf-8").splitlines()
    if [line for line in lines if line.startswith("INSTRUMENTATION_CODE:")] != ["INSTRUMENTATION_CODE: -1"]:
        raise ValueError("URL instrumentation did not finish successfully")
    for key, expected in evidence.items():
        prefix = "INSTRUMENTATION_RESULT: " + key + "="
        if [line[len(prefix):] for line in lines if line.startswith(prefix)] != [expected]:
            raise ValueError("Missing, duplicate or incorrect URL evidence for " + key)


def check_metadata(item, folder):
    if item.get("track_progress") != "native_position_pause_resume_and_sender_reset":
        raise ValueError("Missing native track progress, pause, resume or sender reset evidence")
    if item.get("track_placeholders") != "cover_before_tags_unknown_duration_and_hour_clock":
        raise ValueError("Missing cover-only audio and duration evidence")
    path = folder / "metadata-ui.png"
    if not item.get("ui_render", "").startswith(path.name + ";"):
        raise ValueError("Missing metadata screen capture reference")
    # capture_native_view verifies the image with Pillow on the emulator host.
    # Bind that exact PNG to this report, without trusting a path from the report.
    if digest(path) != item.get("ui_render_sha256"):
        raise ValueError("Metadata screen capture digest differs")
    with path.open("rb") as stream:
        header = stream.read(24)
        if (len(header) != 24 or not header.startswith(b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR")
                or not int.from_bytes(header[16:20], "big") or not int.from_bytes(header[20:24], "big")):
            raise ValueError("Invalid metadata PNG header")
        stream.seek(-12, 2)
        if stream.read() != b"\x00\x00\x00\x00IEND\xaeB\x60\x82":
            raise ValueError("Incomplete metadata PNG")


def appearance_labels():
    values = Path(__file__).resolve().parents[1] / "app/src/main/res/values"
    labels = {node.get("name"): "".join(node.itertext())
              for source in ("appearance_strings.xml", "strings.xml")
              for node in ET.parse(values / source).getroot().findall("string")}
    return {mode: labels["appearance_theme_" + mode] for mode in APPEARANCES}, labels["tab_settings"]


def check_appearance_files(folder, files, names):
    if not isinstance(files, dict) or set(files) != set(names):
        raise ValueError("Incomplete appearance artifact inventory")
    for name in names:
        if digest(folder / name) != files[name]:
            raise ValueError("Appearance artifact digest differs: " + name)


def check_appearance_observation(folder, prefix, mode, *, require_focus):
    labels, nav = appearance_labels()
    tree = ET.parse(folder / (prefix + "-settings.xml")).getroot()
    choice = [n for n in tree.iter("node") if n.get("text") == labels[mode] and n.get("selected") == "true"]
    navigation = [n for n in tree.iter("node") if n.get("text") == nav and n.get("selected") == "true"]
    if len(choice) != 1 or len(navigation) != 1 or require_focus and choice[0].get("focused") != "true":
        raise ValueError("Appearance selection/focus differs from settings capture: " + prefix)
    settings = ET.parse(folder / (prefix + "-preferences.xml")).getroot()
    persisted = [n.text for n in settings.findall("string") if n.get("name") == "appearance_theme"]
    if persisted != [mode]:
        raise ValueError("Appearance preference differs from observed persisted value: " + prefix)


def check_appearance(item, folder):
    result = item.get("appearance", {}).get("en", {})
    if not isinstance(result, dict) or (result.get("initial"), result.get("restored"), result.get("relaunch"), result.get("same_receiver_socket")) != ("dark", "dark", "pass", "pass"):
        raise ValueError("Missing default, restored, relaunch or continuous RTSP appearance evidence")
    transcript = folder / "en-appearance-options.rtsp"
    if digest(transcript) != result.get("rtsp_options_sha256"):
        raise ValueError("Appearance RTSP transcript digest differs")
    responses = transcript.read_bytes().split(b"\r\n\r\n")
    if responses[-1:] != [b""] or len(responses) != 11 or result.get("rtsp_options_count") != 10:
        raise ValueError("Appearance RTSP response matrix is incomplete")
    for index, response in enumerate(responses[:-1], 1):
        if not response.startswith(b"RTSP/1.0 200 OK\r\n") or re.findall(rb"(?im)^CSeq:[ \t]*(\d+)\r?$", response) != [str(index).encode()]:
            raise ValueError("Appearance RTSP response sequence differs")
    for mode in APPEARANCES:
        observation = result.get(mode, {})
        if not isinstance(observation, dict) or tuple(observation.get(k) for k in ("selected","persisted","focus","logo","same_receiver_socket")) != (mode, mode, "pass", "pass", "pass"):
            raise ValueError("Appearance runtime evidence missing: " + mode)
        prefix = "en-" + mode
        names = [prefix + ending for ending in ("-settings.xml", "-preferences.xml", "-home.png", "-about.png", "-about.xml")]
        check_appearance_files(folder, observation.get("files"), names)
        check_appearance_observation(folder, prefix, mode, require_focus=True)
        # Verify that Home is an intact PNG and independently compare the
        # actual About pixels/accessible registered lockup to the official art.
        read_png(folder / (prefix + "-home.png"))
        verify_about_logo(folder / (prefix + "-about.png"), ET.parse(folder / (prefix + "-about.xml")).getroot(),
                          expected_light=None if mode == "system" else mode == "light")
    for key, prefix, mode, focus in (("relaunch_files", "en-system-relaunch", "system", False),
                                      ("restored_files", "en-restored", "dark", True)):
        names = [prefix + ending for ending in ("-settings.xml", "-preferences.xml")]
        check_appearance_files(folder, result.get(key), names)
        check_appearance_observation(folder, prefix, mode, require_focus=focus)


def check_download(item, folder):
    if any(item.get(key) != "pass" for key in (
        "download_conversion_cancel_restart", "download_native_pcm_filter_and_bounds",
        "download_aac_priming_presentation"
    )):
        raise ValueError("Missing conversion, PCM or AAC instrumentation evidence")
    artifacts = item.get("download_artifacts", [])
    if not isinstance(artifacts, list) or len(artifacts) != 15:
        raise ValueError("Incomplete download artifact matrix")
    for index, artifact in enumerate(artifacts):
        filename = f"synthetic-download-{index}.mp4"
        if (not isinstance(artifact, dict) or artifact.get("file") != filename
            or artifact.get("independent_decode") != "pass"
            or not in_range(artifact.get("video_packets"), 100, 1000000)
            or not in_range(artifact.get("aac_packets"), 300, 1000000)):
            raise ValueError(f"Independent packet check missing: {filename}")
        if digest(folder / filename) != artifact.get("sha256"):
            raise ValueError(f"Download artifact digest differs: {filename}")
        if index in (4, 5, 13) and artifact.get("decoded_frame_hashes") != "120 identical to the source":
            raise ValueError(f"B-frame evidence missing: {filename}")
        if index >= 6 and not in_range(artifact.get("converted_video_mean_absolute_error"), 0, 10):
            raise ValueError(f"Converted pixel evidence missing: {filename}")
        if index >= 6 and index != 8:
            timing = artifact.get("aac_presentation", {})
            if (not isinstance(timing, dict) or not in_range(timing.get("onset_difference_ms"), -5, 5)
                or not in_range(timing.get("presented_duration_difference_frames"), -768 if index == 11 else -384, 768 if index == 11 else 384)
                or not in_range(timing.get("tail_rms_ratio"), .5, 2)):
                raise ValueError(f"AAC timing evidence missing or out of bounds: {filename}")
            if index == 11:
                silence, source_gap, extra = (timing.get(key) for key in ("period_boundary_silence_ms", "source_period_gap_ms", "extra_boundary_silence_ms"))
                if (not in_range(silence, 0, 300) or not in_range(source_gap, 0, 300)
                    or not in_range(extra, -300, 10) or abs(silence-source_gap-extra) > .001):
                    raise ValueError("AAC repeated-period silence evidence missing or out of bounds")
            if index == 12 and timing.get("timestamp_gap") != "half-second silent gap retained between tones":
                raise ValueError("AAC timestamp gap evidence missing")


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
    reports = [(api, scenario) for api in (17, 22) for scenario in UI_SCENARIOS]
    reports.extend((api, scenario) for api in (17, 22) for scenario in scenarios)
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
            if scenario in UI_SCENARIOS:
                if (item.get("scenario"), item.get("apk_identity"), item.get("native_rtsp")) != (scenario, "pass", "pass"):
                    raise ValueError("Missing UI, preview identity or native RTSP evidence")
                if item.get("locales", {}).get("en") != "pass":
                    raise ValueError("Missing English UI smoke")
                if scenario == "settings":
                    validate_settings(item.get("settings", {}))
                if scenario == "tools" and item.get("recording_ui") != expected_ui:
                    raise ValueError("Recording UI differs from the selected edition")
                if scenario == "appearance":check_appearance(item, evidence / name)
            else:
                if (item.get("test_apk_sha256"), item.get("instrumentation_result")) != (test_hash, scenarios[scenario]):
                    raise ValueError("Wrong instrumentation APK or scenario")
                if scenario in ("advertisement","orientation"):
                    setting = item.get("hevc_setting")
                    if scenario == "advertisement":
                        if setting not in hevc_setting_states(api):
                            raise ValueError("Missing or incompatible H.265 setting state for SDK")
                        if setting in ("automatic", "manual_only"):
                            local = json.loads((evidence / f"api{api}" / "media_settings" / "report.json").read_text(encoding="utf-8"))
                            if local.get("hevc_preview") != "decoded_cropped_main":
                                raise ValueError("H.265 setting advertised without local decoder evidence")
                    if item.get("wire_settings") != wire_evidence(evidence / name, scenario, setting):
                        raise ValueError("Wire settings evidence missing or differs from captured response")
                if scenario == "orientation" and item.get("orientation_runtime") != "pass":
                    raise ValueError("Missing native orientation evidence")
                if scenario == "orientation":
                    prefix = "INSTRUMENTATION_RESULT: appearance_configuration="
                    raw = (evidence / name / "instrumentation.txt").read_text(encoding="utf-8")
                    values = [line[len(prefix):] for line in raw.splitlines() if line.startswith(prefix)]
                    if item.get("appearance_configuration") != APPEARANCE_CONFIGURATION_PROOF or values != [APPEARANCE_CONFIGURATION_PROOF]:
                        raise ValueError("Missing or invalid native appearance configuration/focus evidence")
                if scenario == "advertisement" and item.get("advertisement_runtime") != "pass":
                    raise ValueError("Missing wire advertisement evidence")
                if scenario == "controls" and item.get("sender_scan") != "touch_dpad_cancel_sender_replacement":
                    raise ValueError("Missing sender scan gesture and ownership evidence")
                if scenario == "controls" and item.get("volume_sliders") != "receiver_dpad_sender_feedback_touch_and_cancel":
                    raise ValueError("Missing receiver and sender volume slider evidence")
                if scenario == "fcast" and item.get("url_title") != "fcast_embedded_title_and_untitled_replacement":
                    raise ValueError("Missing URL title and untitled replacement evidence")
                if scenario == "fcast" and item.get("url_seek") != "paused_drag_dpad_clock_cancel_and_replacement":
                    raise ValueError("Missing paused URL seek and replacement evidence")
                if scenario == "fcast" and item.get("url_options") != "paused_speed_steps_presets_silence_and_replacement":
                    raise ValueError("Missing speed, silence and replacement evidence")
                if scenario == "fcast" and item.get("url_reveal") != "hidden_until_ok_after_each_fcast_play":
                    raise ValueError("Missing control visibility on FCast replacement")
                if scenario == "controls" and item.get("sender_volume_runtime") != "pass":
                    raise ValueError("Missing AirPlay sender volume evidence")
                if scenario in ("url_service", "native_url"):
                    check_url_output(scenario, item, evidence / name)
                if scenario == "metadata":
                    check_metadata(item, evidence / name)
                if scenario == "media_settings" and item.get("media_settings_runtime") != "pass":
                    raise ValueError("Missing native media settings evidence")
                if scenario == "media_settings":
                    valid=("unsupported_api",) if api<21 else ("decoded_cropped_main","no_decoder")
                    if item.get("hevc_preview") not in valid:
                        raise ValueError("Missing or inconsistent local HEVC decoder evidence")
                    if item.get("hevc_relay") != item.get("hevc_preview"):
                        raise ValueError("Missing or inconsistent HEVC relay output evidence")
                    native=item.get("hevc_native")
                    native_valid=("unsupported_api",) if api<21 else ("decoded_native_main","unsupported_mode")
                    if native not in native_valid or (native=="decoded_native_main" and item["hevc_preview"]!="decoded_cropped_main"):
                        raise ValueError("Missing or inconsistent native HEVC capability evidence")
                    if item.get("hevc_native_wire")!=native_hevc_evidence(evidence/name,native):
                        raise ValueError("Missing or inconsistent native HEVC wire evidence")
                if scenario == "discovery" and item.get("settings_permission") != "android.permission.DUMP":
                    raise ValueError("Public settings receiver lacks installed permission evidence")
                if scenario == "discovery" and item.get("wifi_optional") != "installed_manifest_and_absent_service":
                    raise ValueError("Missing optional Wi-Fi manifest and service evidence")
                if scenario == "discovery" and item.get("usb_no_fallback_wire_listener_retirement_and_launch_policy") != "pass":
                    raise ValueError("Missing USB discovery and launch policy evidence")
                if scenario == "dlna" and item.get("dlna_position_runtime") != "pass":
                    raise ValueError("Missing DLNA relative/absolute position evidence")
                if scenario == "dlna" and item.get("photo_safety_runtime") != "pass":
                    raise ValueError("Missing DLNA photo heap, redirect and cancellation evidence")
                if scenario == "hevc_transport":
                    capability=item.get("hevc_transport")
                    valid=("unsupported_api",) if api<21 else ("decoded_cropped_main","no_decoder")
                    local=json.loads((evidence / f"api{api}" / "media_settings" / "report.json").read_text(encoding="utf-8"))
                    if capability not in valid or capability!=local.get("hevc_preview") or item.get("hevc_avc_recovery")!="pass":
                        raise ValueError("Missing or inconsistent authenticated HEVC/AVC recovery evidence")
                    recording="restricted_disabled" if restricted else ("recorded_cropped_main" if capability=="decoded_cropped_main" else capability)
                    if item.get("hevc_recording")!=recording:
                        raise ValueError("Missing or inconsistent HEVC recording evidence")
                    if recording=="recorded_cropped_main":
                        offer=json.loads((evidence / f"api{api}" / "advertisement" / "report.json").read_text(encoding="utf-8"))
                        if offer.get("hevc_setting") not in hevc_setting_states(api):
                            raise ValueError("Missing or incompatible H.265 setting state for SDK during capture")
                        expected_path="native_session" if offer["hevc_setting"] in ("automatic","manual_only") else "synthetic_sink"
                    else:
                        expected_path=recording
                    if item.get("hevc_capture_path")!=expected_path:
                        raise ValueError("HEVC capture path differs from the native offer or edition")
                    path=evidence / name / "synthetic-hevc-recording.mkv"
                    if recording=="recorded_cropped_main":
                        expected={"video_codec":"hevc","width":322,"height":242,"video_packets":60,"audio_codec":"pcm_s16le","sample_rate":44100,"channels":2,"pcm_packets":60,"independent_decode":"pass","sha256":digest(path)}
                        if item.get("hevc_recording_check")!=expected:
                            raise ValueError("HEVC recording independent codec/packet/decode/digest evidence differs")
                    elif path.exists() or "hevc_recording_check" in item:
                        raise ValueError("Unavailable or restricted edition produced an HEVC recording")
                if scenario == "recording":
                    action = "restricted_disabled" if restricted else "armed_recording_stop_and_stale_action_retirement"
                    if item.get("recording_notification") != action:
                        raise ValueError("Recording notification action differs from selected edition")
                    if restricted:
                        if (evidence / name / "synthetic-recording.mkv").exists():
                            raise ValueError("Restricted edition produced a recording")
                    else:
                        if item.get("recording_audio_handoff") != "pass":
                            raise ValueError("Missing native audio handoff and restoration evidence")
                        result = item.get("independent_recording_check", {})
                        if not (in_range(result.get("video_packets"), 50, 1000000) and in_range(result.get("pcm_packets"), 1, 1000000)):
                            raise ValueError("Independent recording packet check missing")
                        if digest(evidence / name / "synthetic-recording.mkv") != item.get("recording_artifact_sha256"):
                            raise ValueError("Recording artifact digest differs")
                if scenario == "download":
                    if restricted:
                        if any((evidence / name).glob("synthetic-download-*.mp4")):
                            raise ValueError("Restricted edition produced a download")
                    else:
                        check_download(item, evidence / name)
            verified.append(name)
        except (OSError, ValueError, TypeError, AttributeError, AssertionError, ET.ParseError) as error:
            errors.append(f"{name}: {error}")
    return {"status": "failed" if errors else "pass", "package": package,
            "apk_sha256": apk_hash, "test_apk_sha256": test_hash,
            "verified": verified, "errors": errors,
            "scope": "debug preview; API17/22 x86 UI, RTSP, transport and export; not physical or signed release"}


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
