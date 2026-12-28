"""Exercise native legacy instrumentation on an isolated Android emulator."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from zipfile import ZipFile


def uninstall_verified(adb, package):
    """An ADB timeout does not imply that package manager failed to uninstall.
    Require exact absence; retry once if the first operation did not complete."""
    last_error=None
    for _ in range(2):
        try:
            adb('uninstall',package,timeout=90)
        except (subprocess.TimeoutExpired,subprocess.CalledProcessError) as error:
            last_error=error
        try:
            packages=adb('shell','pm','list','packages',package,timeout=30)
            lines=packages.splitlines()
            if not any(line.strip()=='package:'+package for line in lines):
                # Empty output is valid for an absent filtered package. Reject
                # diagnostics from a broken package-manager command.
                if all(not line.strip() or line.startswith('package:') for line in lines):
                    return
            last_error=RuntimeError('Test package remains installed or package listing is invalid: '+package)
        except (subprocess.TimeoutExpired,subprocess.CalledProcessError) as error:
            last_error=error
    raise RuntimeError('Could not verify removal of test APK '+package) from last_error


def instrumentation_value(result, key, valid):
    # adb shell commonly uses CRLF, even on a Linux host. Require exactly one
    # complete, SDK-appropriate result line without normalizing its value.
    prefix = 'INSTRUMENTATION_RESULT: ' + key + '='
    values = [line[len(prefix):] for line in result.splitlines() if line.startswith(prefix)]
    if len(values) != 1 or values[0] not in valid:
        raise AssertionError('Missing or invalid instrumentation evidence: ' + key)
    return values[0]


def hevc_preview_evidence(result, sdk, key="hevc_preview"):
    valid = ('unsupported_api',) if sdk < 21 else ('decoded_cropped_main', 'no_decoder')
    return instrumentation_value(result, key, valid)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb',required=True)
    parser.add_argument('--adb-server-port',type=int,default=5037)
    parser.add_argument('--adb-timeout', type=int, default=0,
                        help='Extend the minimum ADB timeout in seconds for slow emulators')
    parser.add_argument('--serial',required=True)
    parser.add_argument('--device-sdk',type=int,choices=(17,22),default=17,help='Expected isolated Android API; API22 supports the core preview matrix.')
    parser.add_argument('--apk',type=Path,required=True)
    parser.add_argument('--test-apk',type=Path,required=True)
    parser.add_argument('--controls',action='store_true',help='Exercise native sender identity, real mDNS/HTTP and UI/remote controls instead of held restart gestures.')
    parser.add_argument('--metadata',action='store_true',help='Also exercise synthetic native metadata/art/progress packets and save a render of the actual native Views; implies --controls.')
    parser.add_argument('--system-media',action='store_true',help='Also verify platform metadata, audio focus, background media keys and three native mirror teardown/recovery cycles; implies --metadata.')
    parser.add_argument('--url-service',action='store_true',help='Verify native-to-URL handoff, platform playback, UI/media controls, HTTP failure and receiver recovery.')
    parser.add_argument('--orientation',action='store_true',help='Verify symbolic resolution and live configuration changes through real RTSP display plists, plus manual/automatic appearance focus and receiver continuity.')
    parser.add_argument('--advertisement',action='store_true',help='Verify sender-facing AirPlay feature masks, DNS-SD retirement and receiver settings.')
    parser.add_argument('--media-settings',action='store_true',help='Exercise legacy media settings with decode output and preserved fullscreen surface.')
    parser.add_argument('--discovery',action='store_true',help='Verify USB-only discovery without USB, listener retirement and automatic launch settings.')
    parser.add_argument('--fcast',action='store_true',help='Verify shared production FCast transport: TCP v2, DNS-SD/TXT, HTTP playback, controls and lifecycle.')
    parser.add_argument('--dlna',action='store_true',help='Verify shared DLNA SOAP playback, photos and lifecycle on API17.')
    parser.add_argument('--native-url',action='store_true',help='Verify native UxPlay HTTP URL commands, JNI snapshots, playback and shutdown.')
    parser.add_argument('--recording',action='store_true',help='Verify native H.264/PCM recording, real MKV/local playback/export/delete, or DE/AT recording disabled.')
    parser.add_argument('--download',action='store_true',help='Verify API17 MP4/HLS/DASH export, local playback, library, cancellation and restricted gate.')
    parser.add_argument('--download-case-timeout',type=int, metavar='SECONDS',
                        help='Set a 90–300 second per-export test deadline and trace progress on slow emulators.')
    parser.add_argument('--approval',action='store_true',help='Verify real native/FCast/DLNA admission, modal focus, denial, protocol grants, timeout, stop and background prompt.')
    parser.add_argument('--pin',action='store_true',help='Verify real native SRP PIN proofs with an independent host client, focused UI, DNS-SD flags, background and lifecycle; requires cryptography.')
    parser.add_argument('--castv2',action='store_true',help='Verify shared Cast V2 over actual API17 TLS1.2, discovery, protobuf, playback, approval and private identity persistence/recovery.')
    parser.add_argument('--https',action='store_true',help='Verify authenticated public HTTPS media/photo/export and negative certificate/hostname fixtures on API17; requires Internet access.')
    parser.add_argument('--relay',action='store_true',help='Verify shared Buzin relay transport with native GCM and independent host peers in both directions; not rendering or service integration.')
    parser.add_argument('--hevc-transport',action='store_true',help='Verify authenticated HEVC relay, AVC recovery and HEVC MKV/local playback or edition/API rejection.')
    parser.add_argument('--relay-app',action='store_true',help='Verify relay Tools UI, real service, AVC/PCM output, Surface leases, background/return and native capture/takeover.')
    parser.add_argument('--ffprobe',type=Path,help='Optional ffprobe executable for independent packet/track validation of the synthetic recording.')
    parser.add_argument('--ffmpeg',type=Path,help='Optional FFmpeg executable for independent decoding of exported download fixtures.')
    parser.add_argument('--package',default='com.buzincast.tv.legacy.preview',choices=[
        'com.buzincast.tv.legacy.preview','com.buzincast.tv.deat.legacy.preview'])
    parser.add_argument('--output',type=Path,default=Path('outputs/legacy-gesture-checks'))
    args=parser.parse_args()
    if (args.https or args.hevc_transport) and not args.package.endswith('deat.legacy.preview') and (not args.ffprobe or not args.ffmpeg):
        parser.error('--https/--hevc-transport on the general edition require --ffprobe and --ffmpeg for independent media validation.')
    for path in (args.apk,args.test_apk):
        with ZipFile(path) as archive:
            if not {'AndroidManifest.xml','classes.dex'}.issubset(archive.namelist()) or archive.testzip() is not None:
                parser.error('APK is incomplete or corrupt: '+str(path))
    if sum((args.url_service,args.discovery,args.media_settings,args.advertisement,args.orientation,args.fcast,args.dlna,args.native_url,args.recording,args.download,args.approval,args.pin,args.castv2,args.https,args.relay,args.relay_app,args.hevc_transport,bool(args.controls or args.metadata or args.system_media)))>1:parser.error('Transport and native-control scenarios must run separately.')
    if args.device_sdk==22 and (args.system_media or not any((args.controls,args.metadata,args.discovery,args.media_settings,args.advertisement,args.orientation,args.dlna,args.fcast,args.url_service,args.native_url,args.recording,args.download,args.hevc_transport))):
        parser.error('API22 supports the core preview scenarios: controls, metadata, discovery, media settings, advertisement, orientation, DLNA, FCast, URL service, native URL, recording, download, HEVC transport.')
    if args.system_media:args.metadata=True
    if args.metadata:args.controls=True
    local=re.fullmatch(r'127\.0\.0\.1:(\d+)',args.serial)
    local_emulator=local and 5555<=int(local[1])<=5683 and int(local[1])%2==1
    if not re.fullmatch(r'emulator-\d+',args.serial) and not local_emulator:parser.error('Only an isolated emulator is accepted.')
    if not 1<=args.adb_server_port<=65535:parser.error('Invalid ADB server port.')
    if args.adb_timeout < 0:parser.error('ADB timeout cannot be negative.')
    if args.download_case_timeout is not None and (not args.download or not 90<=args.download_case_timeout<=300):
        parser.error('--download-case-timeout requires --download and a value from 90 to 300 seconds.')
    def adb(*command,timeout=60):
        return subprocess.check_output([args.adb,'-P',str(args.adb_server_port),'-s',args.serial,*map(str,command)],timeout=max(timeout,args.adb_timeout)).decode('utf-8','replace')
    actual_sdk=adb('shell','getprop','ro.build.version.sdk').strip()
    if actual_sdk!=str(args.device_sdk) or adb('shell','getprop','ro.kernel.qemu').strip()!='1':
        parser.error(f'Use the isolated Android API{args.device_sdk} emulator; got SDK {actual_sdk}.')
    display=None
    if args.system_media:
        size=re.search(r'init=(\d+)x(\d+)',adb('shell','dumpsys','window'))
        if not size or min(map(int,size.groups()))<720 or max(map(int,size.groups()))<1280:
            parser.error('System/mirror UI checks need a TV-sized emulator: -skin 1280x720 -dpi-device 160.')
        display=list(map(int,size.groups()))
    args.output.mkdir(parents=True,exist_ok=True)
    report={'status':'running','scope':('Native RTSP identity, real multicast DNS/HTTP, touch/media keys and replacement sender' if args.controls else 'Real touch/DPAD gestures during a native receiver stop/start')+'; not a physical sender interoperability test',
        'device_sdk':int(actual_sdk),'device_abi':adb('shell','getprop','ro.product.cpu.abi').strip(),'package':args.package,
        'apk_sha256':hashlib.sha256(args.apk.read_bytes()).hexdigest(),
        'test_apk_sha256':hashlib.sha256(args.test_apk.read_bytes()).hexdigest()}
    if args.download_case_timeout is not None:report['download_case_timeout_seconds']=args.download_case_timeout
    if args.url_service:report['scope']=f'API{actual_sdk} receiver handoff to HTTP playback, UI and media keys, subtitles, HTTP failure and native recovery with synthetic MP4'
    if args.orientation:report['scope']=f'API{actual_sdk} actual RTSP /info display plists, fixed/auto resolution and simulated Android orientation callbacks on one receiver and Surface; manual/automatic appearance focus and deferred modal changes on a continuous RTSP connection; not physical rotation, physical system night changes or portrait decoder certification'
    if args.advertisement:report['scope']=f'API{actual_sdk} real DNS-SD queries, native /server-info feature bits, receiver restart, H.265 preference in AirPlay TXT and /info, wire codec offers/overscan/Audio-Latency and exact PCM callback-to-AudioTrack capture; no encrypted PCM sender or physical timing/overscan measurement'
    if args.media_settings:report['scope']=f'API{actual_sdk} explicit receiver resolution/FPS, native ALAC buffer reconfiguration and live AudioTrack buffer allocation, live picture fit/calibration, connected idle preview, real stream diagnostics, requested decoder hints gated by SDK, AVC preview/fullscreen, local and relay HEVC, native HEVC offer/admission and synthetic JNI output; not Apple sender negotiation or physical decoder/orientation parity'
    if args.discovery:report['scope']=f'API{actual_sdk} installed Wi-Fi feature, simulated absent Wi-Fi service, real RTSP launch policy and USB-only listener retirement/restoration on emulator; no physical Ethernet/USB validation'
    if args.fcast:report['scope']='Shared production FCast v2 TCP transport, DNS-SD/TXT, synthetic HTTP MP4 playback, controls and lifecycle; not physical sender interoperability'
    if args.dlna:report['scope']=f'Shared DLNA SOAP transport, synthetic HTTP playback, photo controls and lifecycle on API{actual_sdk}; not physical sender interoperability'
    if args.native_url:report['scope']=f'Native UxPlay HTTP URL callbacks through JNI/service/Media3 on API{actual_sdk} with synthetic direct MP4/HLS/AAC and FCUP reverse-channel HLS'
    if args.recording:report['scope']='Synthetic native H.264/ALAC through bounded capture/shared Matroska writer, actual local playback/export/delete; DE/AT negative gate; not physical mirroring'
    if args.download:report['scope']='Synthetic MP4/HLS/DASH remux, repeated periods/B frames, VP8/Vorbis and mixed-track codec conversion -> MP4 export/local playback/library/cancellation; DE/AT disabled; not physical or real HTTPS validation'
    if args.approval:report['scope']='Actual API17 native RTSP, FCast and DLNA admission and remote-focus UI; grants, refusal, timeout, lifecycle and background prompt; not PIN pairing or a physical sender test'
    if args.pin:report['scope']='Actual API17 native PIN/SRP, independent SHA1/SRP/AES-GCM/Ed25519/X25519 client, malformed input rejection, native UI, DNS-SD flags, background and stop; not a physical Apple sender or universal access-control certification'
    if args.castv2:report['scope']='Actual API17 TLS1.2 with the owned experimental identity, shared Cast V2 discovery/protobuf/media/approval and key persistence/recovery; synthetic sender, no Google certification or protected services'
    if args.https:report['scope']='Public HTTPS media playback, photo redirect and permitted MP4 export with default Android roots; owned untrusted/wrong-hostname rejection; not universal server or physical-device validation'
    if args.relay:report['scope']='Shared BZCAST02 relay transport on API17 with native AES-GCM and independent PBKDF2/AES-GCM host peers; both roles, malformed frames, admission, queue bounds and teardown; not service/UI/decoded media or physical interoperability'
    if args.hevc_transport:report['scope']=f'API{actual_sdk} authenticated local BZCAST02 sender, codec-switch/rejection and AVC recovery; synthetic HEVC input via eligible native session or capture sink, MKV/local playback/export/delete; not Apple sender negotiation or physical relay'
    if args.relay_app:report['scope']='Actual API17 relay Tools UI/service, decoded AVC Surface, timestamped PCM AudioTrack, native capture, native takeover, background/return and cleanup; synthetic local sender/receiver, not a physical multi-TV test'
    if display:report['display_init']=display
    def capture_native_view(source='legacy-metadata.b64',target='metadata-ui.png'):
        payload=base64.b64decode(adb('shell','run-as',args.package,'cat','files/'+source,timeout=30))
        if not payload.startswith(b'\x89PNG\r\n\x1a\n'):raise AssertionError('Native View render was not a valid PNG')
        (args.output/target).write_bytes(payload)
        from PIL import Image
        with Image.open(args.output/target) as frame:frame.verify()
        report['ui_render_sha256']=hashlib.sha256(payload).hexdigest()
        report['ui_render']=target+'; actual native View hierarchy drawn on the emulator, without Surface/video capture'
    def system_instrument(options):
        command=[args.adb,'-P',str(args.adb_server_port),'-s',args.serial,'shell','am','instrument','-w',*options,
            args.package+'.test/io.buzincast.legacy.LegacyGestureChecks']
        seen=[];keys={'pause':127,'play':126,'next':87,'previous':88,'toggle':85,'fast_forward':90,'rewind':89,'play_final':126,'recover_audio':85}
        with (args.output/'instrumentation.txt').open('wb') as output:
            process=subprocess.Popen(command,stdout=output,stderr=subprocess.STDOUT)
            try:
                deadline=time.monotonic()+240
                while process.poll() is None:
                    if time.monotonic()>deadline:raise TimeoutError('System media instrumentation timed out')
                    files=adb('shell','run-as',args.package,'ls','files')
                    if 'system-media-request' in files:
                        stage=adb('shell','run-as',args.package,'cat','files/system-media-request').strip()
                        if stage not in seen and stage in {*keys,'state','background_done','stopped'}:
                            if stage in keys:
                                if stage=='recover_audio':
                                    audio=adb('shell','dumpsys','audio')
                                    (args.output/'audio-before-explicit-recovery.txt').write_text(audio,encoding='utf-8')
                                adb('shell','input','keyevent',keys[stage])
                            elif stage=='background_done':
                                launch=adb('shell','am','start','-W','-f','0x10200000','-a','android.intent.action.MAIN','-c','android.intent.category.LAUNCHER',
                                    '-n',args.package+'/io.buzincast.legacy.LegacyActivity')
                                (args.output/'return-launch.txt').write_text(launch,encoding='utf-8')
                                (args.output/'return-window.txt').write_text(adb('shell','dumpsys','window'),encoding='utf-8')
                                adb('shell','rm','-f','/data/local/tmp/buzin-legacy-return.xml')
                                dump_result=adb('shell','uiautomator','dump','/data/local/tmp/buzin-legacy-return.xml')
                                (args.output/'return-dump.txt').write_text(dump_result,encoding='utf-8')
                                tree=adb('shell','cat','/data/local/tmp/buzin-legacy-return.xml')
                                (args.output/'return-ui.xml').write_text(tree,encoding='utf-8')
                                if not any(node.get('text')=='Test' for node in ET.fromstring(tree).iter('node')):
                                    raise AssertionError('Fresh audio metadata was not visible after returning from mirror mode')
                            elif stage in ('state','stopped'):
                                dump=adb('shell','dumpsys','audio')
                                (args.output/('audio-'+stage+'.txt')).write_text(dump,encoding='utf-8')
                                if stage=='state':
                                    clients=[line for line in dump.splitlines() if 'pi:' in line and args.package in line]
                                    if not clients or not any('-- client:' in line and '-- client: null' not in line for line in clients):
                                        raise AssertionError('Platform media button entry is not associated with a live remote control client')
                                elif args.package in dump:
                                    raise AssertionError('App retained audio focus or a platform client after receiver stop')
                                if stage=='stopped':
                                    def listening(sockets):
                                        return any(len(fields:=line.split())>3 and fields[1].endswith(':1B58') and fields[3]=='0A' for line in sockets.splitlines())
                                    until=time.monotonic()+10
                                    while listening(adb('shell','cat','/proc/net/tcp')):
                                        if time.monotonic()>until:raise AssertionError('RTSP listener did not finish stopping')
                                        time.sleep(.1)
                                    adb('shell','input','keyevent',126)
                                    time.sleep(.3)
                                    sockets=adb('shell','cat','/proc/net/tcp')
                                    (args.output/'stopped-tcp.txt').write_text(sockets,encoding='utf-8')
                                    if listening(sockets):
                                        raise AssertionError('Media Play resurrected the stopped RTSP receiver')
                            adb('shell','run-as',args.package,'mkdir','files/system-media-ack-'+stage)
                            seen.append(stage)
                    time.sleep(.2)
                if process.returncode!=0:raise AssertionError('System media instrumentation command failed')
            finally:
                if process.poll() is None:process.kill();process.wait(timeout=10)
        report['system_stages']=seen
        return (args.output/'instrumentation.txt').read_text(encoding='utf-8',errors='replace')
    installed=[]
    try:
        adb('shell','input','keyevent',82)
        for package,path in [(args.package,args.apk),(args.package+'.test',args.test_apk)]:
            result=adb('install','-r',path.resolve())
            if not re.search(r'(?m)^Success\s*$',result):raise AssertionError('APK installation failed: '+result.strip())
            installed.append(package)
        adb('shell','pm','clear',args.package)
        adb('logcat','-c')
        options=['-e','checks','download' if args.download else 'recording' if args.recording else 'native_url' if args.native_url else 'dlna' if args.dlna else 'fcast' if args.fcast else 'url' if args.url_service else 'system' if args.system_media else 'metadata' if args.metadata else 'controls'] if args.controls or args.url_service or args.fcast or args.dlna or args.native_url or args.recording or args.download else []
        if args.download_case_timeout is not None:options+=['-e','download_case_timeout',args.download_case_timeout]
        if args.orientation:options=['-e','checks','orientation']
        if args.advertisement:options=['-e','checks','advertisement']
        if args.media_settings:options=['-e','checks','media_settings']
        if args.discovery:options=['-e','checks','discovery']
        if args.approval:options=['-e','checks','approval']
        if args.castv2:options=['-e','checks','castv2']
        if args.https:options=['-e','checks','https']
        if args.relay_app:options=['-e','checks','relay_app']
        if args.hevc_transport:options=['-e','checks','hevc_transport']
        if args.relay:
            from legacy_relay_client import run_instrument
            result=run_instrument(args,adb)
        elif args.pin:
            from legacy_pin_client import run_instrument
            result=run_instrument(args,adb)
        elif args.castv2:
            from legacy_cast_client import run_instrument
            result=run_instrument(args,adb)
        else:result=system_instrument(options) if args.system_media else adb('shell','am','instrument','-w',*options,args.package+'.test/io.buzincast.legacy.LegacyGestureChecks',timeout=420 if args.advertisement else 300 if args.https or args.orientation or args.media_settings or args.hevc_transport else 180)
        (args.output/'instrumentation.txt').write_text(result,encoding='utf-8')
        if 'INSTRUMENTATION_RESULT: status=pass' not in result or 'INSTRUMENTATION_CODE: -1' not in result:
            print(result[-12000:],flush=True)
            raise AssertionError('Instrumentation did not pass; inspect instrumentation.txt')
        expected=('download=restricted_disabled' if args.package.endswith('deat.legacy.preview') else 'download=mp4_hls_dash_multiperiod_bframes_cancel_local_library') if args.download else ('recording=restricted_disabled' if args.package.endswith('deat.legacy.preview') else 'recording=native_h264_pcm_mkv_local_play_export_delete') if args.recording else 'native_url=native_http_play_info_rate_seek_stop_and_lifecycle' if args.native_url else 'dlna=shared_soap_playback_photos_and_lifecycle' if args.dlna else 'fcast=shared_transport_dns_txt_tcp_http_controls_and_lifecycle' if args.fcast else 'url_service=native_handoff_http_controls_error_recovery_and_cleanup' if args.url_service else 'controls=native_rtsp_mdns_http_touch_media_keys_and_sender_replacement' if args.controls else 'gestures=touch_and_dpad_across_receiver_restart'
        if args.orientation:
            from check_legacy_preview import APPEARANCE_CONFIGURATION_PROOF
            expected='orientation=rtsp_display_modes_live_orientation_same_native_receiver_and_surface'
            report['appearance_configuration']=instrumentation_value(result,'appearance_configuration',(APPEARANCE_CONFIGURATION_PROOF,))
        if args.advertisement:expected='advertisement=wire_dnssd_and_native_info_advertisement_restart_and_sender_settings'
        if args.media_settings:expected='media_settings=manual_resolution_fps_live_audio_buffer_and_preserved_surface_fullscreen_live_picture_fit_calibration_connected_idle_preview_real_stream_diagnostics_live_hardware_output_buffer_aligned_frame_pacing_effective_software_audio_api_gated_decoder_hints_focus_safe_calibration_local_hevc'
        if args.media_settings:
            report['hevc_preview']=hevc_preview_evidence(result,args.device_sdk)
            report['hevc_relay']=hevc_preview_evidence(result,args.device_sdk,'hevc_relay')
            if report['hevc_relay']!=report['hevc_preview']:
                raise AssertionError('Local and relay HEVC capability evidence disagree')
            from check_legacy_wire_settings import native_hevc_evidence, native_hevc_filenames
            valid_native=('unsupported_api',) if args.device_sdk<21 else ('decoded_native_main','unsupported_mode')
            report['hevc_native']=instrumentation_value(result,'hevc_native',valid_native)
            if report['hevc_native']=='decoded_native_main' and report['hevc_preview']!='decoded_cropped_main':
                raise AssertionError('Native HEVC output lacks local decoder evidence')
            for filename in native_hevc_filenames():
                payload=base64.b64decode(adb('shell','run-as',args.package,'cat',f'files/{filename}.b64').strip(),validate=True)
                (args.output/filename).write_bytes(payload)
            report['hevc_native_wire']=native_hevc_evidence(args.output,report['hevc_native'])
        if args.discovery:
            expected='discovery=usb_no_fallback_wire_listener_retirement_and_launch_policy'
            report['settings_permission']=instrumentation_value(result,'settings_permission',('android.permission.DUMP',))
            report['wifi_optional']=instrumentation_value(result,'wifi_optional',('installed_manifest_and_absent_service',))
        if args.approval:expected='approval=native_fcast_dlna_allow_deny_timeout_stop_background_and_protocol_grants'
        if args.pin:expected='pin=native_srp_proofs_ui_txt_background_disabled_and_stop'
        if args.castv2:expected='castv2=shared_tls12_dns_proto_media_approval_and_identity_lifecycle'
        if args.https:expected='https=public_media_export_photos_and_certificate_rejection'
        if args.relay:expected='relay=shared_channel_native_gcm_independent_peer_both_directions_and_bounds'
        if args.relay_app:expected='relay_app=tools_service_avc_pcm_surface_focus_native_capture_and_takeover'
        if args.hevc_transport:
            expected='hevc_scenario=authenticated_relay_codec_switch_avc_recovery_mkv_local_playback'
            report['hevc_transport']=hevc_preview_evidence(result,args.device_sdk,'hevc_transport')
            report['hevc_avc_recovery']=instrumentation_value(result,'hevc_avc_recovery',('pass',))
            restricted=args.package.endswith('deat.legacy.preview')
            recording='restricted_disabled' if restricted else ('recorded_cropped_main' if report['hevc_transport']=='decoded_cropped_main' else report['hevc_transport'])
            report['hevc_recording']=instrumentation_value(result,'hevc_recording',(recording,))
            paths=('native_session','synthetic_sink') if recording=='recorded_cropped_main' else (recording,)
            report['hevc_capture_path']=instrumentation_value(result,'hevc_capture_path',paths)
        if args.metadata:
            if 'INSTRUMENTATION_RESULT: '+expected not in result:
                raise AssertionError('Missing controls coverage during metadata scenario')
            expected='metadata=synthetic_native_worker_packets_artwork_progress_pause_ui_and_sender_cleanup'
        if 'INSTRUMENTATION_RESULT: '+expected not in result:raise AssertionError('Test APK did not run the requested scenario')
        report['instrumentation_result']=expected
        if args.recording and not args.package.endswith('deat.legacy.preview'):
            if 'INSTRUMENTATION_RESULT: audio_handoff=live_native_track_retired_local_play_native_pcm_restored' not in result:
                raise AssertionError('Missing native AudioTrack handoff evidence')
            report['recording_audio_handoff']='pass'
        if args.dlna:
            if 'INSTRUMENTATION_RESULT: dlna_position=paused_fractional_seek_relative_and_absolute_soap_position' not in result:
                raise AssertionError('Missing DLNA sender position evidence')
            report['dlna_position_runtime']='pass'
            if 'INSTRUMENTATION_RESULT: photo_safety=shared_heap_limits_redirect_validation_memory_only_cancelled_bitmap_recycled' not in result:
                raise AssertionError('Missing DLNA photo heap and cancellation evidence')
            report['photo_safety_runtime']='pass'
        if args.fcast:
            report['url_title']=instrumentation_value(result,'url_title',('fcast_embedded_title_and_untitled_replacement',))
            report['url_seek']=instrumentation_value(result,'url_seek',('paused_drag_dpad_clock_cancel_and_replacement',))
            report['url_options']=instrumentation_value(result,'url_options',('paused_speed_steps_presets_silence_and_replacement',))
            report['url_reveal']=instrumentation_value(result,'url_reveal',('hidden_until_ok_after_each_fcast_play',))
        if args.recording:
            action='restricted_disabled' if args.package.endswith('deat.legacy.preview') else 'armed_recording_stop_and_stale_action_retirement'
            report['recording_notification']=instrumentation_value(result,'recording_notification',(action,))
        if args.controls and not args.metadata and not args.system_media:
            if 'INSTRUMENTATION_RESULT: sender_volume=rtsp_android_stream_gain_toggle_dacp_feedback_and_mute_restore' not in result:
                raise AssertionError('Missing AirPlay sender volume scenario')
            report['sender_scan']=instrumentation_value(result,'sender_scan',('touch_dpad_cancel_sender_replacement',))
            report['volume_sliders']=instrumentation_value(result,'volume_sliders',('receiver_dpad_sender_feedback_touch_and_cancel',))
            report['sender_volume_runtime']='pass'
        if args.orientation or args.advertisement:
            from check_legacy_wire_settings import evidence, filenames, hevc_setting_states
            scenario='orientation' if args.orientation else 'advertisement'
            if args.advertisement:
                report['hevc_setting']=instrumentation_value(result,'hevc_setting',hevc_setting_states(args.device_sdk))
            for filename in filenames(scenario):
                payload=base64.b64decode(adb('shell','run-as',args.package,'cat',f'files/{filename}.b64').strip(),validate=True)
                (args.output/filename).write_bytes(payload)
            report['wire_settings']=evidence(args.output,scenario,report.get('hevc_setting'))
        if args.approval:capture_native_view('legacy-approval.b64','approval-ui.png')
        if args.pin:capture_native_view('legacy-pin.b64','pin-ui.png')
        if args.download and not args.package.endswith('deat.legacy.preview'):
            if 'INSTRUMENTATION_RESULT: download_conversion=codec_buffers_cropped_avc_aac_cancel_restart' not in result:raise AssertionError('Test APK did not exercise conversion cancellation/restart')
            if 'INSTRUMENTATION_RESULT: download_pcm=native_filter_channel_masks_chunking_and_bounds' not in result:raise AssertionError('Test APK did not exercise native PCM normalization')
            if 'INSTRUMENTATION_RESULT: download_priming=measured_delay_edits_tail_offsets_gaps_and_periods' not in result:raise AssertionError('Test APK did not exercise AAC presentation cases')
            report['download_conversion_cancel_restart']='pass'
            report['download_native_pcm_filter_and_bounds']='pass'
            report['download_aac_priming_presentation']='pass'
            artifacts=[]
            for index in range(15):
                payload=base64.b64decode(adb('shell','run-as',args.package,'cat',f'files/legacy-download-{index}.b64',timeout=30))
                if payload[4:8]!=b'ftyp':raise AssertionError('Download artifact was not MP4')
                path=args.output/f'synthetic-download-{index}.mp4';path.write_bytes(payload)
                record={'file':path.name,'sha256':hashlib.sha256(payload).hexdigest()}
                if args.ffmpeg:
                    decoded=subprocess.run([str(args.ffmpeg),'-hide_banner','-loglevel','error','-xerror','-i',str(path),'-map','0:v:0','-map','0:a:0','-f','null','-'],check=True,timeout=30,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
                    if decoded.stderr.strip():raise AssertionError('Independent decode/timestamp errors in '+path.name+': '+decoded.stderr.decode('utf-8','replace')[:1200])
                    record['independent_decode']='pass'
                    if index in (4,5,13):
                        original=Path(__file__).resolve().parents[1]/'fireos3-probe/src/main/assets/download_formats/bframes.mp4'
                        def frames(media):
                            result=subprocess.check_output([str(args.ffmpeg),'-hide_banner','-loglevel','error','-i',str(media),'-map','0:v:0','-fps_mode','passthrough','-f','framemd5','-'],timeout=30)
                            return [line.rsplit(b',',1)[-1].strip() for line in result.splitlines() if not line.startswith(b'#')]
                        expected_frames=frames(original);actual_frames=frames(path)
                        if actual_frames!=expected_frames or len(actual_frames)!=120:raise AssertionError('B-frame export changed decoded video frames')
                        record['decoded_frame_hashes']='120 identical to the source'
                    if index>=6:
                        name={6:'vp8-vorbis.webm',7:'avc-vorbis.mkv',8:'vp8-aac.mkv',9:'avc-vorbis-96k.mkv',10:'avc-vorbis-51.mkv',11:'movie.mp4',12:'avc-vorbis-gap.mkv',13:'bframes-vorbis.mkv',14:'avc-vorbis-offset.mkv'}[index]
                        original=Path(__file__).resolve().parents[1]/'fireos3-probe/src/main/assets/download_formats'/name
                        def rgb(media):
                            return subprocess.check_output([str(args.ffmpeg),'-hide_banner','-loglevel','error','-i',str(media),'-map','0:v:0','-fps_mode','passthrough','-pix_fmt','rgb24','-f','rawvideo','-'],timeout=30)
                        source_frames=rgb(original)*(2 if index==11 else 1);exported_frames=rgb(path)
                        if len(source_frames)!=160*90*120*3*(2 if index==11 else 1) or len(exported_frames)!=len(source_frames):raise AssertionError('Converted download changed its frame count/dimensions')
                        error=sum(abs(a-b) for a,b in zip(source_frames,exported_frames))/len(source_frames)
                        if error>10:raise AssertionError('Converted download has excessive pixel error: '+str(error))
                        record['converted_video_mean_absolute_error']=round(error,4)
                        if index in (6,7):
                            import array
                            pcm=array.array('h',subprocess.check_output([str(args.ffmpeg),'-hide_banner','-loglevel','error','-i',str(path),'-map','0:a:0','-ar','44100','-ac','2','-f','s16le','-'],timeout=30))
                            if not 7.8*44100*2<=len(pcm)<=8.3*44100*2 or max(map(abs,pcm),default=0)<1500:raise AssertionError('Converted Vorbis lost its tone/duration')
                            channel=pcm[4410:-4410:2];frequency=sum(a<=0<b for a,b in zip(channel,channel[1:]))*44100/len(channel)
                            if not 860<=frequency<=900:raise AssertionError('Converted audio changed its pitch: '+str(frequency))
                            record['converted_audio_tone_hz']=round(frequency,2)
                        if index in (9,10):
                            import array,math
                            def pcm(media,rate):
                                return array.array('h',subprocess.check_output([str(args.ffmpeg),'-hide_banner','-loglevel','error','-i',str(media),'-map','0:a:0','-ar',str(rate),'-ac','2','-f','s16le','-'],timeout=30))
                            sound=pcm(path,48000)
                            if not 7.8*48000*2<=len(sound)<=8.3*48000*2:raise AssertionError('Normalized audio duration changed')
                            def amplitude(samples,rate,channel,frequency,start,end):
                                window=samples[int(start*rate)*2+channel:int(end*rate)*2:2]
                                real=sum(value*math.cos(2*math.pi*frequency*i/rate) for i,value in enumerate(window))
                                imag=sum(value*math.sin(2*math.pi*frequency*i/rate) for i,value in enumerate(window))
                                return 2*math.hypot(real,imag)/(len(window)*32768)
                            if index==9:
                                source=pcm(original,96000)
                                high=amplitude(source,96000,0,30000,1,2)
                                left=amplitude(sound,48000,0,880,1,2);right=amplitude(sound,48000,1,1760,1,2)
                                alias=max(amplitude(sound,48000,ch,18000,1,2) for ch in (0,1))
                                if high<0.04 or min(left,right)<0.05 or alias>0.005:raise AssertionError('Resampling lost its wanted tone or aliased above-Nyquist audio')
                                if amplitude(sound,48000,1,880,1,2)>left/10 or amplitude(sound,48000,0,1760,1,2)>right/10:raise AssertionError('Resampling changed stereo routing')
                                record['resample_96k_to_48k']={'source_30k_amplitude':round(high,5),'alias_18k_amplitude':round(alias,5),'left_880':round(left,5),'right_1760':round(right,5)}
                            else:
                                levels=[]
                                for speaker,tone in enumerate((440,550,660,110,770,880)):
                                    left=amplitude(sound,48000,0,tone,speaker+.2,speaker+.8);right=amplitude(sound,48000,1,tone,speaker+.2,speaker+.8)
                                    if max(left,right)<0.025:raise AssertionError('Downmix dropped a speaker: '+str(speaker))
                                    if speaker in (0,4) and left<right*10 or speaker in (1,5) and right<left*10 or speaker in (2,3) and not 0.8<left/right<1.25:raise AssertionError('Downmix routed a speaker incorrectly: '+str(speaker))
                                    levels.append([round(left,5),round(right,5)])
                                loud=sound[7*48000*2:]
                                if not 10000<max(map(abs,loud),default=0)<32000:raise AssertionError('Correlated downmix clipped or lost gain')
                                record['downmix_51_speakers_and_normalized_gain']=levels
                if args.ffprobe:
                    probe=json.loads(subprocess.check_output([str(args.ffprobe),'-v','error','-count_packets','-show_streams','-show_format','-of','json',str(path)],timeout=30))
                    video=next((s for s in probe['streams'] if s.get('codec_type')=='video'),{})
                    audio=next((s for s in probe['streams'] if s.get('codec_type')=='audio'),{})
                    if video.get('codec_name')!='h264' or int(video.get('nb_read_packets',0))<100 or audio.get('codec_name')!='aac' or int(audio.get('nb_read_packets',0))<300:
                        raise AssertionError('Independent download codec/packet checks failed')
                    if index in (9,10) and (int(audio.get('sample_rate',0))!=48000 or audio.get('channels')!=2):raise AssertionError('Normalized AAC has the wrong sample rate/channel count')
                    record.update(video_packets=int(video['nb_read_packets']),aac_packets=int(audio['nb_read_packets']))
                    (args.output/f'ffprobe-{index}.json').write_text(json.dumps(probe,indent=2),encoding='utf-8')
                    if args.ffmpeg and index>=6 and index!=8:
                        from legacy_download_timing import check_audio_presentation
                        audio_source=original
                        if index==11:
                            fixture_root=Path(__file__).resolve().parents[1]/'fireos3-probe/src/main/assets/download_formats'
                            # Decode the actual DASH audio initialization and
                            # clusters independently. Its declared 8 s period
                            # contains a short source gap; the original WebM
                            # before DASH packaging is a different reference.
                            audio_source=args.output/'source-dash-period.webm'
                            audio_source.write_bytes((fixture_root/'prime-init-1.m4s').read_bytes()+b''.join((fixture_root/f'prime-chunk-1-{part}.m4s').read_bytes() for part in range(1,5)))
                        record['aac_presentation']=check_audio_presentation(path,audio_source,args.ffmpeg,args.ffprobe,repetitions=2 if index==11 else 1,gap=index==12)
                artifacts.append(record)
            report['download_artifacts']=artifacts
        if args.hevc_transport:
            path=args.output/'synthetic-hevc-recording.mkv'
            artifact_name='legacy-hevc-recording.b64'
            if report['hevc_recording']=='recorded_cropped_main':
                payload=base64.b64decode(adb('shell','run-as',args.package,'cat','files/'+artifact_name,timeout=30).strip(),validate=True)
                if not payload.startswith(bytes.fromhex('1a45dfa3')) or len(payload)>8*1024*1024:
                    raise AssertionError('Invalid HEVC recording artifact')
                path.write_bytes(payload)
                probe=json.loads(subprocess.check_output([str(args.ffprobe),'-v','error','-count_packets','-show_streams','-of','json',str(path)],timeout=30))
                video=next((stream for stream in probe['streams'] if stream.get('codec_type')=='video'),{})
                audio=next((stream for stream in probe['streams'] if stream.get('codec_type')=='audio'),{})
                if (video.get('codec_name'),video.get('width'),video.get('height'),int(video.get('nb_read_packets',0)))!=('hevc',322,242,60):
                    raise AssertionError('HEVC recording video track or packet count differs')
                if (audio.get('codec_name'),int(audio.get('sample_rate',0)),audio.get('channels'),int(audio.get('nb_read_packets',0)))!=('pcm_s16le',44100,2,60):
                    raise AssertionError('HEVC recording PCM track or packet count differs')
                subprocess.run([str(args.ffmpeg),'-hide_banner','-loglevel','error','-xerror','-i',str(path),'-map','0:v:0','-map','0:a:0','-f','null','-'],check=True,timeout=60,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
                (args.output/'hevc-ffprobe.json').write_text(json.dumps(probe,indent=2),encoding='utf-8')
                report['hevc_recording_check']={'video_codec':'hevc','width':322,'height':242,'video_packets':60,'audio_codec':'pcm_s16le','sample_rate':44100,'channels':2,'pcm_packets':60,'independent_decode':'pass','sha256':hashlib.sha256(payload).hexdigest()}
            elif artifact_name in adb('shell','run-as',args.package,'ls','files',timeout=30).split():
                raise AssertionError('An unavailable or restricted HEVC recording produced an artifact')
        if args.recording and not args.package.endswith('deat.legacy.preview'):
            payload=base64.b64decode(adb('shell','run-as',args.package,'cat','files/legacy-recording.b64',timeout=30))
            if not payload.startswith(bytes.fromhex('1a45dfa3')):raise AssertionError('Recording artifact was not Matroska')
            (args.output/'synthetic-recording.mkv').write_bytes(payload)
            report['recording_artifact']=f'synthetic-recording.mkv; native H.264/decoded PCM, API{actual_sdk} extractor and local player verified before deletion'
            report['recording_artifact_sha256']=hashlib.sha256(payload).hexdigest()
            if args.ffprobe:
                probe=json.loads(subprocess.check_output([str(args.ffprobe),'-v','error','-count_packets','-show_streams','-show_format','-of','json',str(args.output/'synthetic-recording.mkv')],timeout=30))
                video=next((s for s in probe['streams'] if s.get('codec_type')=='video'),{})
                audio=next((s for s in probe['streams'] if s.get('codec_type')=='audio'),{})
                if video.get('codec_name')!='h264' or int(video.get('nb_read_packets',0))<50 or audio.get('codec_name')!='pcm_s16le' or int(audio.get('nb_read_packets',0))<1:
                    raise AssertionError('Independent recording packet/codec checks failed')
                (args.output/'ffprobe.json').write_text(json.dumps(probe,indent=2),encoding='utf-8')
                report['independent_recording_check']={'video_packets':int(video['nb_read_packets']),'pcm_packets':int(audio['nb_read_packets'])}
        if args.native_url or args.url_service:
            report['url_instrumentation_sha256']=hashlib.sha256((args.output/'instrumentation.txt').read_bytes()).hexdigest()
        if args.native_url:
            instrumentation_value(result,'native_fcup',('reverse_upgrade_playlists_local_hls_playback_and_controls',))
            instrumentation_value(result,'native_url_audio',('active_track_parked_during_url_restored_on_stop',))
            instrumentation_value(result,'video_controls',('loading_audio_focus_remote_keys_taps_drag_timeout_and_wire_position',))
            instrumentation_value(result,'video_scale',('centered_fit_stretch_crop_original_pinch_reset_and_timeout',))
            report['native_fcup']='PTTH upgrade, real reverse /event requests, binary /action master/media playlists, local native HLS proxy, remote segments and playback controls'
        if args.url_service:
            instrumentation_value(result,'native_output',('same_receiver_rtsp_surface_gate_and_native_audio_takeover',))
            instrumentation_value(result,'url_selector',('paused_selection_focus_back_and_close',))
            instrumentation_value(result,'url_initial',('hidden_paused_and_media_pause_reveal',))
            report['native_output']='Same native receiver and RTSP listener during URL, retired native decoder/Surface before URL output, native ALAC takeover after URL close'
            instrumentation_value(result,'subtitles',('content_import_srt_vtt_pause_caption_disable_and_bounds',))
            report['external_subtitles']='ContentResolver SRT/BOM VTT import, actual text cues and native caption UI, paused position, disable, invalid UTF8/format/size/remote rejection, picker lifetime without background playback'
            instrumentation_value(result,'post_url_audio',('native_decode_focus_after_url_shutdown_in_same_process',))
            report['post_url_audio']='native ALAC decode, muted AudioTrack and focus recovery after URL playback in the same service/process'
        if args.metadata:
            report['track_progress']=instrumentation_value(result,'track_progress',('native_position_pause_resume_and_sender_reset',))
            report['track_placeholders']=instrumentation_value(result,'track_placeholders',('cover_before_tags_unknown_duration_and_hour_clock',))
            capture_native_view()
            report['metadata']='synthetic packets through native worker callbacks, artwork pixels/size, unsigned progress, pause, invalid packets and source cleanup'
        if args.system_media:
            if 'INSTRUMENTATION_RESULT: plain_audio=native_decode_focus_without_metadata_idle_permanent_loss_and_explicit_restart' not in result:
                raise AssertionError('Test APK did not run plain audio focus checks')
            report['plain_audio']='synthetic ALAC native decode and muted AudioTrack without metadata/identity; focus gain/duck/loss, idle focus release, permanent mute across idle/resume and explicit receiver restart'
            if 'INSTRUMENTATION_RESULT: system_media=platform_metadata_artwork_background_keys_and_cleanup' not in result:
                raise AssertionError('Test APK did not run system media checks')
            if 'INSTRUMENTATION_RESULT: mirror_modes=three_headless_native_packet_rtsp_teardown_metadata_and_focus_cycles' not in result:
                raise AssertionError('Test APK did not run mirror transition checks')
            report['mirror_modes']='three headless encoded-packet/native RTSP teardown cycles; metadata isolation, duck/transient/permanent audio focus without music commands, explicit Play focus recovery, fresh audio metadata, same native receiver; not decoded video or a real sender'
            report['system_media']='platform client metadata/artwork ownership, audio focus duck/loss/gain, real background media keys, launcher return, unregister and no RTSP resurrection after stop'
        report['status']='pass';report['download_lifecycle_or_restricted_gate' if args.download else 'recording_lifecycle_or_restricted_gate' if args.recording else 'native_http_url_callbacks_playback_lifecycle' if args.native_url else 'dlna_soap_photos_lifecycle' if args.dlna else 'fcast_transport_discovery_playback_lifecycle' if args.fcast else 'url_service_handoff_http_controls_recovery' if args.url_service else 'sender_control_native_dns_http_touch_keys' if args.controls else 'usb_no_fallback_wire_listener_retirement_and_launch_policy' if args.discovery else 'media_settings_runtime' if args.media_settings else 'advertisement_runtime' if args.advertisement else 'orientation_runtime' if args.orientation else 'touch_and_dpad_across_receiver_restart']='pass'
        if args.approval:
            report.pop('touch_and_dpad_across_receiver_restart',None)
            report['connection_approval_transports_ui_lifecycle']='pass'
        if args.pin:
            report.pop('touch_and_dpad_across_receiver_restart',None)
            report['pin_srp_crypto_ui_lifecycle']='pass'
            report['pin_malformed_setup_cases']=18
            report['pin_malformed_verify_cases']=13
            report['pin_valid_authentication_after_malformed_verify']='pass'
        if args.castv2:
            report.pop('touch_and_dpad_across_receiver_restart',None)
            report['castv2_tls_transport_playback_approval_identity']='pass'
            report['independent_tls']=json.loads((args.output/'host-tls.json').read_text(encoding='utf-8'))
        if args.hevc_transport:
            report.pop('touch_and_dpad_across_receiver_restart',None)
        if args.relay_app:
            report.pop('touch_and_dpad_across_receiver_restart',None)
            report['relay_ui_service_av_output_capture_and_arbitration']='pass'
            capture_native_view('legacy-relay-tools.b64','relay-tools.png')
            capture_native_view('legacy-relay-connect.b64','relay-connect.png')
            report['relay_ui_renders']=['relay-tools.png','relay-connect.png']
        if args.relay:
            report.pop('touch_and_dpad_across_receiver_restart',None)
            report['relay_shared_transport_and_native_cipher']='pass'
            report['independent_relay']=json.loads((args.output/'host-relay.json').read_text(encoding='utf-8'))
        if args.https:
            report.pop('touch_and_dpad_across_receiver_restart',None)
            if not args.package.endswith('deat.legacy.preview'):
                payload=base64.b64decode(adb('shell','run-as',args.package,'cat','files/legacy-https-export.b64',timeout=30).strip(),validate=True)
                if len(payload)>16*1024*1024 or payload[4:8]!=b'ftyp':raise AssertionError('Invalid HTTPS MP4 export')
                exported=args.output/'public-https-export.mp4';exported.write_bytes(payload)
                probe=json.loads(subprocess.check_output([str(args.ffprobe),'-v','error','-count_packets','-show_streams','-of','json',str(exported)],timeout=30))
                video=next((s for s in probe['streams'] if s.get('codec_type')=='video'),{})
                audio=next((s for s in probe['streams'] if s.get('codec_type')=='audio'),{})
                if video.get('codec_name')!='h264' or int(video.get('nb_read_packets',0))<100 or audio.get('codec_name')!='aac' or int(audio.get('nb_read_packets',0))<300:
                    raise AssertionError('Independent HTTPS export track/packet validation failed')
                subprocess.run([str(args.ffmpeg),'-hide_banner','-loglevel','error','-xerror','-i',str(exported),'-map','0:v:0','-map','0:a:0','-f','null','-'],check=True,timeout=60,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
                (args.output/'https-export-ffprobe.json').write_text(json.dumps(probe,indent=2),encoding='utf-8')
                report['https_export_independent_avc_aac_decode']='pass'
            report['public_https_media_and_certificate_policy']='pass'
    except Exception as error:
        report['status']='failed';report['error']=str(error)
        try:
            (args.output/'failure-logcat.txt').write_text(adb('logcat','-d',timeout=30),encoding='utf-8')
            report['failure_logcat']='failure-logcat.txt'
        except Exception as capture_error:report['failure_logcat_error']=type(capture_error).__name__
        raise
    finally:
        try:
            if args.hevc_transport and args.package in installed and not (args.output/'synthetic-hevc-recording.mkv').exists():
                try:
                    payload=base64.b64decode(adb('shell','run-as',args.package,'cat','files/legacy-hevc-recording.b64',timeout=30).strip(),validate=True)
                    if payload.startswith(bytes.fromhex('1a45dfa3')) and len(payload)<=8*1024*1024:
                        (args.output/'diagnostic-hevc-recording.mkv').write_bytes(payload)
                        report['diagnostic_hevc_recording']='diagnostic-hevc-recording.mkv'
                except Exception as diagnostic:
                    report['diagnostic_hevc_recording_error']=type(diagnostic).__name__
            if args.relay_app and args.package in installed:
                try:report['relay_app_diagnostic']=json.loads(adb('shell','run-as',args.package,'cat','files/legacy-relay-app.json',timeout=30))
                except Exception as diagnostic:report['relay_app_diagnostic_error']=type(diagnostic).__name__
            if args.https and args.package in installed:
                try:
                    report['https_probes']=json.loads(adb('shell','run-as',args.package,'cat','files/legacy-https.json',timeout=30))
                except Exception as diagnostic:
                    report['https_probe_error']=type(diagnostic).__name__
                    if report['status']=='pass':raise AssertionError('HTTPS evidence was not available') from diagnostic
            if args.download and not args.package.endswith('deat.legacy.preview') and args.package in installed and report.get('status')!='pass':
                try:
                    available=adb('shell','run-as',args.package,'ls','files',timeout=30).split()
                    artifacts=[]
                    for index in range(15):
                        if f'legacy-download-{index}.b64' not in available:continue
                        payload=base64.b64decode(adb('shell','run-as',args.package,'cat',f'files/legacy-download-{index}.b64',timeout=30))
                        if payload[4:8]==b'ftyp':
                            path=args.output/f'synthetic-download-{index}.mp4';path.write_bytes(payload);artifacts.append(path.name)
                    report['diagnostic_downloads']=artifacts
                except Exception as diagnostic:report['diagnostic_download_error']=type(diagnostic).__name__
            if args.recording and not args.package.endswith('deat.legacy.preview') and args.package in installed and not (args.output/'synthetic-recording.mkv').exists():
                try:
                    payload=base64.b64decode(adb('shell','run-as',args.package,'cat','files/legacy-recording.b64',timeout=30))
                    if payload.startswith(bytes.fromhex('1a45dfa3')):
                        (args.output/'synthetic-recording.mkv').write_bytes(payload)
                        report['diagnostic_recording']='synthetic-recording.mkv'
                except Exception as diagnostic:report['diagnostic_recording_error']=type(diagnostic).__name__
            if args.metadata and args.package in installed and 'ui_render' not in report:
                try:capture_native_view()
                except Exception as error:report['ui_render_error']=type(error).__name__
            if args.package in installed:adb('shell','am','force-stop',args.package)
            for package in reversed(installed):uninstall_verified(adb,package)
            if args.system_media:adb('shell','rm','-f','/data/local/tmp/buzin-legacy-return.xml')
            report['cleanup']='uninstalled'
        except Exception as error:
            report['status']='failed';report['cleanup_error']=str(error);raise
        finally:(args.output/'report.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
    print(json.dumps(report,indent=2))


if __name__=='__main__':main()
