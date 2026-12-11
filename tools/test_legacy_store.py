"""Black-box smoke of a signed Fire OS candidate on an isolated Android emulator.

This does not replace an Appstore/LAT license test on a physical Fire Stick.
The SDK is real; no license response is forged or treated as an authorization.
"""
import argparse
import hashlib
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import plistlib
import re
import shutil
import socket
import struct
import subprocess
import threading
import time
import uuid
import xml.etree.ElementTree as ET
from zipfile import ZipFile
from PIL import Image, ImageStat
from check_fireos_release import extract_signer_fingerprint


# The native receiver can wait up to ten seconds for the player inside POST /play.
DEFAULT_AIRPLAY_HTTP_TIMEOUT = 15


def verify_url_playback(port, fixture, on_playing=None, on_stopped=None, min_remaining_seconds=0, *,
                        http_timeout=DEFAULT_AIRPLAY_HTTP_TIMEOUT, pause_for_controls=False):
    media = fixture.read_bytes()
    requests = []
    webm = fixture.suffix.lower() == '.webm'
    media_path = '/sample.webm' if webm else '/sample.mp4'
    media_type = 'video/webm' if webm else 'video/mp4'

    class MediaHandler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_GET(self):
            if self.path != media_path:
                self.send_error(404)
                return
            byte_range = self.headers.get('Range')
            start, end = 0, len(media) - 1
            if byte_range:
                match = re.fullmatch(r'bytes=(\d+)-(\d*)', byte_range)
                if not match:
                    self.send_error(416)
                    return
                start = int(match[1])
                end = min(int(match[2]), end) if match[2] else end
                if start > end:
                    self.send_error(416)
                    return
            self.send_response(206 if byte_range else 200)
            self.send_header('Content-Type', media_type)
            self.send_header('Content-Length', str(end - start + 1))
            self.send_header('Accept-Ranges', 'bytes')
            if byte_range:
                self.send_header('Content-Range', f'bytes {start}-{end}/{len(media)}')
            self.end_headers()
            requests.append(self.path)
            self.wfile.write(media[start:end + 1])

    class AirPlayResponse(http.client.HTTPResponse):
        def begin(self):
            super().begin()
            if self._method == 'POST' and self.status == 200 and self.length is None:
                self.length = 0
                self.will_close = self.headers.get('Connection', '').lower() == 'close'

    session_id = str(uuid.uuid4())
    with ThreadingHTTPServer(('127.0.0.1', 0), MediaHandler) as server:
        worker = threading.Thread(target=server.serve_forever, daemon=True)
        worker.start()
        connection = http.client.HTTPConnection('127.0.0.1', port, timeout=http_timeout)
        connection.response_class = AirPlayResponse

        def request(method, path, body=b'', content_type='text/parameters'):
            try:
                connection.request(method, path, body, {
                    'X-Apple-Session-ID': session_id,
                    'Content-Type': content_type,
                })
                response = connection.getresponse()
                if response.status != 200:
                    raise AssertionError(f'AirPlay {path} returned HTTP {response.status}')
                return response.read()
            except TimeoutError as error:
                raise AssertionError(f'AirPlay {method} {path} timed out after {http_timeout}s') from error

        def playback_info():
            response = request('GET', '/playback-info')
            return plistlib.loads(response) if response else {}

        try:
            payload = plistlib.dumps({
                'uuid': session_id,
                'Content-Location': f'http://10.0.2.2:{server.server_port}{media_path}',
                'Start-Position-Seconds': 0.0,
            }, fmt=plistlib.FMT_BINARY)
            play_sent = time.monotonic()
            request('POST', '/play', payload, 'application/x-apple-binary-plist')
            play_response_seconds = time.monotonic() - play_sent
            deadline = time.monotonic() + 60
            while True:
                state = playback_info()
                if state.get('readyToPlay') and state.get('position', 0) > 1 and state.get('rate', 0) > 0:
                    break
                if time.monotonic() > deadline:
                    raise AssertionError(f'AirPlay video did not advance: {state}')
                time.sleep(.25)
            if not requests or state.get('duration', 0) < state['position']:
                raise AssertionError('AirPlay did not play the served video')
            if state['duration']-state['position'] < min_remaining_seconds:
                raise AssertionError(f'Use a fixture with at least {min_remaining_seconds} seconds '
                                     'of playback remaining for the UI check')
            if pause_for_controls:
                # A moving playhead can keep UI Automator from reaching idle on API 17.
                request('POST', '/rate?value=0')
                deadline = time.monotonic() + 20
                while True:
                    paused = playback_info()
                    if paused.get('readyToPlay') and paused.get('rate') == 0:
                        break
                    if time.monotonic() > deadline:
                        raise AssertionError('AirPlay video did not pause for the UI check')
                    time.sleep(.25)
            if on_playing is not None:
                on_playing()
            request('POST', '/stop')
            deadline = time.monotonic() + 15
            while playback_info().get('readyToPlay'):
                if time.monotonic() > deadline:
                    raise AssertionError('AirPlay player remained ready after /stop')
                time.sleep(.25)
            if on_stopped is not None:
                on_stopped()
            return {'status': 'pass', 'http_requests': len(requests), 'play_response_seconds': play_response_seconds,
                    'position_seconds': state['position'], 'duration_seconds': state['duration'],
                    'stop': 'pass'}
        finally:
            connection.close()
            server.shutdown()
            worker.join()


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk',required=True,type=Path)
    parser.add_argument('--public-key',required=True,type=Path)
    parser.add_argument('--adb',required=True)
    parser.add_argument('--adb-server-port',required=True,type=int)
    parser.add_argument('--adb-timeout', type=int, default=0,
                        help='Extend the minimum ADB timeout in seconds for slow emulators')
    parser.add_argument('--serial',required=True)
    parser.add_argument('--aapt',required=True)
    parser.add_argument('--apksigner-jar',required=True,type=Path)
    parser.add_argument('--output',required=True,type=Path)
    parser.add_argument('--target', choices=('legacy', 'compat', 'modern'), default='legacy')
    parser.add_argument('--device-sdk', type=int, help='Require this emulator API explicitly (e.g. 22 for the legacy APK on updated firmware)')
    parser.add_argument('--abi', choices=('armeabi-v7a', 'arm64-v8a', 'x86', 'x86_64'),
                        help='Select and verify the installed native ABI on a compatible emulator')
    parser.add_argument('--url-fixture', type=Path, help='Serve this local MP4 and verify AirPlay URL playback and stop')
    parser.add_argument('--airplay-http-timeout', type=int, default=DEFAULT_AIRPLAY_HTTP_TIMEOUT,
                        help='Socket timeout in seconds for AirPlay URL playback checks (default: %(default)s)')
    parser.add_argument('--relay-fixture', type=Path,
                        help='Verify the legacy relay-to-AirPlay handoff with a red 160x90 Annex B IDR and a green --url-fixture')
    parser.add_argument('--relay-burst-fixture', type=Path,
                        help='Verify recovery with a blue 160x90 Annex B IDR after a burst of red frames')
    parser.add_argument('--download-smoke', action='store_true',
                        help='Verify legacy download UI with a local WebM --url-fixture of about 40 seconds')
    parser.add_argument('--download-timeout', type=int, default=300,
                        help='Seconds to wait for the converted MP4 (default: %(default)s)')
    args=parser.parse_args()
    tcp_serial = re.fullmatch(r'127\.0\.0\.1:([0-9]{4})', args.serial)
    emulator_serial = re.fullmatch(r'emulator-([0-9]{4})', args.serial)
    console_port = int(emulator_serial[1]) if emulator_serial else 0
    if tcp_serial:
        console_port = int(tcp_serial[1]) - 1
    if not 5554 <= console_port <= 5682 or console_port % 2:
        parser.error('Use a local emulator serial such as emulator-5554 or 127.0.0.1:5555.')
    if not 1<=args.adb_server_port<=65535:parser.error('Invalid ADB server port.')
    if args.adb_timeout < 0:parser.error('ADB timeout cannot be negative.')
    if args.airplay_http_timeout < 1:parser.error('AirPlay HTTP timeout must be positive.')
    if args.download_timeout < 1:parser.error('Download timeout must be positive.')
    if args.relay_fixture and (args.target != 'legacy' or not args.url_fixture):
        parser.error('--relay-fixture requires the legacy target and a green --url-fixture')
    if args.relay_burst_fixture and not args.relay_fixture:
        parser.error('--relay-burst-fixture requires --relay-fixture')
    if args.download_smoke and (args.target != 'legacy' or args.relay_fixture
                                or not args.url_fixture or args.url_fixture.suffix.lower() != '.webm'):
        parser.error('--download-smoke requires the legacy target and a WebM --url-fixture')
    def adb(*command,timeout=60):
        return subprocess.check_output([args.adb,'-P',str(args.adb_server_port),'-s',args.serial,*map(str,command)],timeout=max(timeout,args.adb_timeout)).decode('utf-8','replace')
    min_sdk = {'legacy': 17, 'compat': 22, 'modern': 25}[args.target]
    expected_sdk = args.device_sdk if args.device_sdk is not None else (None if args.target == 'modern' else min_sdk)
    device_sdk = adb('shell','getprop','ro.build.version.sdk').strip()
    if (adb('shell','getprop','ro.kernel.qemu').strip()!='1' or not device_sdk.isdecimal()
            or int(device_sdk) < min_sdk or (expected_sdk is not None and int(device_sdk) != expected_sdk)):
        parser.error('Use an emulator matching the selected release target API.')
    if (args.relay_fixture and device_sdk == '17'
            and adb('shell', 'getprop', 'ro.kernel.qemu.gles').strip() == '0'):
        parser.error('The API17 relay video check needs GPU emulation. Start the classic ARM emulator with -gpu on.')
    if (adb('shell','getprop','persist.sys.language').strip() not in ('','en')
            or adb('shell','getprop','persist.sys.locale').strip().split('-')[0] not in ('','en')):
        parser.error('Use an English emulator for the black-box text assertions.')
    if args.abi and args.abi not in adb('shell','getprop','ro.product.cpu.abilist').strip().split(','):
        parser.error('The emulator does not expose the selected ABI.')
    badging=subprocess.check_output([args.aapt,'dump','badging',str(args.apk)],timeout=30).decode()
    package=re.search(r"package: name='([^']+)'",badging).group(1)
    if package not in ('com.buzincast.tv','com.buzincast.tv.deat') or f"sdkVersion:'{min_sdk}'" not in badging or 'application-debuggable' in badging:
        parser.error('Expected a non-debuggable store candidate for the selected target.')
    if args.target == 'legacy':
        # API17's am start does not support selecting an intent package with -p.
        launcher = re.search(r"launchable-activity: name='([^']+)'", badging)
        if launcher is None:parser.error('Missing legacy launcher activity.')
        launch_args = ('-n', package + '/' + launcher[1])
    else:
        # TV launchers query the MAIN/LEANBACK filter, then start the selected
        # component explicitly. An implicit am start matches DEFAULT filters.
        launch_args = ('-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.LEANBACK_LAUNCHER',
                       '-n', package + '/io.github.jqssun.airplay.TvLauncher')
    signature=subprocess.check_output(['java','-jar',str(args.apksigner_jar),'verify','--verbose','--print-certs','--min-sdk-version',str(min_sdk),'--max-sdk-version',device_sdk,str(args.apk)],timeout=60).decode()
    if 'CN=Android Debug' in signature or (min_sdk < 24 and 'Verified using v1 scheme (JAR signing): true' not in signature):
        raise AssertionError('Candidate must use the release identity and a compatible signature scheme.')
    with ZipFile(args.apk) as apk:
        if apk.testzip() is not None:raise AssertionError('Corrupt APK')
        if apk.read('assets/AppstoreAuthenticationKey.pem')!=args.public_key.read_bytes():
            raise AssertionError('The APK contains a different app public key.')
        required_abis = ('armeabi-v7a', 'x86') if args.target == 'legacy' else ('armeabi-v7a', 'arm64-v8a', 'x86_64')
        for abi in required_abis:
            if not any(name.startswith('lib/'+abi+'/') for name in apk.namelist()):raise AssertionError('Missing native ABI '+abi)
    args.output.mkdir(parents=True,exist_ok=True)
    certificate=extract_signer_fingerprint(signature)
    report={'status':'running','scope':'Release signature/key, R8 startup/native RTSP/UI on an Android emulator; Appstore licensing and physical ARM validation pending',
            'target':args.target,'device_sdk':int(device_sdk),
            'device_abi':adb('shell','getprop','ro.product.cpu.abi').strip(),
            'native_bridge':adb('shell','getprop','ro.dalvik.vm.native.bridge').strip(),
            'apk_sha256':hashlib.sha256(args.apk.read_bytes()).hexdigest(),'package':package,'signature':'pass','matching_public_key':'pass',
            'certificate_sha256':certificate}
    if min_sdk < 24:report['v1_signature']='pass'
    installed=False;forward=None
    def tree(save=True):
        for attempt in range(3):
            try:
                xml=adb('shell','rm -f /data/local/tmp/legacy-store-ui.xml && '
                        'uiautomator dump /data/local/tmp/legacy-store-ui.xml >/dev/null && '
                        'cat /data/local/tmp/legacy-store-ui.xml',timeout=30)
                state=ET.fromstring(xml)
                break
            except (subprocess.CalledProcessError,ET.ParseError) as error:
                if attempt==2:
                    raise AssertionError('Could not read a fresh release UI hierarchy') from error
                time.sleep(.8)
        if save:
            (args.output/'ui.xml').write_text(xml,encoding='utf-8')
        return state
    def click(text, state=None, attribute='text', require_enabled=False):
        if state is None:
            state=tree()
        for node in state.iter('node'):
            if node.get(attribute)==text and (not require_enabled or node.get('enabled')=='true'):
                bounds=list(map(int,re.findall(r'\d+',node.get('bounds',''))))
                if len(bounds)==4:
                    adb('shell','input','tap',(bounds[0]+bounds[2])//2,(bounds[1]+bounds[3])//2);return
        raise AssertionError('Missing visible release control: '+text)

    def activate(label, active, error, attribute='text'):
        state=tree()
        for _ in range(3):
            if active(state):
                return state
            if any(node.get(attribute)==label and node.get('enabled')=='true' for node in state.iter('node')):
                click(label,state,attribute,require_enabled=True)
            time.sleep(.8)
            state=tree()
        if not active(state):
            raise AssertionError(error)
        return state

    def select_tab(label):
        # Compose puts selection on the tab and its label on a child.
        def selected(state):
            return any(node.get('selected')=='true' and
                       any(child.get('text')==label for child in node.iter('node'))
                       for node in state.iter('node'))

        return activate(label,selected,'Active menu selection missing in release: '+label)

    def screenshot(name, solid_color=False):
        adb('shell','screencap','-p','/data/local/tmp/legacy-store.png')
        adb('pull','/data/local/tmp/legacy-store.png',args.output/name)
        if not (args.output/name).read_bytes().startswith(b'\x89PNG\r\n\x1a\n'):raise AssertionError('Invalid release screenshot')
        def blank():
            with Image.open(args.output/name) as picture:
                stats=ImageStat.Stat(picture.convert('RGB'))
                return max(stats.stddev)<4 and (not solid_color or max(stats.mean)<32)
        backend='adb'
        if blank():
            # Some API17 guest framebuffer readers return black even while the
            # emulator compositor renders correctly. Read that same display via
            # the documented emulator console, without re-rendering app Views.
            directory=(args.output/'framebuffer'/Path(name).stem).resolve();directory.mkdir(parents=True,exist_ok=True)
            before=set(directory.glob('*.png'))
            with socket.create_connection(('127.0.0.1', console_port), timeout=10) as console:
                def response():
                    data=b''
                    while b'OK\r' not in data and b'KO:' not in data:
                        part=console.recv(8192)
                        if not part or len(data)>65536:raise AssertionError('Invalid emulator console response')
                        data+=part
                    return data
                if b'Authentication required' in response():
                    token=(Path.home()/'.emulator_console_auth_token').read_bytes().strip()
                    if b'\n' in token or b'\r' in token:raise AssertionError('Invalid local emulator console token')
                    console.sendall(b'auth '+token+b'\n')
                    if b'KO:' in response():raise AssertionError('Emulator console authentication failed')
                console.sendall(('screenrecord screenshot '+directory.as_posix()+'\n').encode())
                if b'KO:' in response():raise AssertionError('Emulator framebuffer capture failed')
            frames=set(directory.glob('*.png'))-before
            if len(frames)!=1:raise AssertionError('Missing or ambiguous emulator framebuffer capture')
            shutil.copyfile(frames.pop(),args.output/name);backend='emulator console framebuffer'
        with Image.open(args.output/name) as picture:
            if picture.size!=(1280,720):raise AssertionError('Use a 1280x720 emulator for the release UI check')
        if blank():raise AssertionError('Blank release screenshot; check emulator graphics and unlock state')
        report.setdefault('screenshots',{})[name]=backend

    def assert_video_color(name, channel, timeout=15):
        deadline=time.monotonic()+timeout
        while True:
            screenshot(name, solid_color=True)
            with Image.open(args.output/name) as picture:
                x,y=picture.width//2,picture.height//2
                rgb=ImageStat.Stat(picture.convert('RGB').crop((x-32,y-32,x+32,y+32))).mean
            if rgb[channel]>160 and max(value for i,value in enumerate(rgb) if i!=channel)<96:
                return
            if time.monotonic()>deadline:
                raise AssertionError(f'Expected fixture frame in {name}; observed center RGB {rgb}')
            time.sleep(.2)

    def verify_download():
        regional=package.endswith('.deat')

        def visible(state,label):
            return any(node.get('content-desc')==label for node in state.iter('node'))

        def on_playing():
            if regional:
                state=tree()
                if not visible(state,'Play/Pause'):
                    raise AssertionError('Release playback controls are absent')
                if visible(state,'Download video') or visible(state,'Cancel download'):
                    raise AssertionError('DE/AT exposed its download control during playback')
                screenshot('download-restricted.png')
            else:
                activate('Download video',lambda state:visible(state,'Cancel download'),
                         'Release download did not start','content-desc')

        def on_stopped():
            if regional:
                report['download_smoke']='control hidden during playback'
                return

            select_tab('Tools')
            deadline=time.monotonic()+args.download_timeout
            remaining_swipes=5
            while time.monotonic()<deadline:
                state=tree()
                for node in state.iter('node'):
                    label=node.get('text','')
                    if re.fullmatch(r'Saved to Buzin-[A-Za-z0-9-]+\.mp4',label):
                        screenshot('download-saved.png')
                        report['download_smoke']='WebM converted and published as MP4'
                        return
                    if label=='Download failed':
                        raise AssertionError('Release WebM download failed')
                if remaining_swipes:
                    scroll=next((node for node in state.iter('node')
                                 if node.get('class')=='android.widget.ScrollView'),None)
                    if scroll is None:
                        raise AssertionError('Release Tools scroll area is missing')
                    left,top,right,bottom=map(int,re.findall(r'\d+',scroll.get('bounds','')))
                    x=(left+right)//2
                    height=bottom-top
                    adb('shell','input','swipe',x,top+height*4//5,x,top+height//5)
                    remaining_swipes-=1
                time.sleep(1)
            raise AssertionError('Release WebM export did not appear in Tools')

        return verify_url_playback(int(forward),args.url_fixture,on_playing,on_stopped,
                                   min_remaining_seconds=20,http_timeout=args.airplay_http_timeout,
                                   pause_for_controls=True)

    def verify_relay_handoff():
        from legacy_relay_client import client, closed

        red=args.relay_fixture.read_bytes()
        blue=args.relay_burst_fixture.read_bytes() if args.relay_burst_fixture else None
        if not red or len(red)>4*1024*1024 or (blue is not None and not 0<len(blue)<=4*1024*1024):
            raise AssertionError('Invalid AVC fixture size')
        select_tab('Tools')
        click('Receive on this TV')
        deadline=time.monotonic()+30
        pairing=None
        while pairing is None:
            for node in tree(save=False).iter('node'):
                pairing=re.fullmatch(r'Port: (\d+)\s+•\s+Code: ([A-Z0-9]{12})',node.get('text',''))
                if pairing:
                    break
            if pairing is None and time.monotonic()>deadline:
                raise AssertionError('Relay did not open its pairing listener')
        relay_port=adb('forward','tcp:0','tcp:'+pairing[1]).strip()
        try:
            with socket.create_connection(('127.0.0.1',int(relay_port)),timeout=20) as peer:
                channel=client(peer,pairing[2])
                pts=1_000_000_000

                def render(frame, name, color, burst_frame=None):
                    stop=threading.Event()

                    def stream():
                        nonlocal pts
                        try:
                            if burst_frame is not None:
                                packet=burst_frame
                                for _ in range(96):
                                    channel.send(struct.pack('>Bqii?i',1,pts,160,90,False,len(packet))+packet)
                                    pts+=33_333_333
                            while not stop.is_set():
                                channel.send(struct.pack('>Bqii?i',1,pts,160,90,False,len(frame))+frame)
                                pts+=500_000_000
                                stop.wait(.5)
                        except OSError:
                            return

                    sender=threading.Thread(target=stream,daemon=True)
                    sender.start()
                    try:
                        assert_video_color(name,color,timeout=45 if burst_frame is not None or args.adb_timeout else 15)
                    finally:
                        stop.set()
                        sender.join()

                render(red,'relay-red.png',0)
                frames=['relay-red.png']
                if blue is not None:
                    render(blue,'relay-blue.png',2,burst_frame=red)
                    frames.append('relay-blue.png')

                def verify_transition():
                    closed(peer)
                    assert_video_color('airplay-green.png',1)

                playback=verify_url_playback(int(forward),args.url_fixture,verify_transition,
                                             http_timeout=args.airplay_http_timeout)
                frames.append('airplay-green.png')
                report['relay_handoff']={'status':'pass','relay_disconnected':'pass','decoded_frames':frames}
                return playback
        finally:
            adb('forward','--remove','tcp:'+relay_port)

    try:
        if re.search(r'^package:'+re.escape(package)+r'\s*$',adb('shell','pm','list','packages',package),re.M):
            raise AssertionError('Store package already installed in this emulator; do not overwrite it implicitly.')
        install_abi = ('--abi', args.abi) if args.abi else ()
        install=adb('install',*install_abi,args.apk,timeout=120)
        if 'Success' not in install:raise AssertionError('Release install failed: '+install)
        installed=True
        if args.abi:
            package_info = adb('shell','dumpsys','package',package)
            if not re.search(r'^\s*primaryCpuAbi='+re.escape(args.abi)+r'\s*$', package_info, re.M):
                raise AssertionError('Installed native ABI differs from the requested ABI')
            report['installed_abi'] = args.abi
        adb('shell','input','keyevent','82');adb('logcat','-c')
        launch=adb('shell','am','start','-W',*launch_args)
        slow_launch = bool(args.adb_timeout and 'Status: timeout' in launch)
        if 'Error:' in launch or ('Status: ok' not in launch and not slow_launch):
            raise AssertionError('Release launch failed: '+launch)
        if slow_launch:
            deadline = time.monotonic() + 90
            while not re.search(r'(?m)(?:mResumedActivity|mFocusedActivity)[^\n]*' +
                                re.escape(launch_args[-1]), adb('shell', 'dumpsys', 'activity', 'activities')):
                if time.monotonic() > deadline:
                    raise AssertionError('Timed-out launch never resumed the release activity')
                time.sleep(1)
            report['launch'] = 'activity resumed after Android launch timeout'
        forward=adb('forward','tcp:0','tcp:7000').strip();deadline=time.monotonic()+30
        while True:
            try:
                with socket.create_connection(('127.0.0.1',int(forward)),timeout=2) as connection:
                    connection.sendall(b'OPTIONS * RTSP/1.0\r\nCSeq: 1\r\n\r\n')
                    with connection.makefile('rb') as stream:
                        response=stream.readline(1024)
                if not response:
                    raise ConnectionError('Forwarded socket closed before the receiver was ready')
                if not response.startswith(b'RTSP/1.0 200 '):
                    raise AssertionError(f'Native release RTSP returned {response[:100]!r} to OPTIONS')
                break
            except OSError:
                if time.monotonic()>deadline:raise AssertionError('Native receiver did not start in the minified release')
                time.sleep(.2)
        report['native_rtsp']='pass';time.sleep(2)
        screenshot('home.png')
        for label,filename in (('Tools','tools.png'),('Settings','settings.png'),('Overview','overview.png')):
            state=select_tab(label)
            if label == 'Tools':
                labels = {node.get('text') for node in state.iter('node')}
                recording_controls = {'Record mirroring', 'Prepare recording', 'Local recordings'}
                regional = package.endswith('.deat')
                if regional and labels & (recording_controls | {'Downloaded videos'}):
                    raise AssertionError('DE/AT release exposes recording or download controls in Tools')
                if not regional and 'Prepare recording' not in labels:
                    raise AssertionError('General release is missing the recording action in Tools')
                report['tools_edition_ui'] = 'regional controls hidden' if regional else 'recording action shown'
            screenshot(filename)
        def about_visible(state):
            return any(node.get('text')=='Close' for node in state.iter('node'))

        state=activate('About BuzinCast',about_visible,'Release About dialog did not open')
        if not any('Buzin Solutions LTDA' in node.get('text','') for node in state.iter('node')):raise AssertionError('Release About footer missing')
        screenshot('about.png')
        activate('Close',lambda state:not about_visible(state),'Release About dialog did not close')
        report['release_ui']='home, tools, settings, persistent menu and About pass'
        ps_args = ('ps', '-A') if int(device_sdk) >= 26 else ('ps',)
        app_pids = set()
        for line in adb('shell', *ps_args).splitlines():
            columns = line.split()
            if len(columns) > 2 and columns[1].isdecimal() and (columns[-1] == package or columns[-1].startswith(package + ':')):
                app_pids.add(columns[1])
        if not app_pids:
            raise AssertionError('The release process stopped during the startup test')
        logs=adb('logcat','-v','threadtime','-d');(args.output/'logcat.txt').write_text(logs,encoding='utf-8')
        app_logs=[]
        for line in logs.splitlines():
            entry = re.match(r'^\S+\s+\S+\s+(\d+)\s+\d+\s', line)
            if entry and entry[1] in app_pids:
                app_logs.append(line)
        (args.output/'app-logcat.txt').write_text('\n'.join(app_logs)+'\n',encoding='utf-8')
        release_markers = ('FATAL EXCEPTION','UnsatisfiedLinkError','VerifyError','NoSuchMethodError','NoClassDefFoundError')
        app_crashed = re.search(r'\bProcess: '+re.escape(package)+r'(?::[^,]+)?, PID:', logs)
        if app_crashed or any(marker in line for marker in release_markers for line in app_logs):
            raise AssertionError('Release runtime/linkage failure; inspect app-logcat.txt and logcat.txt')
        if not any('AppstoreBilling' in line for line in app_logs):
            raise AssertionError('No evidence of the actual Appstore initializer')
        report['appstore_sdk']='initializer observed; no Appstore client/license grant in this emulator'
        if args.relay_fixture:
            report['airplay_url'] = verify_relay_handoff()
        elif args.download_smoke:
            report['airplay_url'] = verify_download()
        elif args.url_fixture:
            report['airplay_url'] = verify_url_playback(int(forward), args.url_fixture,
                                                        http_timeout=args.airplay_http_timeout)
        report['status']='pass'
    except BaseException as error:
        report.update(status='failed',error=str(error));raise
    finally:
        cleanup_errors=[]
        if installed:
            try:(args.output/'logcat.txt').write_text(adb('logcat','-v','threadtime','-d'),encoding='utf-8')
            except (OSError,subprocess.SubprocessError) as error:cleanup_errors.append('logcat: '+str(error))
        if forward:
            try:adb('forward','--remove','tcp:'+forward)
            except (OSError,subprocess.SubprocessError) as error:cleanup_errors.append('forward: '+str(error))
        if installed:
            try:
                cleanup=adb('uninstall',package)
                if 'Success' not in cleanup:raise AssertionError('Release uninstall failed: '+cleanup)
                report['cleanup']='uninstalled'
            except (OSError,subprocess.SubprocessError,AssertionError) as error:cleanup_errors.append('uninstall: '+str(error))
        try:adb('shell','rm','-f','/data/local/tmp/legacy-store.png','/data/local/tmp/legacy-store-ui.xml')
        except (OSError,subprocess.SubprocessError) as error:cleanup_errors.append('temporary files: '+str(error))
        if cleanup_errors:report.update(status='failed',cleanup_errors=cleanup_errors)
        (args.output/'report.json').write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8')
        print(json.dumps(report,indent=2))
        if cleanup_errors:raise AssertionError('Release test cleanup incomplete; inspect report.json')


if __name__=='__main__':main()
