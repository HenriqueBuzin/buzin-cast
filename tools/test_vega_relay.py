#!/usr/bin/env python3
"""Verify authenticated BZCAST02 H.264 or H.265 input with PCM and playback on VVD."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import socket
import struct
import subprocess
from threading import Event
import time
from urllib.parse import urlsplit
from urllib.request import ProxyHandler, Request, build_opener
import xml.etree.ElementTree as ET
from vega_receiver_navigation import open_receiver

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from test_vega_local_video import AirPlayResponse
from test_vega_msse_video import make_fixture
from vega_video_frames import fixture_grids, match_frames, screen_grid

PREFIX = '/data/buzin-relay-probe'
STATIC_SECONDS = 6
MIDDLE_PAUSE_MS = 600
VIDEO_PACKET = 1


class Sender:
    def __init__(self, sock, code):
        self.sock = sock
        self.sequence = 0
        sock.sendall(b'BZCAST02')
        salt = self.read(16)
        self.aead = AESGCM(hashlib.pbkdf2_hmac('sha1', code.encode(), salt, 100000, 32))

    def read(self, size):
        chunks = bytearray()
        while len(chunks) < size:
            chunk = self.sock.recv(size - len(chunks))
            if not chunk:
                raise EOFError('Relay disconnected')
            chunks += chunk
        return bytes(chunks)

    def send(self, data):
        aad = struct.pack('>Q', self.sequence)
        nonce = os.urandom(12)
        encoded = self.aead.encrypt(nonce, data, aad)
        packet = struct.pack('>I', len(encoded)) + aad + nonce + encoded
        self.sock.sendall(packet)
        self.sequence += 1

    def pair(self):
        self.send(b'hello')
        size, seq = struct.unpack('>IQ', self.read(12))
        assert (size, seq) == (21, 0)
        nonce = self.read(12)
        assert self.aead.decrypt(nonce, self.read(size), struct.pack('>Q', seq)) == b'ready'


def media_packets(directory, static_first=False, static_middle=False, hevc=False, visual_check=False):
    duration = STATIC_SECONDS + 2 if static_first or static_middle or visual_check else 3
    _, fixture, _ = make_fixture(directory, annex_b=True, hevc=hevc,
                                 static_until_ms=STATIC_SECONDS * 1000 if static_first else None)
    width, height, config_size = struct.unpack_from('<III', fixture)
    offset = 12 + config_size
    count, = struct.unpack_from('<I', fixture, offset)
    offset += 4
    video = []
    epoch = 3_000_000_000
    shifted = False
    for _ in range(count):
        pts, _, keyframe, size = struct.unpack_from('<IIII', fixture, offset)
        offset += 16
        if static_middle and pts >= MIDDLE_PAUSE_MS:
            # Shift the remaining pictures together. The first resumed P-frame
            # needs the reference pictures sent before the pause.
            if not shifted and (len(video) < 2 or pts != MIDDLE_PAUSE_MS or keyframe):
                raise RuntimeError('Expected a non-keyframe at 600 ms after moving video')
            shifted = True
            pts += STATIC_SECONDS * 1000 - MIDDLE_PAUSE_MS
        if pts < duration * 1000:
            timestamp = epoch + pts * 1_000_000
            video.append((timestamp, struct.pack('>BQII?I', VIDEO_PACKET, timestamp, width, height, hevc, size)
                          + fixture[offset:offset + size]))
        offset += size
    if static_middle and not shifted:
        raise RuntimeError('Missing inter-frame resume in the relay fixture')
    pcm = subprocess.check_output([
        'ffmpeg', '-v', 'error', '-f', 'lavfi', '-i', f'sine=frequency=997:sample_rate=44100:duration={duration}',
        '-ac', '2', '-f', 's16le', '-'], timeout=20)
    audio = []
    for offset in range(0, len(pcm), 352 * 4):
        block = pcm[offset:offset + 352 * 4]
        timestamp = epoch + (offset // 4) * 1_000_000_000 // 44100
        audio.append((timestamp, struct.pack('>BQIII', 2, timestamp, 44100, 2, len(block)) + block))
    return sorted(video + audio, key=lambda packet: packet[0])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--edition', choices=('general', 'deat'), default='general')
    parser.add_argument('--vpkg', type=Path, required=True)
    parser.add_argument('--hevc', action='store_true', help='Receive low-delay H.265')
    case = parser.add_mutually_exclusive_group(required=True)
    case.add_argument('--runner', type=Path)
    case.add_argument('--app-receiver', action='store_true',
                      help='Use the app relay screen and its own player via local Appium')
    parser.add_argument('--appium-port', type=int, default=4723)
    parser.add_argument('--visual-check', action='store_true',
                        help='Match visible moving frames using local Appium with response logging off')
    still = parser.add_mutually_exclusive_group()
    still.add_argument('--static-first', action='store_true', help='Hold the first video frame while PCM continues')
    still.add_argument('--static-middle', action='store_true',
                       help='Pause video at 600 ms for 5.4 s while PCM continues, then resume without a keyframe')
    parser.add_argument('--output', type=Path, default=Path('build/vega-relay-checks'))
    args = parser.parse_args()
    package_id = 'com.buzincast.tv.deat' if args.edition == 'deat' else 'com.buzincast.tv'
    component = f'{package_id}.main'
    if not re.fullmatch(r'emulator-\d+', args.serial):
        parser.error('Only the Vega virtual device is allowed')
    if args.static_first and not args.app_receiver:
        parser.error('--static-first requires --app-receiver')
    if args.static_middle and not args.app_receiver:
        parser.error('--static-middle requires --app-receiver')
    if not 1 <= args.appium_port <= 65535:
        parser.error('Invalid Appium port')
    if args.visual_check and (not args.app_receiver or args.static_first or args.static_middle):
        parser.error('--visual-check requires --app-receiver with moving video')
    args.output.mkdir(parents=True, exist_ok=True)
    fixture = media_packets(args.output, args.static_first, args.static_middle, args.hevc, args.visual_check)
    if args.visual_check:
        reference = fixture_grids(args.output / 'sample.mp4', sum(packet[0] == VIDEO_PACKET for _, packet in fixture))
    video_codec = 'hevc' if args.hevc else 'h264'

    def vega(*command, data=None, timeout=30):
        return subprocess.run(['vega', *command], input=data, capture_output=True,
                              check=True, timeout=timeout).stdout.decode(errors='replace')

    def shell(*command, data=None):
        return vega('exec', 'vda', '-s', args.serial, 'shell', '-T', *command, data=data)

    def sandbox(*command, data=None):
        return shell('-c', component, *command, data=data)

    def key(value):
        shell('inputd-cli', 'button_press', 'KEY_' + value)

    def launch():
        if component in shell('vlcm', 'list', '--app-id', component):
            shell('vlcm', 'terminate-app', '--pkg-id', package_id)
        vega('run-app', str(args.vpkg.resolve()), component, '-d', args.serial, timeout=120)

    def wait(predicate, seconds=12):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            try:
                value = predicate()
                if value:
                    return value
            except (subprocess.CalledProcessError, json.JSONDecodeError):
                pass
            time.sleep(0.15)
        raise RuntimeError('Timed out waiting for the relay observation')

    def port_list():
        return set(re.findall(r'^tcp\s+\d+\s+\d+\s+0\.0\.0\.0:(\d+)\s+\S+\s+LISTEN',
                              shell('netstat', '-ltn'), re.M))

    def wait_playback(state, min_seconds=0.6, before_resume=None):
        last_state, last_clock = None, None

        def reached():
            nonlocal last_state, last_clock
            result = json.loads(sandbox('cat', '/data/playback-state.json'))
            last_state = result.get('state')
            if last_state == 'playing':
                last_clock = result.get('seconds', 0)
            if before_resume is not None and before_resume.is_set():
                raise RuntimeError('Video resumed before the clock advanced on the still picture')
            return last_state == state and (state != 'playing' or last_clock > min_seconds)

        try:
            wait(reached)
        except RuntimeError as error:
            target = f'playing past {min_seconds} s' if state == 'playing' else state
            clock = 'unavailable' if last_clock is None else f'{last_clock:.3f} s'
            raise RuntimeError(f'{error}. Expected {target}, last state {last_state}, last clock {clock}') from error
        return last_clock

    forwards = []
    def forward(port):
        vega('device', 'start-port-forwarding', '--device', args.serial, '--port', str(port), '--forward', 'true')
        forwards.append(port)

    def remove_forward(port):
        vega('device', 'stop-port-forwarding', '--device', args.serial, '--port', str(port), '--forward', 'true')
        forwards.remove(port)

    def send_media(port, code, faults, resumed=None):
        if faults:
            wrong = ('B' if code[0] == 'A' else 'A') + code[1:]
            with socket.create_connection(('127.0.0.1', port), timeout=5) as candidate:
                try:
                    Sender(candidate, wrong).pair()
                except (EOFError, ConnectionResetError):
                    pass
                else:
                    raise AssertionError('Receiver accepted the wrong pairing code')
        with socket.create_connection(('127.0.0.1', port), timeout=5) as peer:
            client = Sender(peer, code)
            client.pair()
            client.send(b'')
            begin, first = time.monotonic(), fixture[0][0]
            for timestamp, packet in fixture:
                delay = begin + (timestamp - first) / 1e9 - time.monotonic()
                if delay > 0:
                    time.sleep(delay)
                if (resumed is not None and packet[0] == VIDEO_PACKET
                        and timestamp >= first + STATIC_SECONDS * 1_000_000_000):
                    resumed.set()
                client.send(packet)
            client.send(b'\x03')

    def check_app_receiver():
        http = build_opener(ProxyHandler({}))
        toolkit_flag = '/tmp/automation-toolkit.enable'
        created_flag = False
        session = None
        def appium(path, body=None, method=None):
            request = Request(f'http://127.0.0.1:{args.appium_port}{path}',
                              data=json.dumps(body).encode() if body is not None else None,
                              headers={'Content-Type': 'application/json'}, method=method)
            with http.open(request, timeout=20) as response:
                return json.load(response)['value']

        def capture():
            return screen_grid(base64.b64decode(appium(f'/session/{session}/screenshot'), validate=True))

        def pairing():
            tree = ET.fromstring(appium(f'/session/{session}/source'))
            app = tree.find(f".//app[@appName='{package_id}']")
            if app is None:
                return None
            texts = [text.text or '' for text in app.iter('text')]
            address = next((label for label in texts if re.fullmatch(r'\d+(?:\.\d+){3}:\d+', label)), '')
            code = next((label for label in texts if re.fullmatch(r'[A-HJ-NP-Z2-9]{4}(?:-[A-HJ-NP-Z2-9]{4}){2}', label)), '')
            return (int(address.split(':')[1]), code.replace('-', '')) if address and code else None

        try:
            created_flag = shell(f'if test -e {toolkit_flag}; then echo existing; '
                                 f'else touch {toolkit_flag} && echo enabled; fi').strip() == 'enabled'
            launch()
            session = appium('/session', {'capabilities': {'alwaysMatch': {
                'platformName': 'Kepler', 'appium:automationName': 'automation-toolkit/JSON-RPC',
                'kepler:device': f'vda://{args.serial}', 'kepler:appURL': component,
            }, 'firstMatch': [{}]}})['sessionId']
            sandbox('rm', '-f', '/data/playback-state.json')
            open_receiver(shell, 'relay')
            port, code = wait(pairing)
            forward(port)
            resumed = Event() if args.static_first or args.static_middle else None
            middle = {}
            visual = {}
            with ThreadPoolExecutor(max_workers=1) as task:
                send = task.submit(send_media, port, code, False, resumed)
                initial = wait_playback('playing', 2 if resumed is not None else 0.6, before_resume=resumed)
                if args.visual_check:
                    first = capture()
                    time.sleep(0.7)
                    visual = {'visibleFrameIndices': match_frames(reference, [first, capture()]),
                              'visualValidation': True}
                if resumed is not None:
                    continued = wait_playback('playing', STATIC_SECONDS + 0.1)
                    assert resumed.is_set(), 'Producer did not send the next picture'
                    if args.static_middle:
                        middle = {'staticMiddle': True, 'clockDuringStill': initial, 'clockAfterResume': continued}
                send.result(timeout=8)
            key('BACK')
            wait_playback('released')
            wait(lambda: str(port) not in port_list())
            version = re.search(r'^OS_VERSION="?([\d.]+)"?$', shell('cat', '/etc/os-release'), re.M)
            print(json.dumps({'passed': True, 'physicalValidation': False, 'edition': args.edition,
                              'osVersion': version[1] if version else None,
                              'relayAppReceiver': True, 'vegaPlayerClock': True, 'videoCodec': video_codec,
                              'staticPictureBeforeVideoResumed': args.static_first, 'releasedOnBack': True,
                              **middle, **visual}))
        finally:
            try:
                if session:
                    appium(f'/session/{session}', method='DELETE')
            finally:
                if created_flag:
                    shell('rm', '-f', toolkit_flag)

    assert re.search(rf'^{re.escape(args.serial)}\s+device\b', vega('exec', 'vda', 'devices'), re.M)
    probe_files = [PREFIX + suffix for suffix in ('-url', '-state', '-endpoint.json')]
    producer = None
    try:
        if args.app_receiver:
            check_app_receiver()
            return
        launch()
        baseline = port_list()
        open_receiver(shell, 'relay')
        offered = wait(lambda: port_list() - baseline)
        assert len(offered) == 1
        key('BACK')
        wait(lambda: not (port_list() & offered))

        sandbox('cat > ' + PREFIX, data=args.runner.read_bytes())
        sandbox('chmod', '700', PREFIX)
        for use_player in (False, True):
            sandbox('rm', '-f', *probe_files)
            if use_player:
                sandbox('rm', '-f', '/data/airplay-port.json', '/data/playback-state.json')
                for name in ('UP', 'UP', 'ENTER'):
                    key(name)
                control = wait(lambda: json.loads(sandbox('cat', '/data/airplay-port.json'))['port'])
                forward(control)
            with (args.output / f'probe-{int(use_player)}.log').open('w') as log:
                producer = subprocess.Popen(['vega', 'exec', 'vda', '-s', args.serial, 'shell', '-T', '-c',
                                             component, PREFIX], stdin=subprocess.DEVNULL,
                                            stdout=log, stderr=subprocess.STDOUT)
                endpoint = wait(lambda: json.loads(sandbox('cat', PREFIX + '-endpoint.json')))
                port = int(endpoint['address'].rsplit(':', 1)[1])
                forward(port)
                with ThreadPoolExecutor(max_workers=1) as task:
                    sent = task.submit(send_media, port, endpoint['code'], not use_player)
                    url = wait(lambda: sandbox('cat', PREFIX + '-url').strip())
                    media = urlsplit(url)
                    if use_player:
                        conn = http.client.HTTPConnection('127.0.0.1', control, timeout=6)
                        try:
                            conn.response_class = AirPlayResponse
                            conn.request('POST', '/play', f'Content-Location: {url}\r\nStart-Position: 0\r\n',
                                         {'Content-Type': 'text/parameters',
                                          'X-Apple-Session-ID': '00112233-4455-6677-8899-aabbccddeeff'})
                            reply = conn.getresponse()
                            assert reply.status == 200
                            reply.read()
                            wait_playback('playing')
                        finally:
                            conn.close()
                    else:
                        forward(media.port)
                        conn = http.client.HTTPConnection('127.0.0.1', media.port, timeout=8)
                        try:
                            conn.request('GET', media.path)
                            response = conn.getresponse()
                            assert response.status == 200
                            (args.output / 'relay.mp4').write_bytes(response.read())
                        finally:
                            conn.close()
                        remove_forward(media.port)
                    sent.result(timeout=10)
                assert producer.wait(timeout=12) == 0
                producer = None
            remove_forward(port)
            if use_player:
                key('BACK')
                wait_playback('released')
                remove_forward(control)
        saved = args.output / 'relay.mp4'
        result = json.loads(subprocess.check_output([
            'ffprobe', '-v', 'error', '-show_entries', 'stream=codec_name,codec_type',
            '-of', 'json', str(saved)], timeout=15))
        assert {track['codec_type']: track['codec_name'] for track in result['streams']} == {'audio': 'aac', 'video': video_codec}
        subprocess.run(['ffmpeg', '-v', 'error', '-xerror', '-i', str(saved), '-f', 'null', '-'], check=True, timeout=15)
        print(json.dumps({'passed': True, 'physicalValidation': False, 'edition': args.edition, 'wrongPairingCodeRejected': True,
                          'relayUiLifecycle': True, 'decodedTracks': result['streams'], 'vegaPlayerClock': True}))
    finally:
        if producer:
            producer.terminate()
            producer.wait(timeout=8)
        for port in reversed(forwards[:]):
            remove_forward(port)
        if not args.app_receiver:
            sandbox('rm', '-f', PREFIX, *probe_files)


if __name__ == '__main__':
    main()
