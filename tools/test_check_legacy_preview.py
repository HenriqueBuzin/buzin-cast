"""Exercise the preview evidence gate with synthetic reports (not device evidence)."""
import json
import plistlib
import struct
import zlib
import xml.etree.ElementTree as ET
from check_legacy_wire_settings import (evidence as wire_evidence, ORIENTATION_NAMES, LATENCY_NAMES,
    CODEC_CASES, PCM_FRAMES, PCM_FEATURE, MEDIA_FEATURES, AUDIO_FEATURE, codec_dns, dns_name, pcm_capture, native_hevc_evidence)
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile
import test_legacy_gestures

from check_legacy_settings import DEFAULTS, CHANGES, INVALID
from check_legacy_preview import APPEARANCES, APPEARANCE_CONFIGURATION_PROOF, UI_SCENARIOS, PACKAGES, INSTRUMENTATION, appearance_labels, check, digest
import test_check_about_brand as about_fixture

# 17 scenarios on both API17 and API22, including appearance and both URL paths.
REPORTS_PER_EDITION = 34


def url_log(scenario):
    markers = {
        "url_service": [
            "url_service=native_handoff_http_controls_error_recovery_and_cleanup",
            "native_output=same_receiver_rtsp_surface_gate_and_native_audio_takeover",
            "post_url_audio=native_decode_focus_after_url_shutdown_in_same_process",
            "subtitles=content_import_srt_vtt_pause_caption_disable_and_bounds",
            "url_selector=paused_selection_focus_back_and_close",
            "url_initial=hidden_paused_and_media_pause_reveal",
        ],
        "native_url": [
            "native_url=native_http_play_info_rate_seek_stop_and_lifecycle",
            "native_fcup=reverse_upgrade_playlists_local_hls_playback_and_controls",
            "native_url_audio=active_track_parked_during_url_restored_on_stop",
            "video_controls=loading_audio_focus_remote_keys_taps_drag_timeout_and_wire_position",
            "video_scale=centered_fit_stretch_crop_original_pinch_reset_and_timeout",
        ],
    }[scenario]
    return "".join(f"INSTRUMENTATION_RESULT: {entry}\r\n" for entry in markers+["status=pass"]) + "INSTRUMENTATION_CODE: -1\r\n"


def metadata_png():
    def chunk(tag, payload):
        return struct.pack(">I", len(payload)) + tag + payload + struct.pack(">I", zlib.crc32(tag + payload))
    # Tiny RGB fixture for the file binding tests, never actual device evidence.
    header = struct.pack(">IIBBBBB", 16, 9, 8, 2, 0, 0, 0)
    rows = (b"\x00" + b"\x7c\xf4\xcd"*16)*9
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) +
            chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def native_hevc_fixture(folder, state):
    for case in ("off","hidden","requested"):
        bits=(0 if case=="hidden" else 1<<7) | (1<<42 if case=="requested" and state=="decoded_native_main" else 0)
        mode=dict(width=336,height=256,widthPixels=336,heightPixels=256,maxFPS=30,refreshRate=1/30,overscanned=False)
        (folder/f"hevc-native-{case}.plist").write_bytes(plistlib.dumps({"features":bits,"displays":[mode]},fmt=plistlib.FMT_BINARY))
        (folder/f"hevc-native-{case}.txt").write_bytes(f"0x{bits&0xffffffff:X},0x{bits>>32:X}".encode())
    return native_hevc_evidence(folder,state)


def codec_packet(cn, features, force_raop=False, *, extra_raop=None):
    # A question plus compressed owner name in the TXT response; this is a
    # synthetic DNS message, never presented as emulator evidence.
    raop=bool(cn) or force_raop
    service=b"_raop" if raop else b"_airplay"
    name=b"".join(bytes([len(label)])+label for label in (service,b"_tcp",b"local"))+b"\x00"
    def txt(owner, bits, audio_codecs):
        flags=f"0x{bits&0xffffffff:X},0x{bits>>32:X}".encode("ascii")
        entries=([b"cn="+audio_codecs.encode("ascii"),b"ft="+flags,b"md=0,1,2",b"sr=44100",b"ss=16",b"ch=2"]
                 if audio_codecs is not None else [b"features="+flags])
        data=b"".join(bytes([len(entry)])+entry for entry in entries)
        return b"\x04test"+owner+struct.pack("!HHIH",16,0x8001,120,len(data))+data
    extra = b""
    if extra_raop is not None:
        extra = txt(b"\x05_raop\x04_tcp\x05local\x00", extra_raop, "0,2,3")
    return (struct.pack("!HHHHHH",0xB018,0x8400,1,1,0,int(bool(extra)))+name+struct.pack("!HH",12,1)+
        txt(b"\xc0\x0c", features, cn if raop else None)+extra)


def hevc_setting_fixture(folder, state):
    offered = {"automatic": ("auto", "on", "restored"), "manual_only": ("on", "restored")}.get(state, ())
    mode = dict(width=1280, height=720, widthPixels=1280, heightPixels=720, maxFPS=30, refreshRate=1/30, overscanned=False)
    for case in ("auto", "on", "hidden", "restored", "off"):
        flags = MEDIA_FEATURES | AUDIO_FEATURE | CODEC_CASES["aac"][1]
        if case == "hidden":
            flags ^= 1 << 7
        if case in offered:
            flags |= 1 << 42
        packet = codec_packet("", flags, extra_raop=flags if case == "on" else None)
        (folder / f"advertisement-hevc-{case}.dns").write_bytes(packet)
        (folder / f"advertisement-hevc-{case}.plist").write_bytes(
            plistlib.dumps({"features": flags, "displays": [mode]}, fmt=plistlib.FMT_BINARY))


def pcm_fixture():
    base=123456789012
    result=bytearray(b"BPCM1"+struct.pack(">q",base))
    for start in range(0,PCM_FRAMES,441):
        count=min(441,PCM_FRAMES-start)
        result.extend(struct.pack(">qI",base+start*1000000000//44100,count))
        for i in range(start,start+count):
            result.extend(struct.pack("<hh",((i*257+0x1234)&0xffff)-32768,((i*911+0xabcd)&0xffff)-32768))
    return bytes(result)


def settings_fixture():
    snapshot = {"invalid_keys_rejected": sorted(INVALID), "live_ui": "pass", "continuous_rtsp": "pass"}
    for stage in ("initial", "rejected", "live", "reopened"):
        edits = CHANGES if stage in ("live", "reopened") else {}
        snapshot[stage] = {key: {"value": edits.get(key, default), "default": default}
                           for key, default in DEFAULTS.items()}
    snapshot["observations"] = [
        dict(name=name, port=7000, max_fps=fps, native_rtsp="pass", overscanned=False,
             device_id_token="a"*64, public_key_token="b"*64)
        for name, fps in (("Buzin Cast", 30), ("BuzinExternal", 30), ("BuzinExternal", 24), ("BuzinExternal", 24))
    ]
    return snapshot


class PreviewGateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # Generate the small synthetic visual fixtures only once; the gate
        # still independently checks their pixels and hierarchy every time.
        about_fixture.AboutBrandTest.setUpClass()
        fixture=about_fixture.AboutBrandTest()
        cls.appearance_art={}
        with TemporaryDirectory() as directory:
            root=Path(directory)
            for mode in APPEARANCES:
                fixture.screenshot=root/"about.png"
                tree=fixture.render(light_surface=mode=="light")
                home=root/"home.png"
                rgb=(242,242,242) if mode=="light" else (26,26,26)
                about_fixture.png(home,160,90,3,bytes(rgb)*(160*90))
                cls.appearance_art[mode]=(home.read_bytes(),fixture.screenshot.read_bytes(),ET.tostring(tree,encoding="utf-8"))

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
            for scenario in UI_SCENARIOS:
                if scenario == "settings":
                    self.write(api, "settings", dict(base, device_sdk=api, scenario="settings", apk_identity="pass",
                                                     native_rtsp="pass", locales={"en": "pass"}, settings=settings_fixture()))
                    continue
                self.write(api, scenario, dict(base, device_sdk=api, scenario=scenario, apk_identity="pass",
                                               native_rtsp="pass", locales={"en": "pass"},
                                               recording_ui="disabled" if regional else "prepare_stop_pass"))
            self.write_appearance(api)
        for api in (17, 22):
            for scenario, result in scenarios.items():
                data = dict(base, device_sdk=api, instrumentation_result=result, test_apk_sha256=digest(self.test_apk))
                folder = self.path(api, scenario).parent
                folder.mkdir(parents=True, exist_ok=True)
                for previous in folder.glob("synthetic-*"):
                    previous.unlink()
                if scenario in ("orientation","advertisement"):
                    data[scenario+"_runtime"] = "pass"
                    def write_display(name, width, height, fps, overscan):
                        value=dict(width=width,height=height,widthPixels=width,heightPixels=height,maxFPS=fps,refreshRate=1/fps,overscanned=overscan)
                        (folder/name).write_bytes(plistlib.dumps({"displays":[value]},fmt=plistlib.FMT_BINARY))
                    if scenario=="orientation":
                        data["appearance_configuration"]=APPEARANCE_CONFIGURATION_PROOF
                        (folder/"instrumentation.txt").write_text("INSTRUMENTATION_RESULT: appearance_configuration="+APPEARANCE_CONFIGURATION_PROOF+"\n",encoding="utf-8")
                        for name in ORIENTATION_NAMES:
                            w,h=(404,720) if name in ("portrait","auto-portrait") else (1280,720)
                            write_display(f"orientation-{name}.plist",w,h,24,False)
                    else:
                        write_display("advertisement-default.plist",1280,720,30,False)
                        write_display("advertisement-overscan.plist",1280,720,30,True)
                        for name,samples in zip(LATENCY_NAMES,(11025,0,22050,11025)):
                            (folder/f"advertisement-{name}.rtsp").write_bytes(f"RTSP/1.0 200 OK\r\nAudio-Latency: {samples}\r\n\r\n".encode())
                        for name,(cn,bits) in CODEC_CASES.items():
                            flags=MEDIA_FEATURES|(AUDIO_FEATURE if cn else 0)|bits
                            (folder/f"advertisement-codecs-{name}.dns").write_bytes(codec_packet(cn,flags))
                            (folder/f"advertisement-codecs-{name}.plist").write_bytes(plistlib.dumps({"features":flags},fmt=plistlib.FMT_BINARY))
                        (folder/"advertisement-pcm.bin").write_bytes(pcm_fixture())
                        data["hevc_setting"] = "unsupported_api" if api == 17 else "automatic"
                        hevc_setting_fixture(folder, data["hevc_setting"])
                    data["wire_settings"]=wire_evidence(folder,scenario,data.get("hevc_setting"))
                if scenario == "controls":
                    data["sender_volume_runtime"] = "pass"
                    data["sender_scan"] = "touch_dpad_cancel_sender_replacement"
                    data["volume_sliders"] = "receiver_dpad_sender_feedback_touch_and_cancel"
                if scenario == "metadata":
                    render = folder / "metadata-ui.png"
                    render.write_bytes(metadata_png())
                    data["track_progress"] = "native_position_pause_resume_and_sender_reset"
                    data["track_placeholders"] = "cover_before_tags_unknown_duration_and_hour_clock"
                    data["ui_render"] = render.name + "; synthetic gate fixture"
                    data["ui_render_sha256"] = digest(render)
                if scenario in ("native_url", "url_service"):
                    output = folder / "instrumentation.txt"
                    output.write_bytes(url_log(scenario).encode())
                    data["url_instrumentation_sha256"] = digest(output)
                if scenario == "fcast":
                    data["url_title"] = "fcast_embedded_title_and_untitled_replacement"
                    data["url_seek"] = "paused_drag_dpad_clock_cancel_and_replacement"
                    data["url_options"] = "paused_speed_steps_presets_silence_and_replacement"
                    data["url_reveal"] = "hidden_until_ok_after_each_fcast_play"
                if scenario == "recording":
                    data["recording_notification"] = ("restricted_disabled" if regional else
                                                     "armed_recording_stop_and_stale_action_retirement")
                if scenario == "media_settings":
                    data["media_settings_runtime"] = "pass"
                    data["hevc_preview"] = "unsupported_api" if api<21 else "decoded_cropped_main"
                    data["hevc_relay"] = data["hevc_preview"]
                    data["hevc_native"]="unsupported_api" if api<21 else "decoded_native_main"
                    data["hevc_native_wire"]=native_hevc_fixture(folder,data["hevc_native"])
                if scenario == "hevc_transport":
                    data["hevc_transport"]="unsupported_api" if api<21 else "decoded_cropped_main"
                    data["hevc_avc_recovery"]="pass"
                    data["hevc_recording"]="restricted_disabled" if regional else ("unsupported_api" if api<21 else "recorded_cropped_main")
                    data["hevc_capture_path"]="native_session" if not regional and api>=21 else data["hevc_recording"]
                    if not regional and api==22:
                        path=folder/"synthetic-hevc-recording.mkv"
                        path.write_bytes(b"mock HEVC recording for gate tests")
                        data["hevc_recording_check"]={"video_codec":"hevc","width":322,"height":242,"video_packets":60,"audio_codec":"pcm_s16le","sample_rate":44100,"channels":2,"pcm_packets":60,"independent_decode":"pass","sha256":digest(path)}
                if scenario == "discovery":
                    data["usb_no_fallback_wire_listener_retirement_and_launch_policy"] = "pass"
                    data["settings_permission"]="android.permission.DUMP"
                    data["wifi_optional"]="installed_manifest_and_absent_service"
                if scenario == "dlna":
                    data["dlna_position_runtime"] = "pass"
                    data["photo_safety_runtime"] = "pass"
                if not regional and scenario == "recording":
                    data["recording_audio_handoff"] = "pass"
                    artifact = folder / "synthetic-recording.mkv"
                    artifact.write_bytes(b"mock recording for gate tests")
                    data["independent_recording_check"] = {"video_packets": 50, "pcm_packets": 1}
                    data["recording_artifact_sha256"] = digest(artifact)
                if not regional and scenario == "download":
                    data.update(download_conversion_cancel_restart="pass", download_native_pcm_filter_and_bounds="pass",
                                download_aac_priming_presentation="pass")
                    artifacts = []
                    for i in range(15):
                        artifact = folder / f"synthetic-download-{i}.mp4"
                        artifact.write_bytes(f"mock export {i}".encode())
                        record = {"file": artifact.name, "sha256": digest(artifact), "independent_decode": "pass",
                                  "video_packets": 100, "aac_packets": 300}
                        if i in (4, 5, 13):
                            record["decoded_frame_hashes"] = "120 identical to the source"
                        if i >= 6:
                            record["converted_video_mean_absolute_error"] = 3
                        if i >= 6 and i != 8:
                            timing = dict(onset_difference_ms=3, presented_duration_difference_frames=0, tail_rms_ratio=1)
                            if i == 11:
                                timing.update(period_boundary_silence_ms=23, source_period_gap_ms=22, extra_boundary_silence_ms=1)
                            if i == 12:
                                timing["timestamp_gap"] = "half-second silent gap retained between tones"
                            record["aac_presentation"] = timing
                        artifacts.append(record)
                    data["download_artifacts"] = artifacts
                self.write(api, scenario, data)

    def write_appearance(self, api):
        folder=self.path(api,"appearance").parent
        labels,nav=appearance_labels()
        def observation(prefix,mode,focused=True):
            tree=ET.Element("hierarchy")
            ET.SubElement(tree,"node",text=nav,selected="true")
            ET.SubElement(tree,"node",text=labels[mode],selected="true",focused=str(focused).lower())
            prefs=ET.Element("map");ET.SubElement(prefs,"string",name="appearance_theme").text=mode
            items={}
            for suffix,node in (("-settings.xml",tree),("-preferences.xml",prefs)):
                name=prefix+suffix
                (folder/name).write_bytes(ET.tostring(node,encoding="utf-8"))
                items[name]=digest(folder/name)
            return items
        content={"initial":"dark","restored":"dark","relaunch":"pass","same_receiver_socket":"pass"}
        for mode in APPEARANCES:
            prefix="en-"+mode
            files=observation(prefix,mode)
            for suffix,data in zip(("-home.png","-about.png","-about.xml"),self.appearance_art[mode]):
                name=prefix+suffix;(folder/name).write_bytes(data);files[name]=digest(folder/name)
            content[mode]={"selected":mode,"persisted":mode,"focus":"pass","logo":"pass","same_receiver_socket":"pass","files":files}
        transcript=folder/"en-appearance-options.rtsp"
        transcript.write_bytes(b"".join(f"RTSP/1.0 200 OK\r\nCSeq: {index}\r\n\r\n".encode() for index in range(1,11)))
        content.update(rtsp_options_count=10,rtsp_options_sha256=digest(transcript),
                       relaunch_files=observation("en-system-relaunch","system",False),
                       restored_files=observation("en-restored","dark"))
        self.modify(api,"appearance",appearance={"en":content})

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

    def test_url_runner_dispatches_expected_checks_on_both_sdks(self):
        for apk in (self.apk, self.test_apk):
            with ZipFile(apk, "w") as archive:
                archive.writestr("classes.dex", b"test")
                archive.writestr("AndroidManifest.xml", b"test")
        for api in (17, 22):
            for scenario, mode in (("native_url", "native_url"), ("url_service", "url")):
                folder = self.path(api, scenario).parent
                def adb(command, **kwargs):
                    args = command[5:]
                    if args[:2] == ["shell", "getprop"]:
                        return {"ro.build.version.sdk": str(api).encode(), "ro.kernel.qemu": b"1",
                                "ro.product.cpu.abi": b"x86"}[args[2]]
                    if args[0] == "install":
                        return b"Success"
                    if args[:3] == ["shell", "am", "instrument"]:
                        self.assertEqual(["-w", "-e", "checks", mode], args[3:7])
                        return url_log(scenario).encode()
                    return b""
                argv = ["test_legacy_gestures.py", "--adb", "adb", "--serial", "emulator-5554",
                        "--device-sdk", str(api), "--apk", str(self.apk), "--test-apk", str(self.test_apk),
                        "--output", str(folder), "--"+scenario.replace("_", "-")]
                with patch("sys.argv", argv), patch("subprocess.check_output", side_effect=adb), patch("builtins.print"):
                    test_legacy_gestures.main()
                report = json.loads((folder/"report.json").read_text())
                self.assertEqual(("pass", "uninstalled", api), (report["status"], report["cleanup"], report["device_sdk"]))
                self.assertEqual(INSTRUMENTATION[scenario], report["instrumentation_result"])
                self.assertEqual(digest(folder/"instrumentation.txt"), report["url_instrumentation_sha256"])

    def test_player_controls_and_unknown_track_need_explicit_evidence_on_both_apis(self):
        for package in PACKAGES:
            self.write_reports(package)
            for api in (17, 22):
                bad = None if api == 17 else "pass"
                self.modify(api, "metadata", track_placeholders=bad)
                self.modify(api, "fcast", url_reveal=bad)
                for scenario, marker in (("native_url", "video_controls"), ("url_service", "url_initial")):
                    log = self.path(api, scenario).parent / "instrumentation.txt"
                    log.write_bytes(url_log(scenario).replace(marker+"=", "absent=").encode())
                    self.modify(api, scenario, url_instrumentation_sha256=digest(log))
            result = self.gate(package)
            self.assertEqual(8, len(result["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 8, len(result["verified"]))

    def test_url_logs_must_match_digest_and_scenario(self):
        for package in PACKAGES:
            self.write_reports(package)
            self.modify(17, "url_service", url_instrumentation_sha256="0"*64)
            (self.path(22, "url_service").parent/"instrumentation.txt").unlink()
            wrong = self.path(17, "native_url").parent/"instrumentation.txt"
            wrong.write_bytes(url_log("url_service").encode())
            self.modify(17, "native_url", url_instrumentation_sha256=digest(wrong))
            self.modify(22, "native_url", instrumentation_result=INSTRUMENTATION["url_service"])
            result = self.gate(package)
            self.assertEqual(4, len(result["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 4, len(result["verified"]))

    def test_native_scale_requires_its_own_instrumentation_evidence(self):
        for package in PACKAGES:
            self.write_reports(package)
            for api in (17,22):
                log = self.path(api, "native_url").parent / "instrumentation.txt"
                log.write_bytes(url_log("native_url").replace("video_scale=", "missing=").encode())
                self.modify(api, "native_url", url_instrumentation_sha256=digest(log))
            result = self.gate(package)
            self.assertEqual(2, len(result["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 2, len(result["verified"]))

    def test_url_logs_reject_incomplete_duplicate_or_failed_results_even_with_matching_hash(self):
        for package in PACKAGES:
            self.write_reports(package)
            for api, scenario, before, after in (
                (17, "url_service", "subtitles=", "missing="),
                (22, "url_service", "url_selector=", "url_selector=paused_selection_focus_back_and_close\nINSTRUMENTATION_RESULT: url_selector="),
                (17, "native_url", "native_fcup=", "missing="),
                (22, "native_url", "INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_CODE: 0"),
            ):
                log = self.path(api, scenario).parent/"instrumentation.txt"
                log.write_bytes(url_log(scenario).replace(before, after).encode())
                self.modify(api, scenario, url_instrumentation_sha256=digest(log))
            result = self.gate(package)
            self.assertEqual(4, len(result["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 4, len(result["verified"]))

    def test_requires_the_installed_receiver_permission(self):
        self.write_reports(PACKAGES[0])
        self.modify(17, "discovery", settings_permission=None)
        self.modify(22, "discovery", settings_permission="pass")
        self.assertEqual(2, len(self.gate(PACKAGES[0])["errors"]))

    def test_requires_live_settings_identity_and_scan_gestures_in_each_edition(self):
        for package in PACKAGES:
            self.write_reports(package)
            for api, key in ((17, "device_id_token"), (22, "public_key_token")):
                evidence = settings_fixture()
                evidence["observations"][-1][key] = "d"*64
                self.modify(api, "settings", settings=evidence)
                self.modify(api, "controls", sender_scan=None)
            result = self.gate(package)
            self.assertEqual(4, len(result["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 4, len(result["verified"]))

    def test_requires_seek_and_edition_specific_recording_action(self):
        for package in PACKAGES:
            self.write_reports(package)
            other_action = ("restricted_disabled" if package == PACKAGES[0] else
                            "armed_recording_stop_and_stale_action_retirement")
            self.modify(17, "recording", recording_notification=other_action)
            self.modify(22, "recording", recording_notification=None)
            self.modify(17, "fcast", url_seek="pass")
            self.modify(22, "fcast", url_seek=None)
            result = self.gate(package)
            self.assertEqual(4, len(result["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 4, len(result["verified"]))

    def test_requires_local_video_options_on_both_apis(self):
        for package in PACKAGES:
            self.write_reports(package)
            self.modify(17, "fcast", url_options=None)
            self.modify(22, "fcast", url_options="pass")
            result = self.gate(package)
            self.assertEqual(2, len(result["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 2, len(result["verified"]))

    def test_requires_volume_sliders_and_url_title_replacement_on_both_apis(self):
        for package in PACKAGES:
            self.write_reports(package)
            for api in (17, 22):
                self.modify(api, "controls", volume_sliders=None)
                self.modify(api, "fcast", url_title="pass")
            result = self.gate(package)
            self.assertEqual(4, len(result["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 4, len(result["verified"]))

    def test_rejects_leaked_internal_keys_altered_defaults_and_wrong_types(self):
        self.write_reports(PACKAGES[0])
        first, last = settings_fixture(), settings_fixture()
        first["initial"]["fallback_mac_address"] = {"value": "", "default": ""}
        last["reopened"]["sync_client_volume"]["value"] = 0
        self.modify(17, "settings", settings=first)
        self.modify(22, "settings", settings=last)
        self.assertEqual(2, len(self.gate(PACKAGES[0])["errors"]))
        evidence = settings_fixture()
        evidence["rejected"]["tv_margin"]["default"] = 0
        self.modify(17, "settings", settings=evidence)
        self.assertEqual(2, len(self.gate(PACKAGES[0])["errors"]))

    def test_complete_general_and_regional_matrices(self):
        for package in PACKAGES:
            self.write_reports(package)
            report = self.gate(package)
            self.assertEqual("pass", report["status"], report)
            self.assertEqual(REPORTS_PER_EDITION, len(report["verified"]))

    def test_rejects_missing_report(self):
        self.write_reports(PACKAGES[0])
        self.path(22, "about").unlink()
        report = self.gate(PACKAGES[0])
        self.assertEqual("failed", report["status"])
        self.assertEqual(REPORTS_PER_EDITION - 1, len(report["verified"]))

    def test_requires_appearance_evidence_in_both_apis(self):
        self.write_reports(PACKAGES[0])
        self.path(17,"appearance").unlink()
        self.modify(22,"appearance",appearance={"en":{"same_receiver_socket":"pass"}})
        report=self.gate(PACKAGES[0])
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))
        self.assertEqual(2,len(report["errors"]))

    def test_requires_appearance_configuration_runtime_and_raw_instrumentation(self):
        self.write_reports(PACKAGES[0])
        self.modify(17,"orientation",appearance_configuration=None)
        (self.path(22,"orientation").parent/"instrumentation.txt").write_text("INSTRUMENTATION_RESULT: status=pass\n",encoding="utf-8")
        report=self.gate(PACKAGES[0])
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))
        self.assertEqual(2,len(report["errors"]))
        for error in report["errors"]:
            self.assertIn("appearance configuration/focus evidence",error)

    def alter_appearance_artifact(self,api,mode,filename,data,*,inventory=None):
        report=json.loads(self.path(api,"appearance").read_text())
        result=report["appearance"]["en"]
        folder=self.path(api,"appearance").parent
        (folder/filename).write_bytes(data)
        files=result[inventory] if inventory else result[mode]["files"]
        files[filename]=digest(folder/filename)
        self.write(api,"appearance",report)

    def test_rejects_appearance_wrong_visual_variant_even_with_matching_digest(self):
        self.write_reports(PACKAGES[0])
        self.alter_appearance_artifact(17,"light","en-light-about.png",self.appearance_art["dark"][1])
        report=self.gate(PACKAGES[0])
        self.assertEqual("failed",report["status"])
        self.assertTrue(any(error.startswith("api17/appearance:") for error in report["errors"]),report)

    def test_rejects_stale_appearance_preference_and_incomplete_rtsp_transcript(self):
        self.write_reports(PACKAGES[0])
        prefs=b'<map><string name="appearance_theme">dark</string></map>'
        self.alter_appearance_artifact(17,"light","en-light-preferences.xml",prefs)
        report=json.loads(self.path(22,"appearance").read_text())
        folder=self.path(22,"appearance").parent
        trace=folder/"en-appearance-options.rtsp"
        trace.write_bytes(trace.read_bytes().replace(b"CSeq: 4\r\n",b"CSeq: 3\r\n"))
        report["appearance"]["en"]["rtsp_options_sha256"]=digest(trace)
        self.write(22,"appearance",report)
        result=self.gate(PACKAGES[0])
        self.assertTrue(any("persisted value" in error for error in result["errors"]),result)
        self.assertTrue(any("response sequence" in error for error in result["errors"]),result)

    def test_rejects_missing_capture_and_wrong_relaunch_selection(self):
        self.write_reports(PACKAGES[0])
        (self.path(17,"appearance").parent/"en-dark-home.png").unlink()
        labels,nav=appearance_labels()
        tree=ET.Element("hierarchy")
        ET.SubElement(tree,"node",text=nav,selected="true")
        ET.SubElement(tree,"node",text=labels["dark"],selected="true")
        self.alter_appearance_artifact(22,"system","en-system-relaunch-settings.xml",ET.tostring(tree),inventory="relaunch_files")
        result=self.gate(PACKAGES[0])
        self.assertTrue(any("en-dark-home.png" in error for error in result["errors"]),result)
        self.assertTrue(any("en-system-relaunch" in error for error in result["errors"]),result)

    def test_rejects_missing_or_wrong_discovery_run_in_both_apis(self):
        self.write_reports(PACKAGES[0])
        self.path(17, "discovery").unlink()
        self.modify(22, "discovery", instrumentation_result="generic_smoke")
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_requires_dlna_position_in_both_apis(self):
        self.write_reports(PACKAGES[0])
        self.modify(17, "dlna", dlna_position_runtime="fail")
        self.modify(22, "dlna", dlna_position_runtime=None)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_requires_photo_safety_in_both_apis_and_editions(self):
        for package in PACKAGES:
            self.write_reports(package)
            self.modify(17, "dlna", photo_safety_runtime="fail")
            self.modify(22, "dlna", photo_safety_runtime=None)
            report = self.gate(package)
            self.assertEqual(2, len(report["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_requires_native_recording_audio_handoff(self):
        self.write_reports(PACKAGES[0])
        self.modify(17, "recording", recording_audio_handoff="fail")
        self.modify(22, "recording", recording_audio_handoff=None)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_requires_sender_volume_in_both_apis(self):
        self.write_reports(PACKAGES[0])
        self.modify(17, "controls", sender_volume_runtime="fail")
        self.modify(22, "controls", sender_volume_runtime=None)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_metadata_requires_own_instrumentation_and_track_progress(self):
        for package in PACKAGES:
            self.write_reports(package)
            self.modify(17, "metadata", track_progress=None)
            self.modify(22, "metadata", track_progress="pass")
            report = self.gate(package)
            self.assertEqual(2, len(report["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))
            self.write_reports(package)
            self.modify(17, "metadata", instrumentation_result=INSTRUMENTATION["controls"])
            self.path(22, "metadata").unlink()
            self.assertEqual(2, len(self.gate(package)["errors"]))

    def test_metadata_requires_bound_native_view_image(self):
        for package in PACKAGES:
            self.write_reports(package)
            self.path(17, "metadata").with_name("metadata-ui.png").unlink()
            self.modify(22, "metadata", ui_render_sha256="0"*64)
            report = self.gate(package)
            self.assertEqual(2, len(report["errors"]))
            self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))
            self.write_reports(package)
            self.modify(17, "metadata", ui_render="other.png; wrong image")
            self.modify(22, "metadata", ui_render_sha256=None)
            self.assertEqual(2, len(self.gate(package)["errors"]))

    def test_metadata_rejects_invalid_or_truncated_png_even_with_matching_digest(self):
        self.write_reports(PACKAGES[0])
        for api, payload in ((17, b"not a PNG"), (22, metadata_png()[:-1])):
            render = self.path(api, "metadata").with_name("metadata-ui.png")
            render.write_bytes(payload)
            self.modify(api, "metadata", ui_render_sha256=digest(render))
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertTrue(all("metadata PNG" in error for error in report["errors"]))

    def test_requires_native_media_settings_in_both_apis(self):
        self.write_reports(PACKAGES[0])
        self.path(17, "media_settings").unlink()
        self.modify(22, "media_settings", media_settings_runtime="fail")
        report = self.gate(PACKAGES[0])
        self.assertEqual(3, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 3, len(report["verified"]))

    def test_rejects_media_settings_reports_without_connected_idle_preview(self):
        self.write_reports(PACKAGES[0])
        old = "media_settings=manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration"
        for api in (17, 22):
            self.modify(api, "media_settings", instrumentation_result=old)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_media_settings_reports_without_real_stream_diagnostics(self):
        self.write_reports(PACKAGES[0])
        old = "media_settings=manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration_connected_idle_preview"
        for api in (17, 22):
            self.modify(api, "media_settings", instrumentation_result=old)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_media_settings_reports_without_live_hardware_output(self):
        self.write_reports(PACKAGES[0])
        old = "media_settings=manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration_connected_idle_preview_real_stream_diagnostics"
        for api in (17, 22):
            self.modify(api, "media_settings", instrumentation_result=old)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_media_settings_without_aligned_frame_pacing(self):
        self.write_reports(PACKAGES[0])
        old = "media_settings=manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration_connected_idle_preview_real_stream_diagnostics_live_hardware_output_buffer"
        for api in (17, 22):
            self.modify(api, "media_settings", instrumentation_result=old)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_media_settings_without_effective_software_audio(self):
        self.write_reports(PACKAGES[0])
        old = "media_settings=manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration_connected_idle_preview_real_stream_diagnostics_live_hardware_output_buffer_aligned_frame_pacing"
        for api in (17, 22):
            self.modify(api, "media_settings", instrumentation_result=old)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_media_settings_without_api_gated_decoder_hints(self):
        self.write_reports(PACKAGES[0])
        old = "media_settings=manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration_connected_idle_preview_real_stream_diagnostics_live_hardware_output_buffer_aligned_frame_pacing_effective_software_audio"
        for api in (17, 22):
            self.modify(api, "media_settings", instrumentation_result=old)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_stale_calibration_and_hevc_evidence(self):
        self.write_reports(PACKAGES[0])
        old = "media_settings=manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration_connected_idle_preview_real_stream_diagnostics_live_hardware_output_buffer_aligned_frame_pacing_effective_software_audio_api_gated_decoder_hints"
        self.modify(17, "media_settings", instrumentation_result=old)
        self.modify(22, "media_settings", hevc_preview="unsupported_api")
        report = self.gate(PACKAGES[0])
        self.assertTrue(any("without local decoder evidence" in e for e in report["errors"]))
        self.assertEqual(4, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 4, len(report["verified"]))

    def set_hevc_setting(self, api, state):
        folder = self.path(api, "advertisement").parent
        hevc_setting_fixture(folder, state)
        self.modify(api, "advertisement", hevc_setting=state, wire_settings=wire_evidence(folder, "advertisement", state))

    def test_distinguishes_api22_device_without_hevc_decoder(self):
        self.write_reports(PACKAGES[0])
        self.set_hevc_setting(22, "unsupported_mode")
        self.modify(22, "media_settings", hevc_preview="no_decoder", hevc_relay="no_decoder", hevc_native="unsupported_mode", hevc_native_wire=native_hevc_fixture(self.path(22,"media_settings").parent,"unsupported_mode"))
        data=json.loads(self.path(22,"hevc_transport").read_text())
        data.update(hevc_transport="no_decoder",hevc_recording="no_decoder",hevc_capture_path="no_decoder")
        del data["hevc_recording_check"]
        self.write(22,"hevc_transport",data)
        (self.path(22,"hevc_transport").parent/"synthetic-hevc-recording.mkv").unlink()
        report = self.gate(PACKAGES[0])
        self.assertEqual([], report["errors"])
        self.assertEqual(REPORTS_PER_EDITION, len(report["verified"]))

    def test_rejects_native_hevc_flags_and_digests(self):
        self.write_reports(PACKAGES[0])
        folder=self.path(22,"media_settings").parent
        (folder/"hevc-native-off.txt").write_bytes(b"0x80,0x400")
        self.assertTrue(any("Native HEVC TXT feature flags differ" in e for e in self.gate(PACKAGES[0])["errors"]))
        self.write_reports(PACKAGES[0])
        (folder/"hevc-native-requested.txt").write_bytes(b"0x81,0x400")
        self.assertTrue(any("native HEVC wire evidence" in e for e in self.gate(PACKAGES[0])["errors"]))
        self.write_reports(PACKAGES[0])
        self.modify(17,"media_settings",hevc_native="decoded_native_main")
        self.assertTrue(any("native HEVC capability evidence" in e for e in self.gate(PACKAGES[0])["errors"]))

    def test_requires_hevc_relay_output_matching_local_capability(self):
        self.write_reports(PACKAGES[0])
        self.modify(17, "media_settings", hevc_relay=None)
        self.modify(22, "media_settings", hevc_relay="no_decoder")
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_missing_authenticated_hevc_and_recording_evidence(self):
        self.write_reports(PACKAGES[0])
        self.modify(17,"hevc_transport",hevc_avc_recovery=None)
        self.modify(22,"hevc_transport",hevc_recording_check={})
        report=self.gate(PACKAGES[0])
        self.assertEqual(2,len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_tampered_hevc_recording_and_restricted_artifact(self):
        self.write_reports(PACKAGES[0])
        (self.path(22,"hevc_transport").parent/"synthetic-hevc-recording.mkv").write_bytes(b"tampered")
        self.assertEqual(1,len(self.gate(PACKAGES[0])["errors"]))
        self.write_reports(PACKAGES[1])
        (self.path(22,"hevc_transport").parent/"synthetic-hevc-recording.mkv").write_bytes(b"forbidden")
        self.assertEqual(1,len(self.gate(PACKAGES[1])["errors"]))

    def test_requires_wire_advertisements_in_both_apis(self):
        self.write_reports(PACKAGES[0])
        self.path(17, "advertisement").unlink()
        self.modify(22, "advertisement", advertisement_runtime="fail")
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_discovery_without_optional_wifi_evidence(self):
        self.write_reports(PACKAGES[0])
        self.modify(17,"discovery",wifi_optional=None)
        self.modify(22,"discovery",wifi_optional="pass")
        errors=self.gate(PACKAGES[0])["errors"]
        self.assertEqual(2,len(errors))
        self.assertTrue(all("optional Wi-Fi" in e for e in errors))

    def test_requires_native_capture_for_advertised_receiver(self):
        self.write_reports(PACKAGES[0])
        self.modify(22,"hevc_transport",hevc_capture_path="synthetic_sink")
        self.assertTrue(any("capture path" in error for error in self.gate(PACKAGES[0])["errors"]))
        self.write_reports(PACKAGES[1])
        self.modify(22,"hevc_transport",hevc_capture_path="native_session")
        self.assertTrue(any("capture path" in error for error in self.gate(PACKAGES[1])["errors"]))

    def test_hevc_setting_states_and_sdk_restrictions(self):
        self.write_reports(PACKAGES[0])
        for state in ("unsupported_mode", "manual_only", "automatic"):
            self.set_hevc_setting(22, state)
            self.modify(22,"hevc_transport",hevc_capture_path="synthetic_sink" if state=="unsupported_mode" else "native_session")
            self.assertEqual([], self.gate(PACKAGES[0])["errors"])
        # Even a matching set of DNS and RTSP artifacts cannot authorize
        # HEVC on API17, or a pre-21 classification on API22.
        self.set_hevc_setting(17, "automatic")
        self.set_hevc_setting(22, "unsupported_api")
        report = self.gate(PACKAGES[0])
        self.assertEqual(3, len(report["errors"]))
        self.assertTrue(all("H.265 setting state for SDK" in e for e in report["errors"]))
        self.modify(17, "advertisement", hevc_setting=None)
        self.modify(22, "advertisement", hevc_setting="unknown")
        self.assertEqual(3, len(self.gate(PACKAGES[0])["errors"]))

    def test_hevc_setting_requires_airplay_txt_and_both_feature_words(self):
        self.write_reports(PACKAGES[1])
        folder = self.path(22, "advertisement").parent
        for state in ("unsupported_mode", "manual_only"):
            with self.assertRaisesRegex(ValueError, "AirPlay codec feature flags"):
                wire_evidence(folder, "advertisement", state)
        bits = MEDIA_FEATURES | AUDIO_FEATURE | CODEC_CASES["aac"][1]
        enabled = bits | (1 << 42)
        for case, packet in (
                ("on", codec_packet("0,2,3", enabled)),
                ("on", codec_packet("", enabled, extra_raop=bits)),
                ("auto", codec_packet("", bits)),
                ("restored", codec_packet("", bits)),
                ("hidden", codec_packet("", bits)),
                ("hidden", codec_packet("", enabled ^ (1 << 7))),
                ("off", codec_packet("", enabled)),
                ("off", codec_packet("", bits ^ AUDIO_FEATURE)),
                ("on", codec_packet("", enabled ^ PCM_FEATURE))):
            with self.subTest(case=case):
                hevc_setting_fixture(folder, "automatic")
                (folder / f"advertisement-hevc-{case}.dns").write_bytes(packet)
                with self.assertRaisesRegex(ValueError, "TXT|feature flags"):
                    wire_evidence(folder, "advertisement", "automatic")

    def test_hevc_setting_rejects_plist_display_mismatch_and_digest_changes(self):
        self.write_reports(PACKAGES[0])
        folder = self.path(22, "advertisement").parent
        path = folder / "advertisement-hevc-on.plist"
        original = path.read_bytes()
        value = plistlib.loads(original)
        value["features"] ^= 1 << 42
        path.write_bytes(plistlib.dumps(value, fmt=plistlib.FMT_BINARY))
        with self.assertRaisesRegex(ValueError, "/info codec feature flags"):
            wire_evidence(folder, "advertisement", "automatic")
        for change in (dict(overscanned=True), dict(width=640, widthPixels=640), dict(maxFPS=60, refreshRate=1/60)):
            value = plistlib.loads(original)
            value["displays"][0].update(change)
            path.write_bytes(plistlib.dumps(value, fmt=plistlib.FMT_BINARY))
            with self.assertRaisesRegex(ValueError, "advertised display"):
                wire_evidence(folder, "advertisement", "automatic")
        # Keep the measured bits unchanged and alter an unrelated bit.
        value = plistlib.loads(original)
        value["features"] ^= 1 << 41
        path.write_bytes(plistlib.dumps(value, fmt=plistlib.FMT_BINARY))
        self.assertTrue(any("Wire settings evidence" in e for e in self.gate(PACKAGES[0])["errors"]))
        path.write_bytes(original)
        (folder / "advertisement-hevc-auto.dns").unlink()
        self.assertTrue(any("advertisement-hevc-auto.dns" in e for e in self.gate(PACKAGES[0])["errors"]))

    def test_requires_actual_wire_display_and_latency_in_both_apis(self):
        self.write_reports(PACKAGES[0])
        folder=self.path(17,"orientation").parent
        (folder/"orientation-auto-portrait.plist").write_bytes((folder/"orientation-landscape.plist").read_bytes())
        folder=self.path(22,"advertisement").parent
        (folder/"advertisement-500.rtsp").write_bytes(b"RTSP/1.0 200 OK\r\nAudio-Latency: 11025\r\n\r\n")
        report=self.gate(PACKAGES[0])
        self.assertEqual(2,len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_codec_wire_messages_are_required_in_both_apis(self):
        self.write_reports(PACKAGES[0])
        folder=self.path(17,"advertisement").parent
        cn,bits=CODEC_CASES["aac"]
        (folder/"advertisement-codecs-aac.dns").write_bytes(codec_packet("2,3",MEDIA_FEATURES|AUDIO_FEATURE|bits))
        folder=self.path(22,"advertisement").parent
        (folder/"advertisement-codecs-pcm.plist").write_bytes(plistlib.dumps({"features":MEDIA_FEATURES|AUDIO_FEATURE},fmt=plistlib.FMT_BINARY))
        result=self.gate(PACKAGES[0])
        self.assertEqual(2,len(result["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(result["verified"]))

    def test_codec_parser_requires_pcm_and_rejects_hidden_raop_and_invalid_compression(self):
        flags=MEDIA_FEATURES|AUDIO_FEATURE|CODEC_CASES["aac"][1]
        cn="0,2,3"
        self.assertEqual(cn,codec_dns(codec_packet(cn,flags),cn,flags)["cn"])
        with self.assertRaises(ValueError):
            codec_dns(codec_packet("2,3",flags),cn,flags)
        with self.assertRaises(ValueError):
            codec_dns(codec_packet("",MEDIA_FEATURES,force_raop=True),"",MEDIA_FEATURES)
        with self.assertRaises(ValueError):
            codec_dns(codec_packet(cn,flags)[:-1],cn,flags)
        with self.assertRaises(ValueError):
            dns_name(b"\xc0\x00",0)
        with self.assertRaises(ValueError):
            codec_dns(codec_packet(cn,flags&~PCM_FEATURE),cn,flags)
        with self.assertRaises(ValueError):
            codec_dns(codec_packet(cn,flags).replace(b"sr=44100",b"sr=48000"),cn,flags)

    def test_exact_pcm_samples_and_clock_are_required_on_both_apis(self):
        good=pcm_fixture()
        self.assertEqual(PCM_FRAMES,pcm_capture(good)["frames"])
        self.write_reports(PACKAGES[1])
        wrong_sample=bytearray(good);wrong_sample[25]^=1
        wrong_time=bytearray(good);wrong_time[20]^=16
        (self.path(17,"advertisement").parent/"advertisement-pcm.bin").write_bytes(wrong_sample)
        (self.path(22,"advertisement").parent/"advertisement-pcm.bin").write_bytes(wrong_time)
        result=self.gate(PACKAGES[1])
        self.assertEqual(2,len(result["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(result["verified"]))
        for malformed in (good[:-1],good[:13],bytes(wrong_sample),bytes(wrong_time),good+good[13:]):
            with self.assertRaises(ValueError):pcm_capture(malformed)

    def test_wire_artifact_digest_is_required_even_if_measurements_are_unchanged(self):
        self.write_reports(PACKAGES[0])
        path=self.path(17,"orientation").parent/"orientation-auto-return.plist"
        wire=plistlib.loads(path.read_bytes());wire["extra"]="different artifact"
        path.write_bytes(plistlib.dumps(wire,fmt=plistlib.FMT_BINARY))
        report=self.gate(PACKAGES[0])
        self.assertEqual(1,len(report["errors"]))
        self.assertIn("Wire settings evidence",report["errors"][0])
        self.assertEqual(REPORTS_PER_EDITION - 1, len(report["verified"]))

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

    def test_requires_actual_api22_transport_and_export_reports(self):
        self.write_reports(PACKAGES[0])
        self.path(22, "fcast").unlink()
        self.modify(22, "recording", device_sdk=17)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertEqual(REPORTS_PER_EDITION - 2, len(report["verified"]))

    def test_rejects_tampered_media_even_when_report_passed(self):
        self.write_reports(PACKAGES[0])
        (self.path(17,"recording").parent / "synthetic-recording.mkv").write_bytes(b"changed")
        (self.path(22,"download").parent / "synthetic-download-6.mp4").write_bytes(b"changed")
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertTrue(all("digest differs" in error for error in report["errors"]))

    def test_rejects_missing_or_failed_aac_metrics_in_either_api(self):
        self.write_reports(PACKAGES[0])
        data = json.loads(self.path(17, "download").read_text())
        del data["download_artifacts"][6]["aac_presentation"]
        self.write(17, "download", data)
        data = json.loads(self.path(22, "download").read_text())
        data["download_artifacts"][14]["aac_presentation"]["onset_difference_ms"] = 7
        self.write(22, "download", data)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertTrue(all("AAC timing evidence" in error for error in report["errors"]))

    def test_rejects_extra_aac_priming_between_periods_and_wrong_gap(self):
        self.write_reports(PACKAGES[0])
        data = json.loads(self.path(17, "download").read_text())
        data["download_artifacts"][11]["aac_presentation"].update(period_boundary_silence_ms=43, extra_boundary_silence_ms=21)
        self.write(17, "download", data)
        data = json.loads(self.path(22, "download").read_text())
        del data["download_artifacts"][12]["aac_presentation"]["timestamp_gap"]
        self.write(22, "download", data)
        report = self.gate(PACKAGES[0])
        self.assertEqual(2, len(report["errors"]))
        self.assertIn("repeated-period silence",report["errors"][0])
        self.assertIn("timestamp gap",report["errors"][1])

    def test_rejects_regional_media_artifacts(self):
        self.write_reports(PACKAGES[1])
        (self.path(17, "recording").parent / "synthetic-recording.mkv").write_bytes(b"unexpected")
        (self.path(22, "download").parent / "synthetic-download-0.mp4").write_bytes(b"unexpected")
        report = self.gate(PACKAGES[1])
        self.assertEqual(2, len(report["errors"]))
        self.assertTrue(all("Restricted edition produced" in error for error in report["errors"]))



if __name__ == "__main__":
    unittest.main()
