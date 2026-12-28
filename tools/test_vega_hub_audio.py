#!/usr/bin/env python3
"""Check paired music and mirror audio on one isolated VVD hub listener.

Run with Python cryptography and a local Kepler Appium server with response
logging disabled. UI text and pairing material stay in memory. This tests
RTSP negotiation and metadata. The separate MSSE probes exercise media packets.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import json
import os
from pathlib import Path
import plistlib
import re
import struct
import subprocess
import time
from urllib.request import ProxyHandler, Request, build_opener
import xml.etree.ElementTree as ET

from test_vega_airplay_audio import txt_fields
from test_vega_touch import center
from vega_receiver_navigation import open_receiver

PORT = '/data/airplay-video-port.json'
AUDIO = '/data/airplay-audio-state.json'
VIDEO = '/data/airplay-video-state.json'
TOOLKIT = '/tmp/automation-toolkit.enable'
PLIST = 'application/x-apple-binary-plist'
DEFAULT_ADVERTISEMENT = 23  # URL video, mirroring, music and AAC.


class CheckFailed(Exception):
    """Only fixed diagnostics may be written to the report."""


def temporary_preference(cleanup, app, name, value=None):
    """Clear a setting to test its actual default, or set an integer temporarily."""
    path = '/data/' + name

    def snapshot():
        return app(f'if test -f {path}; then printf Y; cat {path}; else printf N; fi')

    saved = snapshot()
    if saved != 'N' and not saved.startswith('Y'):
        raise CheckFailed('Could not preserve receiver preferences')

    def restore():
        if saved == 'N':
            app('rm', '-f', path)
        else:
            app(f'cat > {path}', data=saved[1:].encode())
        if snapshot() != saved:
            raise CheckFailed('Could not restore receiver preferences')

    cleanup.callback(restore)
    if value is None:
        app('rm', '-f', path)
    else:
        app(f'printf {value} > {path}')
    return saved == 'Y1'


def wait_for(read, matches, description, timeout=12):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            value = read()
            if matches(value):
                return value
        except (json.JSONDecodeError, ET.ParseError):
            pass  # The observation may still be in progress.
        time.sleep(0.15)
    raise CheckFailed(f'Timed out waiting for {description}')


def rtsp(peer, method, body=b'', content_type='text/parameters', path='/audio', expected=200, controls=False):
    """Continue on the authenticated Client's socket and buffered reader."""
    if isinstance(body, dict):
        body = plistlib.dumps(body, fmt=plistlib.FMT_BINARY)
        content_type = PLIST
    peer.sequence += 1
    headers = 'DACP-ID: AABBCCDDEEFF0011\r\nActive-Remote: 742300\r\n' if controls else ''
    if content_type:
        headers += f'Content-Type: {content_type}\r\n'
    peer.socket.sendall(
        (f'{method} rtsp://127.0.0.1{path} RTSP/1.0\r\nCSeq: {peer.sequence}\r\n'
         f'{headers}Content-Length: {len(body)}\r\n\r\n').encode() + body)
    if not peer.stream.readline(4096).startswith(f'RTSP/1.0 {expected} '.encode()):
        raise CheckFailed(f'Unexpected response to {method}')
    length = 0
    for _ in range(64):
        line = peer.stream.readline(4096)
        if line == b'\r\n':
            break
        if not line or not line.endswith(b'\r\n'):
            raise CheckFailed('Truncated RTSP response headers')
        name, value = line.split(b':', 1)
        if name.lower() == b'content-length':
            length = int(value)
    else:
        raise CheckFailed('Excessive RTSP response headers')
    if not 0 <= length <= 16384:
        raise CheckFailed('Invalid RTSP response size')
    data = peer.stream.read(length)
    if len(data) != length:
        raise CheckFailed('Truncated RTSP response body')
    return data


def check_discovery(peer, advertisement=DEFAULT_ADVERTISEMENT):
    """Read both TXT records even if RAOP publication is off. Retain no identity data."""
    records = {}
    for key in ('txtRAOP', 'txtAirPlay'):
        response = rtsp(peer, 'GET', {'qualifier': [key]}, path='/info')
        records[key] = txt_fields(plistlib.loads(response)[key])
    audio, video = records['txtRAOP'], records['txtAirPlay']
    codecs = {8: '1', 16: '2,3', 24: '1,2,3'}[advertisement & 24]
    if (audio.get('md') != '0,1,2' or audio.get('cn') != codecs or
            audio.get('pw') != 'true' or video.get('pw') != 'true' or
            not audio.get('pk') or audio['pk'] != video.get('pk') or
            not audio.get('ft') or audio['ft'] != video.get('features')):
        raise CheckFailed('Missing combined AirPlay and RAOP identity, PIN or capabilities')
    low, high = (int(word, 16) for word in audio['ft'].split(','))
    features = low | (high << 32)
    if (not (0 <= low < 2**32 and 0 <= high < 2**32) or
            plistlib.loads(rtsp(peer, 'GET', path='/info', content_type=None)).get('features') != features):
        raise CheckFailed('AirPlay feature words disagree with /info')
    required = sum(1 << bit for bit in (15, 16, 17, 19, 20, 21))
    if features & required != required:
        raise CheckFailed('Missing combined receiver metadata or audio features')
    for bit, flag in ((0, 1), (4, 1), (7, 2), (9, 4)):
        if bool(features & (1 << bit)) != bool(advertisement & flag):
            raise CheckFailed(f'Unexpected AirPlay feature bit {bit}')
    hevc = bool(features & (1 << 42))
    if hevc and not advertisement & 2:
        raise CheckFailed('HEVC advertised while mirroring is disabled')
    rtsp(peer, 'SETUP', expected=470)
    return hevc


def pair(peer, texts):
    if peer.request('/pair-pin-start')[0] != 200:
        raise CheckFailed('Pairing did not start')
    # Allow the UI to refresh after another connection used this listener.
    time.sleep(0.3)

    def displayed_pin():
        for label in texts():
            match = re.fullmatch(r'PIN\s*([0-9]{4})', label.strip())
            if match:
                return match[1]

    pin = wait_for(displayed_pin, bool, 'the on-screen pairing prompt')
    step = 'setup'
    try:
        proof = peer.prove(pin)
        step = 'confirmation'
        peer.finish(proof, pin)
    except AssertionError as error:
        # Report the failing stage without copying exception text or any
        # pairing material from the client into logs or test artifacts.
        category = {
            'Native PIN request did not return an HTTP/RTSP response': 'missing response',
            'Invalid native PIN response headers': 'invalid headers',
            'Truncated native PIN response': 'incomplete response',
            'SRP setup was rejected': 'setup rejected',
            'Native SRP server proof did not verify': 'verification failed',
            'Valid PIN setup confirmation failed': 'confirmation rejected',
            'PIN-authenticated peer did not reach pair verification': 'verification unavailable',
        }.get(str(error), 'client check failed')
        raise CheckFailed(f'Pairing {step} failed ({category})') from None
    finally:
        del pin


def start_stream(peer, texts, using_screen, controls=False):
    pair(peer, texts)
    # Match the existing synthetic DACP control fixture. No media is encrypted
    # or transmitted with these placeholder fields.
    rtsp(peer, 'SETUP', {'ekey': bytes(72), 'eiv': bytes(16), 'timingPort': 52001}, controls=controls)
    # Use advertised AAC-LC for music. Keep covering ALAC reception during
    # mirroring even when it is absent from the default advertisement.
    codec, samples = (2, 352) if using_screen else (4, 1024)
    audio = {'type': 96, 'ct': codec, 'spf': samples, 'controlPort': 52002,
             'usingScreen': using_screen, 'isMedia': not using_screen}
    stream, = plistlib.loads(rtsp(peer, 'SETUP', {'streams': [audio]}))['streams']
    if stream.get('type') != 96 or not all(0 < stream.get(key, 0) <= 65535 for key in ('controlPort', 'dataPort')):
        raise CheckFailed('Audio transport did not start')
    rtsp(peer, 'RECORD')


def send_track(peer, title):
    def field(tag, data):
        return tag + struct.pack('>I', len(data)) + data
    body = field(b'mlit', field(b'minm', title.encode()) + field(b'asar', b'VVD Artist'))
    rtsp(peer, 'SET_PARAMETER', body, 'application/x-dmap-tagged')


def check_volume(peer, observe, expected, read, shell, screen, checks):
    def track(kind, percent):
        def locate():
            root = screen()
            if root is None:
                return None
            node = root.find(f".//*[@test_id='airplay-{kind}-volume']")
            if node is None:
                return None
            if min(int(node.get(key, 0)) for key in ('width', 'height')) <= 0:
                return None
            label = f'{percent}%'
            if label in node.attrib.values() or any((item.text or '').strip() == label for item in root.iter('text')):
                return node.attrib
        return wait_for(locate, bool, f'the {kind} slider at {percent}%')

    def point(bar, percent):
        x = int(bar['x']) + round(int(bar['width']) * percent / 100)
        return str(x), str(center(bar)[1])

    def no_extra_commands():
        if observe() != expected:
            raise CheckFailed('Unexpected or repeated volume command')

    def settled(gain, db, description, failed=False):
        state = wait_for(lambda: read(AUDIO), lambda s:
                         s.get('musicActive') is True and s.get('remoteReady') is True and
                         s.get('remoteTarget') == -1 and s.get('remoteFailed') is failed and
                         s.get('volumeDb') == db and abs(s.get('playbackGain', -1) - gain / 100) < 0.015,
                         description, timeout=6)
        no_extra_commands()
        return round(state['playbackGain'] * 100)

    settled(100, -18, 'initial local gain and sender level')
    track('sender', 40)
    local = track('playback', 100)
    shell('inputd-cli', 'swipe', *point(local, 90), *point(local, 50))
    level = settled(50, -18, 'local gain after drag')
    # Touch release focuses the track. Exercise the D-pad independently of
    # the gesture and wait for each confirmed value before the next press.
    track('playback', level)
    shell('inputd-cli', 'button_press', 'KEY_LEFT')
    lower = settled(level - 5, -18, 'local gain after Left')
    track('playback', lower)
    shell('inputd-cli', 'button_press', 'KEY_RIGHT')
    settled(level, -18, 'local gain after Right')
    track('playback', level)
    no_extra_commands()
    checks['localVolumeDragAndKeys'] = True

    def adjust(current, target, feedback):
        position = point(track('sender', current), target)
        no_extra_commands()
        # The sender drive waits 800 ms for each RTSP level. Monitor the probe
        # while inputd-cli returns, with no UI or shell polls between steps.
        with ThreadPoolExecutor(max_workers=1) as pool:
            touch = pool.submit(shell, 'inputd-cli', 'touch', *position, 'short')
            for db in feedback:
                expected.append(b'volumeup 742300' if target > current else b'volumedown 742300')
                deadline = time.monotonic() + 3
                while observe() != expected:
                    if time.monotonic() >= deadline:
                        raise CheckFailed('Missing or unexpected sender volume step')
                    time.sleep(0.01)
                if db is not None:
                    # HTTP success alone must not trigger a second command.
                    time.sleep(0.08)
                    no_extra_commands()
                    rtsp(peer, 'SET_PARAMETER', f'volume: {db:.6f}\r\n'.encode())
            touch.result()
        final = current if feedback[-1] is None else target
        db = -30 + final * 0.3
        settled(level, db, f'sender volume at {final}%', failed=feedback[-1] is None)
        wait_for(lambda: read(VIDEO), lambda s: s.get('volumeDb') == db, 'shared gain after sender feedback')
        track('sender', final)
        no_extra_commands()

    adjust(40, 60, (-15, -12))
    checks['senderVolumeTwoSteps'] = True
    # The VVD sender deliberately returns HTTP 403 for volumedown.
    adjust(60, 40, (None,))
    checks['senderVolumeRejection'] = True
    adjust(60, 70, (-9,))
    time.sleep(1)  # Observe beyond the native feedback timeout.
    settled(level, -9, 'stable gain after sender recovery')
    checks['senderVolumeRecoveryNoLoop'] = True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--vpkg', required=True, type=Path)
    parser.add_argument('--edition', choices=('general', 'deat'), default='general')
    parser.add_argument('--expect-os')
    parser.add_argument('--appium-port', type=int, default=4723)
    parser.add_argument('--auto-start', action='store_true', help='Launch straight into the combined receiver')
    parser.add_argument('--dacp-probe', type=Path, help='Check touch and media keys using the VVD sender probe')
    parser.add_argument('--volume', action='store_true',
                        help='Check local gain and sender volume feedback using --dacp-probe')
    parser.add_argument('--background', action='store_true',
                        help='Check the same music session and Play/Pause across Home using --dacp-probe')
    parser.add_argument('--output', type=Path, default=Path('build/vega-hub-audio'))
    args = parser.parse_args()
    if not re.fullmatch(r'emulator-[0-9]+', args.serial) or not args.vpkg.is_file():
        parser.error('Supply an isolated emulator-N VVD and its built Vega package')
    if not 1 <= args.appium_port <= 65535:
        parser.error('Invalid local Appium port')
    if args.volume and not args.dacp_probe:
        parser.error('--volume requires --dacp-probe')
    if args.background and not args.dacp_probe:
        parser.error('--background requires --dacp-probe')
    if args.dacp_probe and not args.dacp_probe.is_file():
        parser.error('Missing DACP sender probe')
    try:
        from legacy_pin_client import Client
    except ModuleNotFoundError:
        parser.error('Use a Python environment with cryptography installed')
    args.output.mkdir(parents=True, exist_ok=True)
    package = 'com.buzincast.tv.deat' if args.edition == 'deat' else 'com.buzincast.tv'
    component = package + '.main'
    http = build_opener(ProxyHandler({}))
    checks = {}
    report = {'passed': False, 'edition': args.edition, 'checks': checks,
              'physicalValidation': False, 'mediaPacketsSent': False, 'playbackVerified': False}

    def vega(*command, timeout=30, data=None):
        return subprocess.run(['vega', *command], input=data, capture_output=True,
                              check=True, timeout=timeout).stdout.decode()

    def shell(*command, **options):
        return vega('exec', 'vda', '-s', args.serial, 'shell', '-T', *command, **options)

    def app(*command, **options):
        return shell('-c', component, *command, **options)

    def read(path):
        return json.loads(app(f'if test -f {path}; then cat {path}; fi') or '{}')

    def appium(path, body=None, method=None):
        request = Request(f'http://127.0.0.1:{args.appium_port}{path}',
                          data=json.dumps(body).encode() if body is not None else None,
                          headers={'Content-Type': 'application/json'}, method=method)
        with http.open(request, timeout=20) as response:
            return json.load(response)['value']

    def screen():
        tree = ET.fromstring(appium(f'/session/{session}/source'))
        return tree.find(f".//app[@appName='{package}']")

    def texts():
        root = screen()
        return [] if root is None else [node.text or '' for node in root.iter('text')]

    def start_sender():
        path = '/data/buzin-hub-dacp-probe'
        cleanup.callback(app, 'rm', '-f', path)
        app(f'cat > {path}', data=args.dacp_probe.read_bytes())
        app('chmod', '700', path)
        sender = subprocess.Popen(['vega', 'exec', 'vda', '-s', args.serial, 'shell', '-T', '-c', component, path],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)

        def close():
            sender.stdin.close()
            try:
                sender.wait(timeout=5)
            except subprocess.TimeoutExpired:
                sender.terminate()
                sender.wait(timeout=5)
            finally:
                sender.stdout.close()

        cleanup.callback(close)
        os.set_blocking(sender.stdout.fileno(), False)
        received = bytearray()

        def observe():
            received.extend(sender.stdout.read(1024) or b'')
            return received.splitlines()

        wait_for(observe, lambda lines: lines == [b'ready'], 'DACP sender')
        return observe

    def check_controls(observe):
        labels = json.loads((Path(__file__).resolve().parents[1] / 'vega/src/i18n/fireosStrings.json').read_text())
        next_labels = {entry['audioNext'] for entry in labels.values() if 'audioNext' in entry}

        def next_button():
            root = screen()
            if root is not None:
                return next((node.attrib for node in root.findall(".//*[@role='button']")
                             if node.findtext('.//text') in next_labels), None)

        button = wait_for(next_button, bool, 'the next track button')
        shell('inputd-cli', 'touch', *map(str, center(button)), 'short')
        wait_for(observe, lambda lines: lines == [b'ready', b'nextitem 742300'], 'touch command')
        shell('inputd-cli', 'button_press', 'KEY_PLAYPAUSE')
        lines = wait_for(observe, lambda lines: lines == [b'ready', b'nextitem 742300', b'playpause 742300'], 'media key')
        checks['touchAndMediaKey'] = True
        return lines

    def check_background(peer, observe, expected, port):
        def listeners():
            return {int(p) for p in re.findall(
                r'^tcp\s+\d+\s+\d+\s+(?:0\.0\.0\.0|\*|127\.0\.0\.1):(\d+)\s+\S+\s+LISTEN',
                shell('netstat', '-ltn'), re.M)}

        def optional_ports():
            # DLNA and Cast V2 can choose different ports on resume.
            ports = {'fcast': 46899, 'dlna': read('/data/dlna-port.json').get('port'),
                     'castV2': read('/data/cast-v2-port.json').get('port')}
            active = listeners()
            checks['optionalReceivers'] = {name: number in active for name, number in ports.items()}
            current = set(ports.values())
            return current if len(current) == 3 and port not in current and current <= active else None

        def activity(visibility):
            def find_instance():
                for line in shell('vlcm', 'list', '--app-id', component).splitlines():
                    fields = line.split()
                    if len(fields) >= 5 and fields[0] == component and fields[4] == visibility:
                        return fields[2:4]
            return wait_for(find_instance, bool, f'receiver visibility {visibility}', timeout=6)

        def music_state():
            return wait_for(lambda: read(AUDIO), lambda s:
                            s.get('musicActive') is True and s.get('remoteReady') is True and
                            s.get('remoteSession', 0) > 0 and s.get('phase') != 'error',
                            'the active music session', timeout=6)

        def same_session(visibility):
            if activity(visibility) != instance or read(PORT).get('port') != port:
                raise CheckFailed('Home replaced the receiver process or listener')
            # The JSON observation can lag while hidden. Check the paired socket too.
            rtsp(peer, 'OPTIONS')
            current = music_state()
            if any(current.get(key) != initial.get(key) for key in ('remoteSession', 'volumeDb', 'playbackGain')):
                raise CheckFailed('Home changed the music session or volume')
            if observe() != expected:
                raise CheckFailed('Unexpected sender command across Home')

        instance = activity('VISIBLE')
        others = wait_for(optional_ports, bool, 'three optional receivers before Home')
        initial = music_state()
        shell('inputd-cli', 'button_press', 'KEY_HOMEPAGE')
        same_session('NOT_VISIBLE')
        wait_for(listeners, lambda active: port in active and active.isdisjoint(others),
                 'only AirPlay remaining active on Home')
        shell('inputd-cli', 'button_press', 'KEY_PLAYPAUSE')
        expected.append(b'playpause 742300')
        wait_for(observe, lambda lines: lines == expected, 'background Play/Pause', timeout=6)
        same_session('NOT_VISIBLE')
        checks['backgroundMediaKey'] = True
        shell('vmsgr', 'send', f'pkg://{component}')
        same_session('VISIBLE')
        wait_for(optional_ports, bool, 'three optional receivers after Home')
        checks['backgroundSuspendedOtherReceivers'] = True
        labels = wait_for(texts, lambda labels: any('VVD Track Two' in s for s in labels),
                          'the original music title after Home')
        if any(re.search(r'\bPIN\s*[0-9]{4}\b', s) for s in labels):
            raise CheckFailed('The receiver exposed the pairing code after Home')
        send_track(peer, 'VVD Track Three')
        wait_for(texts, lambda labels: any('VVD Track Three' in s for s in labels) and
                 not any('VVD Track Two' in s for s in labels), 'live music metadata after Home')
        same_session('VISIBLE')
        checks['backgroundPreservedMusic'] = True

    def terminate():
        if component in shell('vlcm', 'list', '--app-id', component):
            shell('vlcm', 'terminate-app', '--pkg-id', package)

    stage = 'VVD startup'
    try:
        if not re.search(rf'^{re.escape(args.serial)}\s+device\b', vega('exec', 'vda', 'devices'), re.M):
            raise CheckFailed('Requested VVD is unavailable')
        version = re.search(r'^OS_VERSION="?([\d.]+)"?\s*$', shell('cat', '/etc/os-release'), re.M)
        report['osVersion'] = version[1] if version else None
        if args.expect_os and args.expect_os != report['osVersion']:
            raise CheckFailed('Unexpected Vega OS version')
        with ExitStack() as cleanup:
            if shell(f'if ! test -e {TOOLKIT}; then touch {TOOLKIT} && echo created; fi').strip() == 'created':
                cleanup.callback(shell, 'rm', '-f', TOOLKIT)
            terminate()
            stage = 'package launch'
            vega('run-app', str(args.vpkg.resolve()), component, '-d', args.serial, timeout=120)
            cleanup.callback(terminate)
            stage = 'receiver preferences'
            auto = temporary_preference(cleanup, app, 'airplay-auto-start', int(args.auto_start))
            if args.background:
                # A remembered standalone audio screen takes precedence over the hub.
                temporary_preference(cleanup, app, 'airplay-audio-restore', 0)
            background = temporary_preference(cleanup, app, 'airplay-audio-background', int(args.background))
            temporary_preference(cleanup, app, 'receiver-protocols', 7 if args.background else 0)
            temporary_preference(cleanup, app, 'dlna-approval', 0)
            temporary_preference(cleanup, app, 'airplay-port', 0)
            temporary_preference(cleanup, app, 'airplay-advertisement')
            if args.auto_start or args.background or auto or background:
                stage = 'app restart'
                app('rm', '-f', PORT, AUDIO, VIDEO)
                terminate()
                vega('device', 'launch-app', '--device', args.serial, '--appName', component)
            stage = 'Appium and receiver startup'
            session = appium('/session', {'capabilities': {'alwaysMatch': {
                'platformName': 'Kepler', 'appium:automationName': 'automation-toolkit/JSON-RPC',
                'kepler:device': f'vda://{args.serial}', 'kepler:appURL': component,
            }, 'firstMatch': [{}]}})['sessionId']
            cleanup.callback(appium, f'/session/{session}', method='DELETE')
            if not args.auto_start:
                catalog = json.loads((Path(__file__).resolve().parents[1] / 'vega/src/i18n/navigation.json').read_text())
                wait_for(texts, lambda labels: any(nav['receive'] in labels and nav['about'] in labels
                                                   for nav in catalog.values()), 'the home menu')
                app('rm', '-f', PORT, AUDIO, VIDEO)
                open_receiver(shell, 'hub')
            port = wait_for(lambda: read(PORT), lambda s: 0 < s.get('port', 0) <= 65535, 'AirPlay listener')['port']
            checks['autoStart' if args.auto_start else 'manualStart'] = True
            stage = 'control sender startup'
            observe = start_sender() if args.dacp_probe else None
            forward = ('--device', args.serial, '--port', str(port), '--forward', 'true')
            vega('device', 'start-port-forwarding', *forward)
            cleanup.callback(vega, 'device', 'stop-port-forwarding', *forward)
            with Client(port) as peer:
                stage = 'combined AirPlay discovery'
                check_discovery(peer)
                checks['combinedIdentityAndPinRequired'] = True
                stage = 'music pairing and AAC setup'
                start_stream(peer, texts, using_screen=False, controls=observe is not None)
                rtsp(peer, 'SET_PARAMETER', b'volume: -18.000000\r\n')
                wait_for(lambda: read(VIDEO), lambda s: s.get('volumeDb') == -18, 'shared sender volume')
                send_track(peer, 'VVD Track One')
                wait_for(lambda: read(AUDIO), lambda s: s.get('musicActive') is True and
                         s.get('volumeDb') == -18 and s.get('phase') != 'error', 'music mode and volume')
                checks['pairedMusic'] = True
                stage = 'music metadata'
                labels = wait_for(texts, lambda labels: any('VVD Track One' in s for s in labels), 'DMAP title')
                if any(re.search(r'\bPIN\s*[0-9]{4}\b', s) for s in labels):
                    raise CheckFailed('The receiver exposed the pairing code during music')
                checks['pinHiddenDuringMusic'] = True
                send_track(peer, 'VVD Track Two')
                wait_for(texts, lambda labels: any('VVD Track Two' in s for s in labels) and
                         not any('VVD Track One' in s for s in labels), 'updated DMAP title')
                checks['trackUpdated'] = True
                if observe:
                    stage = 'music controls'
                    expected = check_controls(observe)
                    if args.volume:
                        stage = 'local and sender volume'
                        check_volume(peer, observe, expected, read, shell, screen, checks)
                    if args.background:
                        stage = 'music across Home'
                        check_background(peer, observe, expected, port)
                stage = 'music teardown'
                rtsp(peer, 'TEARDOWN', {'streams': [{'type': 96}]})
                wait_for(lambda: read(AUDIO), lambda s: s.get('musicActive') is False and
                         s.get('released') is True, 'music release')
                wait_for(texts, lambda labels: labels and not any('VVD Track' in s for s in labels),
                         'music metadata removal')
                checks['musicReleased'] = True
            stage = 'mirror audio pairing and ALAC setup'
            with Client(port) as peer:
                start_stream(peer, texts, using_screen=True)
                send_track(peer, 'VVD Track Hidden')
                rtsp(peer, 'SET_PARAMETER', b'volume: -24.000000\r\n')
                wait_for(lambda: read(VIDEO), lambda s: s.get('volumeDb') == -24 and
                         s.get('phase') != 'error', 'mirror volume')
                # Allow at least two UI polls before checking for leaked metadata.
                time.sleep(0.6)
                labels = texts()
                state = wait_for(lambda: read(AUDIO), bool, 'the audio observation')
                if not labels or any('VVD Track' in s for s in labels) or state.get('musicActive') is not False:
                    raise CheckFailed('Mirror audio did not stay separate from music')
                if read(PORT).get('port') != port:
                    raise CheckFailed('AirPlay listener changed during the music-to-mirror transition')
                checks['pairedMirrorAudioOnSameListener'] = True
                stage = 'Back and listener shutdown'
                shell('inputd-cli', 'button_press', 'KEY_BACK')
                wait_for(lambda: read(VIDEO), lambda s: s.get('phase') == 'stopped' and
                         s.get('released') is True, 'mirror release')
                wait_for(lambda: read(AUDIO), lambda s: s.get('phase') == 'stopped' and
                         s.get('released') is True and s.get('musicActive') is False, 'audio release')
                try:
                    closed = peer.stream.read(1) == b''
                except ConnectionResetError:
                    closed = True
                if read(PORT) or not closed:
                    raise CheckFailed('AirPlay listener survived Back')
                checks['stoppedOnBack'] = True
            stage = 'VVD cleanup'
        checks['receiverPreferencesRestored'] = True
        report['passed'] = True
    except Exception as error:
        # Never serialize raw Appium, pairing, subprocess or protocol exceptions.
        reason = str(error) if isinstance(error, CheckFailed) else type(error).__name__
        report['error'] = f'{stage} failed ({reason})'
        raise SystemExit(report['error']) from None
    finally:
        (args.output / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
