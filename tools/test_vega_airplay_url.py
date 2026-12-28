#!/usr/bin/env python3
"""Real AirPlay URL -> native UxPlay -> Vega player test, on VVD only."""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import plistlib
import re
import shutil
import socket
import subprocess
import threading
import time
from urllib.parse import urlsplit
from urllib.request import ProxyHandler, Request, build_opener
import xml.etree.ElementTree as ET
from vega_receiver_navigation import open_receiver
from vega_video_scale import decode_frame, expected_sizes, marker_levels, measure_video, scale_fixture
from legacy_download_timing import check_audio_presentation

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_MEDIA_FILE = ROOT / 'vega/assets/raw/media/playback-sample.mp4'
TOOLKIT_FLAG = '/tmp/automation-toolkit.enable'
VORBIS_FIXTURES = {
    'vorbis': 'avc-vorbis.mkv',
    'vorbis-gap': 'avc-vorbis-gap.mkv',
    'vorbis-offset': 'avc-vorbis-offset.mkv',
}
VP8_FIXTURES = {'vp8-vorbis': 'vp8-vorbis.webm', 'vp8-aac': 'vp8-aac.mkv'}


def packet_hashes(file, stream):
    packets = subprocess.check_output([
        'ffprobe', '-v', 'error', '-select_streams', stream, '-show_packets',
        '-show_data_hash', 'SHA256', '-show_entries', 'packet=data_hash',
        '-of', 'json', str(file)], timeout=20)
    return [packet['data_hash'] for packet in json.loads(packets)['packets']]


def check_video_conversion(original, converted):
    def video(file):
        info = json.loads(subprocess.check_output([
            'ffprobe', '-v', 'error', '-select_streams', 'v:0', '-show_frames', '-show_streams',
            '-show_entries', 'frame=pts_time,width,height:stream_side_data', '-of', 'json', str(file)], timeout=20))
        crop = next((entry for entry in info['streams'][0].get('side_data_list', [])
                     if entry['side_data_type'] == 'Frame Cropping'), {})
        return info['frames'], tuple(crop.get(f'crop_{edge}', 0) for edge in ('left', 'top', 'right', 'bottom'))

    def size(frame, crop):
        left, top, right, bottom = crop
        return frame['width'] - left - right, frame['height'] - top - bottom

    def rgb(file, frame, crop):
        width, height = size(frame, crop)
        left, top, _, _ = crop
        filters = ['-vf', f'crop={width}:{height}:{left}:{top}:exact=1'] if any(crop) else []
        return subprocess.check_output([
            'ffmpeg', '-nostdin', '-v', 'error', '-xerror', '-apply_cropping', 'codec', '-noautorotate',
            '-i', str(file), '-map', '0:v:0', *filters,
            '-fps_mode', 'passthrough', '-pix_fmt', 'rgb24', '-f', 'rawvideo', '-'], timeout=25)

    source_frames, source_crop = video(original)
    output_frames, output_crop = video(converted)
    if not source_frames or len(source_frames) != len(output_frames):
        raise RuntimeError('H.264 output did not preserve the number of VP8 frames')
    origin = float(source_frames[0]['pts_time'])
    output_origin = float(output_frames[0]['pts_time'])
    for source, output in zip(source_frames, output_frames):
        if size(source, source_crop) != size(output, output_crop):
            raise RuntimeError('H.264 output changed the visible dimensions')
        timing_error = (float(source['pts_time']) - origin) - (float(output['pts_time']) - output_origin)
        if abs(timing_error) > 0.002:
            raise RuntimeError('H.264 output changed the frame timeline')
    before, after = rgb(original, source_frames[0], source_crop), rgb(converted, output_frames[0], output_crop)
    if not before or len(before) != len(after):
        raise RuntimeError('Decoded H.264 frame dimensions or count changed')
    error = sum(abs(a - b) for a, b in zip(before, after)) / len(before)
    if error > 10:
        raise RuntimeError(f'H.264 encoding introduced excessive pixel differences: {error:.3f}')
    return {'frames': len(source_frames), 'meanAbsoluteRgbError': round(error, 4)}


def start_reverse_hls(reverse, session_id, start, base, playlist, request):
    master_url = f'{base}/master.m3u8'
    variant_url = f'{base}/variant.m3u8'
    media = playlist.replace('\nhls-', f'\n{base}/hls-')
    playlists = {
        master_url: f'#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=250000,RESOLUTION=160x90\n{variant_url}\n',
        variant_url: media,
    }
    observed = []
    with reverse.makefile('rb') as stream:
        def incoming():
            first = stream.readline(1024).rstrip(b'\r\n')
            headers = http.client.parse_headers(stream)
            length = int(headers.get('Content-Length', '0'))
            if length < 0 or length > 64 * 1024:
                raise RuntimeError('Unbounded reverse AirPlay response')
            return first, stream.read(length)

        reverse.sendall((f'POST /reverse HTTP/1.1\r\nX-Apple-Session-ID: {session_id}\r\n'
                         'Connection: Upgrade\r\nUpgrade: PTTH/1.0\r\nX-Apple-Purpose: event\r\n'
                         'Content-Length: 0\r\n\r\n').encode('ascii'))
        status, _ = incoming()
        if not status.startswith(b'HTTP/1.1 101 '):
            raise RuntimeError(f'AirPlay did not upgrade the reverse channel: {status!r}')
        play = plistlib.dumps({
            'uuid': '22222222-2222-4222-8222-222222222222',
            'Content-Location': master_url,
            'Start-Position-Seconds': float(start),
        }, fmt=plistlib.FMT_BINARY)
        request('POST', '/play', play, 'application/x-apple-binary-plist')
        for expected in playlists:
            method, data = incoming()
            if method != b'POST /event HTTP/1.1':
                raise RuntimeError(f'Unexpected AirPlay reverse request: {method!r}')
            event = plistlib.loads(data)
            query = event['request']
            if event['type'] != 'unhandledURLRequest' or query['FCUP_Response_URL'] != expected:
                raise RuntimeError('AirPlay requested the wrong reverse playlist')
            reverse.sendall(b'HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n')
            reply = plistlib.dumps({'type': 'unhandledURLResponse', 'params': {
                'FCUP_Response_URL': expected, 'FCUP_Response_RequestID': query['FCUP_Response_RequestID'],
                'FCUP_Response_StatusCode': 200, 'FCUP_Response_Data': playlists[expected].encode(),
            }}, fmt=plistlib.FMT_BINARY)
            request('POST', '/action', reply, 'application/x-apple-binary-plist')
            observed.append(urlsplit(expected).path)
        return observed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--edition', choices=('general', 'deat'), default='general')
    parser.add_argument('--vpkg', type=Path, required=True)
    parser.add_argument('--media-file', type=Path, help='Use a custom source for playback or a codec conversion test')
    parser.add_argument('--https-fixture', help='Play a public HTTPS MP4 test fixture')
    parser.add_argument('--live', action='store_true', help='Check startup and release without seeking in an unindexed MP4')
    parser.add_argument('--reverse-hls', action='store_true', help='Serve HLS playlists over the AirPlay reverse channel')
    parser.add_argument('--volume', action='store_true', help='Verify RTSP gain and mute reach the active Vega player')
    parser.add_argument('--approval', action='store_true', help='Approve the actual HTTP play request with TV controls')
    parser.add_argument('--receiver-port', type=int, help='Verify playback on a fixed AirPlay listener port')
    parser.add_argument('--media-key', action='store_true', help='Pause and resume on-demand video with the system media key')
    parser.add_argument('--seek-keys', action='store_true', help='Verify system fast-forward and rewind with a long MP4')
    parser.add_argument('--fullscreen', action='store_true',
                        help='Verify fullscreen controls and Back with an indexed MP4 at least 16 seconds long')
    parser.add_argument('--fullscreen-touch', action='store_true',
                        help='Include --fullscreen and drag the seek bar using the Appium layout on the VVD')
    parser.add_argument('--fullscreen-scale', action='store_true',
                        help='Include --fullscreen-touch, lock, double taps, seeking, brightness, local volume, framing and pinch on MP4 '
                             '(HLS on 1.x, local FFmpeg, isolated VVD, Appium response logging off)')
    parser.add_argument('--appium-port', type=int, default=4723)
    parser.add_argument('--download', choices=['mp4', 'hls', 'dash', *VORBIS_FIXTURES, *VP8_FIXTURES, 'opus'],
                        help='Save the active on-demand video and verify its MP4')
    parser.add_argument('--output', type=Path, default=ROOT / 'build/vega-airplay-url')
    args = parser.parse_args()
    package_id = 'com.buzincast.tv.deat' if args.edition == 'deat' else 'com.buzincast.tv'
    component = f'{package_id}.main'
    if not re.fullmatch(r'emulator-\d+', args.serial):
        parser.error('Only the VVD is allowed')
    if not 1 <= args.appium_port <= 65535:
        parser.error('--appium-port must be between 1 and 65535')
    if args.fullscreen_scale:
        if args.media_file is not None or args.https_fixture is not None:
            parser.error('--fullscreen-scale generates its own 4:3 MP4')
        args.fullscreen_touch = True
    if args.fullscreen_touch:
        args.fullscreen = True
    if args.receiver_port is not None and not 1 <= args.receiver_port <= 65535:
        parser.error('--receiver-port must be between 1 and 65535')
    if args.media_key and args.live:
        parser.error('--media-key requires on-demand video')
    if args.seek_keys and (args.live or args.download):
        parser.error('--seek-keys requires on-demand playback of an indexed MP4 at least 16 seconds long')
    if args.fullscreen and (args.live or args.download or args.reverse_hls):
        parser.error('--fullscreen requires on-demand playback of an indexed MP4 at least 16 seconds long')
    if args.reverse_hls and (args.https_fixture or args.media_file or args.download or
                             args.live or args.seek_keys):
        parser.error('--reverse-hls uses its own on-demand fixture and play sequence')
    if args.https_fixture is not None:
        if args.media_file is not None or args.download:
            parser.error('--https-fixture cannot be combined with --media-file or --download')
        try:
            fixture = urlsplit(args.https_fixture)
        except ValueError:
            parser.error('--https-fixture requires a public HTTPS URL without credentials')
        if (fixture.scheme != 'https' or not fixture.hostname or fixture.username is not None
                or re.search(r'[\s\x00-\x1f\x7f]', args.https_fixture)):
            parser.error('--https-fixture requires a public HTTPS URL without credentials')
    if args.edition == 'deat' and args.download:
        parser.error('The DE/AT edition has no download tests')
    if args.download == 'opus' and (args.media_file is None or args.media_file.suffix.lower() != '.mkv'):
        parser.error('--download opus requires --media-file pointing to a Matroska fixture with Opus audio')
    args.output.mkdir(parents=True, exist_ok=True)
    sdk = shutil.which('vega')
    history = []
    result = {'physicalValidation': False, 'edition': args.edition, 'liveStartupOnly': args.live,
              'httpsFixture': args.https_fixture is not None, 'checks': {}}
    forwards = []
    saved_approval = None
    saved_port = None
    client = None
    reverse_client = None
    volume_client = None
    stream_path = args.output / 'receiver-stream.log'
    log_stream = None
    log_output = None
    media_requests = []
    created_downloads = set()
    before_downloads = None
    hold_download = threading.Event()
    download_requested = threading.Event()
    release_download = threading.Event()
    touch_cleanup = ExitStack()

    def run(*command, timeout=30):
        completed = subprocess.run([sdk, *command], capture_output=True, text=True, env=os.environ.copy(), timeout=timeout)
        history.append({'args': command, 'exit': completed.returncode, 'stdout': completed.stdout, 'stderr': completed.stderr})
        if completed.returncode:
            raise RuntimeError(completed.stderr or completed.stdout)
        return completed.stdout

    def shell(*command):
        return run('exec', 'vda', '-s', args.serial, 'shell', *command)

    fixture_dir = ROOT / 'fireos3-probe/src/main/assets/download_formats'
    conversion_fixture = (VORBIS_FIXTURES | VP8_FIXTURES).get(args.download)
    converted_fixture = None
    if conversion_fixture:
        converted_fixture = args.media_file or fixture_dir / conversion_fixture
    if args.download == 'opus':
        converted_fixture = args.media_file
        codec = subprocess.check_output([
            'ffprobe', '-v', 'error', '-select_streams', 'a:0', '-show_entries',
            'stream=codec_name', '-of', 'csv=p=0', str(converted_fixture),
        ], text=True, timeout=10).strip()
        if codec != 'opus':
            parser.error('--download opus requires an Opus audio track')
    content = b''
    scale_files = {}
    location = converted_fixture.name if converted_fixture else {'hls': 'movie.m3u8', 'dash': 'movie.mpd'}.get(args.download, 'playback-sample.mp4')
    if args.fullscreen_scale:
        version = re.search(r'^OS_VERSION="?([\d.]+)"?\s*$', shell('cat', '/etc/os-release'), re.M)
        if not version:
            raise RuntimeError('Cannot identify the virtual device OS')
        result['osVersion'] = version[1]
        hls = version[1].startswith('1.')
        scale_files = scale_fixture(hls)
        location = 'scale.m3u8' if hls else 'scale.mp4'
    elif args.https_fixture is None:
        content = (DEFAULT_MEDIA_FILE if converted_fixture else args.media_file or DEFAULT_MEDIA_FILE).read_bytes()
    adaptive_types = {'.m3u8': 'application/vnd.apple.mpegurl', '.mpd': 'application/dash+xml',
                      '.ts': 'video/mp2t', '.mp4': 'video/mp4', '.m4s': 'video/iso.segment'}

    class Media(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass
        def do_HEAD(self):
            self.serve(False)
        def do_GET(self):
            self.serve(True)
        def serve(self, body):
            filename = self.path.removeprefix('/')
            if filename in scale_files:
                source = scale_files[filename]
                content_type = adaptive_types[Path(filename).suffix]
            elif filename == 'playback-sample.mp4' and not args.reverse_hls and not scale_files:
                source = content
                content_type = 'video/mp4'
            elif converted_fixture and filename == location:
                source = converted_fixture.read_bytes()
                content_type = 'video/webm' if converted_fixture.suffix == '.webm' else 'video/x-matroska'
            elif ((args.download in {'hls', 'dash'} and re.fullmatch(r'[A-Za-z0-9.-]+', filename)) or
                  (args.reverse_hls and re.fullmatch(r'hls-\d{2}\.ts', filename))):
                fixture = fixture_dir / filename
                content_type = adaptive_types.get(fixture.suffix)
                if not content_type or not fixture.is_file():
                    self.send_error(404)
                    return
                source = fixture.read_bytes()
            else:
                self.send_error(404)
                return
            byte_range = self.headers.get('Range')
            start, end = 0, len(source) - 1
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
            downloader = self.headers.get('User-Agent', '').startswith('Lavf')
            media_requests.append({'file': filename, 'body': body, 'range': byte_range, 'download': downloader})
            if body and hold_download.is_set() and downloader:
                download_requested.set()
                release_download.wait(15)
            self.send_response(206 if byte_range else 200)
            self.send_header('Content-Type', content_type)
            self.send_header('Content-Length', str(end - start + 1))
            self.send_header('Accept-Ranges', 'bytes')
            if byte_range:
                self.send_header('Content-Range', f'bytes {start}-{end}/{len(source)}')
            self.end_headers()
            if body:
                try:
                    self.wfile.write(source[start:end + 1])
                except (BrokenPipeError, ConnectionResetError):
                    pass

    server = None
    if args.https_fixture is None:
        server = ThreadingHTTPServer(('127.0.0.1', 40881), Media)
        threading.Thread(target=server.serve_forever, daemon=True).start()

    def appium(path, body=None, method=None):
        call = Request(f'http://127.0.0.1:{args.appium_port}{path}',
                       data=json.dumps(body).encode() if body is not None else None,
                       headers={'Content-Type': 'application/json'}, method=method)
        with build_opener(ProxyHandler({})).open(call, timeout=20) as response:
            return json.load(response)['value']

    def fullscreen_bounds(identifier, visible=True, percent=None):
        deadline = time.monotonic() + 6
        while time.monotonic() < deadline:
            tree = ET.fromstring(appium(f'/session/{touch_session}/source'))
            app = tree.find(f".//app[@appName='{package_id}']")
            if app is not None:
                node = app.find(f".//*[@test_id='{identifier}']")
                if identifier == 'fullscreen-seek' and node is None:
                    node = app.find(".//*[@role='slider']")
                    if node is None:
                        node = app.find(".//*[@role='adjustable']")
                if not visible and node is None:
                    return
                if visible and node is not None:
                    bounds = {key: int(node.attrib[key]) for key in ('x', 'y', 'width', 'height')}
                    label = f'{percent}%'
                    if min(bounds['width'], bounds['height']) > 0 and (
                            percent is None or label in node.attrib.values() or
                            any((text or '').strip() == label for text in node.itertext())):
                        return bounds
            time.sleep(0.1)
        raise RuntimeError(f'Appium did not observe {identifier} with visible={visible}, percent={percent}')

    def download_files():
        files = shell('-c', component, 'if test -d /data/downloads; then ls /data/downloads; fi')
        return set(re.findall(r'^Download-\d{13,}-[A-Za-z0-9]{6}\.mp4$', files, re.M))

    def partial_download_exists():
        files = shell('-c', component, 'ls -a /data/downloads')
        return bool(re.search(r'^\.download-\d{13,}-[A-Za-z0-9]{6}$', files, re.M))

    def wait_native_playback(predicate, label):
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            state = json.loads(shell('-c', component, 'cat', '/data/playback-state.json'))
            if predicate(state):
                return state
            time.sleep(0.1)
        raise RuntimeError(f'Native player did not reach {label}: {state}')

    session_id = '00112233-4455-6677-8899-aabbccddeeff'

    def request(method, path, body=b'', content_type='text/parameters'):
        client.request(method, path, body, {'Content-Type': content_type, 'X-Apple-Session-ID': session_id})
        response = client.getresponse()
        data = response.read()
        if response.status != 200:
            raise RuntimeError(f'AirPlay HTTP status {response.status}')
        return data

    def info():
        return plistlib.loads(request('GET', '/playback-info'))

    def wait(predicate, label='expected state'):
        deadline = time.monotonic() + 20
        last = None
        while time.monotonic() < deadline:
            last = info()
            if predicate(last):
                return last
            time.sleep(0.25)
        raise RuntimeError(f'Playback did not reach {label}: {last}')

    def paused_position(target, label):
        sender = wait(lambda value: value.get('rate') == 0 and abs(value.get('position', 0) - target) < 0.4, label)
        native = wait_native_playback(
            lambda value: value['state'] == 'paused' and abs(value['seconds'] - target) < 0.4, label)
        return {'sender': sender, 'native': native}

    def drag_seek_bar(duration):
        bounds = fullscreen_bounds('fullscreen-seek')
        result['checks']['fullscreenSeekBounds'] = bounds
        y = bounds['y'] + bounds['height'] // 2
        start = bounds['x'] + round(bounds['width'] * 3 / duration)
        middle = bounds['x'] + bounds['width'] // 2
        # The Kepler driver translates pointer-up into a tap. Use the VVD's
        # swipe command for the full sequence of touch down, move and release.
        for label, source, destination, target in (
            ('fullscreenDragForward', start, middle, duration / 2),
            ('fullscreenDragBack', middle, start, 3),
        ):
            shell('inputd-cli', 'swipe', str(source), str(y), str(destination), str(y))
            result['checks'][label] = paused_position(target, label)

    def touch_button(identifier):
        button = fullscreen_bounds(identifier)
        shell('inputd-cli', 'touch', str(button['x'] + button['width'] // 2),
              str(button['y'] + button['height'] // 2), 'short')

    def fullscreen_frame(viewport):
        # Only keep measurements. Never write the UI or images to disk.
        if fullscreen_bounds('fullscreen-video') != viewport:
            raise RuntimeError('The gesture layer moved with the video')
        return base64.b64decode(appium(f'/session/{touch_session}/screenshot'), validate=True)

    def check_fullscreen_gestures(viewport):
        observed = result['checks']['fullscreenGestures'] = {}
        y = viewport['y'] + round(0.4 * viewport['height'])
        centre = viewport['x'] + viewport['width'] // 2

        def double_tap(fraction):
            x = viewport['x'] + round(fraction * viewport['width'])
            # Keep both touches on the device clock, independent of VDA latency.
            tap = f'inputd-cli touch {x} {y} --holdDuration 45'
            shell(f'{tap} && sleep 0.075 && {tap}')

        touch_button('fullscreen-lock')
        fullscreen_bounds('fullscreen-unlock')
        fullscreen_bounds('fullscreen-seek', visible=False)
        double_tap(0.8)
        # Give the recogniser its full double-tap window before checking that
        # the locked player and sender both held their original position.
        time.sleep(0.5)
        observed['locked'] = paused_position(3, 'locked double tap')
        touch_button('fullscreen-unlock')
        fullscreen_bounds('fullscreen-seek')
        for label, fraction, target in (('forward', 0.8, 13), ('rewind', 0.2, 3)):
            double_tap(fraction)
            fullscreen_bounds('fullscreen-step-indicator')
            observed[label] = paused_position(target, 'double tap ' + label)
            fullscreen_bounds('fullscreen-step-indicator', visible=False)

        # Appium bounds and inputd-cli both use physical pixels. Exercise a
        # different distance from the buttons (160 px * 50 ms = 8 seconds).
        for label, source, destination, target in (
            ('swipeForward', centre, centre + 160, 11),
            ('swipeBack', centre + 160, centre, 3),
        ):
            shell('inputd-cli', 'swipe', str(source), str(y), str(destination), str(y))
            observed[label] = paused_position(target, label)

        # Decode fresh frames at the fullscreen size before sampling the colours.
        started = time.monotonic()
        double_tap(0.5)
        playing = wait(lambda state: state.get('rate', 0) > 0 and state.get('position', 0) > 3.4,
                       'centre double tap resume')
        observed['resume'] = {'sender': playing, 'native': wait_native_playback(
            lambda state: state['state'] == 'playing' and state['seconds'] > 3.4, 'centre double tap resume')}
        double_tap(0.5)
        paused = wait(lambda state: state.get('rate') == 0, 'centre double tap pause')
        if not 3.4 <= paused['position'] <= 3 + (time.monotonic() - started) + 1:
            raise RuntimeError('Centre double tap jumped the playback clock')
        observed['pause'] = paused_position(paused['position'], 'centre double tap pause')
        request('POST', '/scrub?position=3')
        paused_position(3, 'held before vertical gestures')

        # Vertical drags adjust the local level by 0.05 percentage points per
        # physical pixel. Check both overlays on a paused, unscaled frame.
        levels = observed['markerRedGreen'] = [marker_levels(*decode_frame(fullscreen_frame(viewport)))]
        for name, fraction in (('brightness', 0.2), ('volume', 0.8)):
            identifier = f'fullscreen-{name}-indicator'
            x = str(viewport['x'] + round(fraction * viewport['width']))
            values = observed[name] = []
            for source, destination, percent in ((y, y + 200, 90), (y + 200, y, 100)):
                offset = stream_path.stat().st_size
                shell('inputd-cli', 'swipe', x, str(source), x, str(destination))
                fullscreen_bounds(identifier, percent=percent)
                values.append(percent)
                fullscreen_bounds(identifier, visible=False)
                paused_position(3, f'{name} at {percent}%')
                if name == 'brightness':
                    levels.append(marker_levels(*decode_frame(fullscreen_frame(viewport))))
                elif args.volume and percent == 90:
                    # The sender started muted. Moving the local slider cannot
                    # unmute it. Restore -18 dB and check the combined gain.
                    if any(gain != 0 for gain in read_gains(offset)):
                        raise RuntimeError('Local volume overrode the muted sender')
                    observed['nativeGain'] = [set_volume(3, -18, 0.9 * 10 ** (-18 / 20))]
                else:
                    source_gain = 10 ** (-18 / 20) if args.volume else 1
                    observed.setdefault('nativeGain', []).append(wait_for_gain(offset, source_gain * percent / 100))
        if args.volume:
            observed['mutedAgain'] = set_volume(4, -144, 0)
        for initial, dimmed, restored in zip(*levels):
            if abs(dimmed / initial - 0.9) > 0.04 or abs(restored / initial - 1) > 0.02:
                raise RuntimeError(f'Unexpected change in the video brightness: {levels}')

    def check_fullscreen_scale():
        viewport = fullscreen_bounds('fullscreen-video')
        check_fullscreen_gestures(viewport)
        sizes = expected_sizes(viewport)
        observed = result['checks']['fullscreenScale'] = {'viewport': viewport}

        def capture(label, expected=None):
            measured = observed[label] = measure_video(fullscreen_frame(viewport), viewport)
            if expected and any(abs(a - b) > b * 0.03 for a, b in zip(measured, expected)):
                raise RuntimeError(f'{label}: expected video size {expected}, observed {measured}')
            return measured

        def wait_indicator():
            fullscreen_bounds('fullscreen-scale-indicator')
            fullscreen_bounds('fullscreen-scale-indicator', visible=False)

        # The system compositor retains the last decoded frame while paused.
        # Verify each choice on fresh frames without changing the held time.
        def resume():
            request('POST', '/rate?value=1')
            wait(lambda state: state.get('rate', 0) > 0 and state.get('position', 0) > 3.4)

        def hold():
            request('POST', '/rate?value=0')
            wait(lambda state: state.get('rate') == 0)
            request('POST', '/scrub?position=3')
            paused_position(3, 'paused after scaling')

        resume()
        initial = capture('fit', sizes['fit'])
        # Pinch inward during playback. The VVD accepts simultaneous pointer
        # paths in one swipe. The Appium driver serialises them into two taps.
        y = viewport['y'] + round(0.4 * viewport['height'])

        def pinch(start, end, label):
            path = []
            for fraction in (start, end, 1 - start, 1 - end):
                path.extend((str(viewport['x'] + round(fraction * viewport['width'])), str(y)))
            shell('inputd-cli', 'swipe', *path)
            # The zoom percentage only appears while the fingers are down.
            time.sleep(0.35)
            measured = capture(label)
            ratios = [a / b for a, b in zip(measured, initial)]
            if abs(ratios[0] - ratios[1]) > 0.04:
                raise RuntimeError(f'Pinch changed the aspect ratio: {initial} -> {measured}')
            return ratios[0]

        before = info()
        started = time.monotonic()
        if not 0.55 < pinch(0.30, 0.375, 'pinch') < 0.72:
            raise RuntimeError('Pinch did not shrink the video to about 62.5%')
        if result['osVersion'] != '1.1' and not 1.10 < pinch(0.40, 0.30, 'zoomIn') < 1.40:
            raise RuntimeError('Reverse pinch did not enlarge the video to about 125%')
        after = info()
        elapsed = time.monotonic() - started
        advanced = after['position'] - before['position']
        if after['rate'] <= 0 or advanced < 0.3 or abs(advanced - elapsed) > 1:
            raise RuntimeError('Pinching paused or jumped the playback clock')
        observed['pinchPlaying'] = wait_native_playback(
            lambda state: state['state'] == 'playing' and abs(state['seconds'] - after['position']) < 1,
            'continuous playback after pinch')
        hold()

        # Changing the scale must clear the previous pinch zoom.
        modes = ('crop', 'original', 'fit') if result['osVersion'] == '1.1' else ('stretch', 'crop', 'original', 'fit')
        for mode in modes:
            touch_button('fullscreen-scale')
            wait_indicator()
            paused_position(3, mode)
            resume()
            capture('fitAgain' if mode == 'fit' else mode, sizes[mode])
            hold()

    def set_volume(sequence, db, gain):
        offset = stream_path.stat().st_size
        payload = f'volume: {db}\r\n'.encode()
        header = (
            f'SET_PARAMETER rtsp://127.0.0.1/video RTSP/1.0\r\nCSeq: {sequence}\r\n'
            f'Content-Type: text/parameters\r\nContent-Length: {len(payload)}\r\n\r\n'
        ).encode()
        volume_client.sendall(header + payload)
        response = b''
        while b'\r\n\r\n' not in response:
            chunk = volume_client.recv(4096)
            if not chunk or len(response) + len(chunk) > 16384:
                raise RuntimeError('Invalid RTSP volume response')
            response += chunk
        if not response.startswith(b'RTSP/1.0 200 '):
            raise RuntimeError('RTSP volume command was rejected')
        return wait_for_gain(offset, gain)

    def read_gains(offset):
        with stream_path.open('rb') as log:
            log.seek(offset)
            values = re.findall(rb'(?:HtmlMediaElement::setVolumeLevel:|MediaPlayer: set volume)\s*([0-9.]+)', log.read())
        return [float(value) for value in values]

    def wait_for_gain(offset, gain):
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            levels = read_gains(offset)
            if levels and abs(levels[-1] - gain) < 0.000001:
                return levels[-1]
            time.sleep(0.15)
        raise RuntimeError(f'Player did not report the requested volume level {gain}')

    try:
        devices = run('exec', 'vda', 'devices')
        if not re.search(rf'^{re.escape(args.serial)}\s+device\b', devices, re.M):
            raise RuntimeError('VVD is not connected')
        if args.fullscreen_touch:
            created = shell(f'if test -e {TOOLKIT_FLAG}; then echo existing; '
                            f'else touch {TOOLKIT_FLAG} && echo enabled; fi').strip()
            if created == 'enabled':
                touch_cleanup.callback(shell, 'rm', '-f', TOOLKIT_FLAG)
        if component in shell('vlcm', 'list', '--app-id', component):
            shell('vlcm', 'terminate-app', '--pkg-id', package_id)
        run('run-app', str(args.vpkg.resolve()), component, '-d', args.serial, timeout=120)
        if args.fullscreen_touch:
            touch_session = appium('/session', {'capabilities': {'alwaysMatch': {
                'platformName': 'Kepler', 'appium:automationName': 'automation-toolkit/JSON-RPC',
                'kepler:device': f'vda://{args.serial}', 'kepler:appURL': component,
            }, 'firstMatch': [{}]}})['sessionId']
            touch_cleanup.callback(appium, f'/session/{touch_session}', method='DELETE')
        if args.approval:
            saved = shell('-c', component, 'if test -f /data/dlna-approval; then cat /data/dlna-approval; fi')
            if saved not in ('', '0', '1'):
                raise RuntimeError('Unexpected approval preference')
            saved_approval = saved
            shell('-c', component, 'printf 1 > /data/dlna-approval')
        if args.receiver_port is not None:
            saved = shell('-c', component, 'if test -f /data/airplay-port; then cat /data/airplay-port; else echo missing; fi')
            if saved.strip() != 'missing' and not re.fullmatch(r'[0-9]{1,5}', saved):
                raise RuntimeError('Unexpected AirPlay port preference')
            saved_port = saved.strip()
            shell('-c', component, f'printf {args.receiver_port} > /data/airplay-port')
        log_output = stream_path.open('w')
        log_stream = subprocess.Popen([sdk, 'exec', 'vda', '-s', args.serial, 'shell', 'loggingctl', 'log', '-f', '-v', package_id], stdout=log_output, stderr=subprocess.STDOUT)
        shell('-c', component, 'rm', '-f', '/data/airplay-port.json')
        open_receiver(shell, 'url')
        port = None
        for _ in range(30):
            try:
                port = json.loads(shell('-c', component, 'cat', '/data/airplay-port.json'))['port']
                break
            except (RuntimeError, json.JSONDecodeError):
                time.sleep(0.5)
        if not isinstance(port, int) or not 1 <= port <= 65535:
            raise RuntimeError('AirPlay URL listener did not start')
        if args.receiver_port is not None:
            if port != args.receiver_port:
                raise RuntimeError(f'Expected AirPlay on port {args.receiver_port}, found {port}')
            result['checks']['configuredReceiverPort'] = port
        requested_forwards = [(port, 'true')]
        if server is not None:
            requested_forwards.append((40881, 'false'))
        for number, direction in requested_forwards:
            run('device', 'start-port-forwarding', '--device', args.serial, '--port', str(number), '--forward', direction)
            forwards.append((number, direction))
        class AirPlayResponse(http.client.HTTPResponse):
            def begin(self):
                super().begin()
                # UxPlay's bodyless POST acknowledgements omit Content-Length.
                # Keep the AirPlay control session open instead of waiting for
                # EOF; playback-info still uses its explicit response length.
                if self._method == 'POST' and self.status == 200 and self.length is None:
                    self.length = 0
                    self.will_close = self.headers.get('Connection', '').lower() == 'close'
        client = http.client.HTTPConnection('127.0.0.1', port, timeout=5)
        client.response_class = AirPlayResponse
        start = 0 if args.live else 1
        fixture_url = args.https_fixture or f'http://127.0.0.1:40881/{location}'
        play = f'Content-Location: {fixture_url}\r\nStart-Position: {start}\r\n'.encode()
        if args.reverse_hls:
            reverse_client = socket.create_connection(('127.0.0.1', port), timeout=8)

        def start_playback():
            if reverse_client:
                return start_reverse_hls(reverse_client, session_id, start, 'http://127.0.0.1:40881',
                                         (fixture_dir / 'movie.m3u8').read_text(), request)
            request('POST', '/play', play)
            return None

        if args.approval:
            with ThreadPoolExecutor(max_workers=1) as pool:
                waiting = pool.submit(start_playback)
                time.sleep(0.8)
                if waiting.done() or media_requests:
                    raise RuntimeError('AirPlay did not wait for TV approval')
                shell('inputd-cli', 'button_press', 'KEY_RIGHT')
                shell('inputd-cli', 'button_press', 'KEY_ENTER')
                playlists = waiting.result(timeout=10)
            result['checks']['approvedPlayOnTv'] = True
        else:
            playlists = start_playback()
        if playlists:
            result['checks']['reversePlaylists'] = playlists
        # A currentTime setter can expose its target before native seeking
        # finishes. Require an advancing clock before issuing pause.
        result['checks']['playing'] = wait(lambda value: value.get('rate', 0) > 0 and value.get('position', 0) > start + 0.3)
        if args.volume:
            volume_client = socket.create_connection(('127.0.0.1', port), timeout=3)
            result['checks']['volume'] = set_volume(1, -18, 10 ** (-18 / 20))
            result['checks']['muted'] = set_volume(2, -144, 0)
        try:
            result['videoQuality'] = json.loads(shell('-c', component, 'cat', '/data/video-quality.json'))
        except (RuntimeError, json.JSONDecodeError):
            result['videoQuality'] = {'available': False}
        if not args.live:
            if args.media_key:
                shell('inputd-cli', 'button_press', 'KEY_PLAYPAUSE')
            else:
                request('POST', '/rate?value=0')
            paused = wait(lambda value: value.get('rate') == 0 and value.get('duration', 0) > 0)
            time.sleep(0.5)
            held = info()
            if abs(held['position'] - paused['position']) > 0.3:
                raise RuntimeError('Paused clock advanced')
            result['checks']['paused'] = held
            if args.download:
                before_downloads = download_files()
                if args.download == 'mp4':
                    hold_download.set()
                for key in ('KEY_LEFT', 'KEY_LEFT', 'KEY_LEFT', 'KEY_ENTER'):
                    shell('inputd-cli', 'button_press', key)
                if args.download == 'mp4':
                    if not download_requested.wait(5) or not partial_download_exists():
                        raise RuntimeError('The media worker did not start the cancellable download')
                    assert download_files() == before_downloads
                    shell('inputd-cli', 'button_press', 'KEY_ENTER')
                    deadline = time.monotonic() + 5
                    while partial_download_exists():
                        if time.monotonic() >= deadline:
                            raise RuntimeError('Cancelling did not discard the partial MP4')
                        time.sleep(0.2)
                    assert download_files() == before_downloads
                    hold_download.clear()
                    release_download.set()
                    # Re-anchor on Fullscreen, one button to the right of Disable.
                    for key in ('KEY_RIGHT',) * 4 + ('KEY_LEFT',) * 4 + ('KEY_ENTER',):
                        shell('inputd-cli', 'button_press', key)
                    result['checks']['cancelledDownloadRemovedPartial'] = True
                for _ in range(15):
                    created_downloads = download_files() - before_downloads
                    if created_downloads:
                        break
                    time.sleep(0.5)
                if len(created_downloads) != 1:
                    raise RuntimeError('The TV download action did not publish exactly one MP4')
                name = next(iter(created_downloads))
                downloaded = args.output / 'downloaded.mp4'
                binary = subprocess.run([sdk, 'exec', 'vda', '-s', args.serial, 'shell', '-c', component,
                                         'base64', f'/data/downloads/{name}'], check=True, capture_output=True, timeout=30)
                downloaded.write_bytes(base64.b64decode(binary.stdout))
                probe = subprocess.run(['ffprobe', '-v', 'error', '-show_streams', '-show_format', '-of', 'json', str(downloaded)],
                                       check=True, capture_output=True, timeout=20)
                data = json.loads(probe.stdout)
                codecs = {stream['codec_type']: stream['codec_name'] for stream in data['streams']}
                assert codecs == {'video': 'h264', 'audio': 'aac'} and float(data['format']['duration']) >= 7.5
                subprocess.run(['ffmpeg', '-nostdin', '-v', 'error', '-xerror', '-i', str(downloaded), '-f', 'null', '-'],
                               check=True, capture_output=True, timeout=30)
                result['checks']['downloaded'] = {'input': args.download, 'codecs': codecs, 'duration': float(data['format']['duration'])}
                if converted_fixture:
                    download = result['checks']['downloaded']
                    if args.download in VP8_FIXTURES:
                        download['videoConversion'] = check_video_conversion(converted_fixture, downloaded)
                    else:
                        original = packet_hashes(converted_fixture, 'v:0')
                        if not original or original != packet_hashes(downloaded, 'v:0'):
                            raise RuntimeError('Audio conversion unexpectedly changed the H.264 packets')
                        download['videoPacketsPreserved'] = len(original)
                    if args.download == 'vp8-aac':
                        original = packet_hashes(converted_fixture, 'a:0')
                        if not original or original != packet_hashes(downloaded, 'a:0'):
                            raise RuntimeError('Video conversion unexpectedly changed the AAC packets')
                        download['audioPacketsPreserved'] = len(original)
                    else:
                        download['audioPresentation'] = check_audio_presentation(
                            downloaded, converted_fixture, 'ffmpeg', 'ffprobe', gap=args.download == 'vorbis-gap')
            resume_at = held['position'] + 0.3
            # The Matroska fixtures can seek to the previous keyframe on VVD.
            # Precise remote seeking is checked with the indexed MP4 fixtures.
            if not converted_fixture:
                request('POST', '/scrub?position=3')
                result['checks']['seek'] = wait(lambda value: abs(value.get('position', 0) - 3) < 0.4)
                resume_at = 3.3
            if (args.fullscreen or args.seek_keys) and held['duration'] < 16:
                raise RuntimeError('Seek test fixture must be at least 16 seconds long')
            if args.fullscreen:
                # The preview focuses Disable. Opening fullscreen focuses Resume
                # between the two seek buttons on both editions.
                for label, keys, target in (
                    ('fullscreenOpened', ('RIGHT', 'ENTER'), 3),
                    ('fullscreenForward', ('RIGHT', 'ENTER'), 13),
                    ('fullscreenRewind', ('LEFT', 'LEFT', 'ENTER'), 3),
                ):
                    for key in keys:
                        shell('inputd-cli', 'button_press', 'KEY_' + key)
                    result['checks'][label] = paused_position(target, label)
                if args.fullscreen_touch:
                    drag_seek_bar(held['duration'])
                if args.fullscreen_scale:
                    check_fullscreen_scale()
                shell('inputd-cli', 'button_press', 'KEY_BACK')
                result['checks']['fullscreenBack'] = paused_position(3, 'fullscreenBack')
            if args.seek_keys:
                for label, key, target in (('fastForward', 'KEY_FASTFORWARD', 13),
                                           ('rewind', 'KEY_REWIND', 3),
                                           ('fastForwardAgain', 'KEY_FASTFORWARD', 13)):
                    shell('inputd-cli', 'button_press', key)
                    result['checks'][label] = paused_position(target, key)['sender']
                resume_at = 13.3
            if args.media_key:
                shell('inputd-cli', 'button_press', 'KEY_PLAYPAUSE')
            else:
                request('POST', '/rate?value=1')
            result['checks']['resumed'] = wait(lambda value: value.get('rate', 0) > 0 and value.get('position', 0) > resume_at)
            if args.fullscreen:
                result['checks']['resumedAfterFullscreen'] = wait_native_playback(
                    lambda state: state['state'] == 'playing' and state['seconds'] > resume_at,
                    'continued playback after exiting fullscreen')
            if args.media_key:
                result['checks']['mediaKey'] = True
            request('POST', '/stop')
            result['checks']['stopped'] = wait(lambda value: value.get('rate') == 0 and value.get('duration') == 0)
        if server is not None and not any(value['body'] for value in media_requests):
            raise RuntimeError('The system player did not request the media')
        if args.reverse_hls and not any(value['body'] and value['file'].endswith('.ts') for value in media_requests):
            raise RuntimeError('AirPlay did not play any segment from the reverse playlists')
        shell('inputd-cli', 'button_press', 'KEY_BACK')
        result['checks']['released'] = wait_native_playback(lambda state: state['state'] == 'released', 'release')
        if converted_fixture:
            for key in ('BACK', 'RIGHT', 'ENTER', 'DOWN', 'DOWN', 'ENTER', 'ENTER'):
                shell('inputd-cli', 'button_press', 'KEY_' + key)
            result['checks']['convertedLibraryPlayback'] = wait_native_playback(
                lambda state: state['state'] == 'playing' and state['seconds'] > 0.4, 'converted download playback')
            shell('inputd-cli', 'button_press', 'KEY_BACK')
            wait_native_playback(lambda state: state['state'] == 'released', 'release from the download player')
        if args.edition == 'deat':
            shell('-c', component, 'test ! -e /data/downloads && test ! -e /data/recordings')
            result['checks']['noMediaStorageCreated'] = True
        result['mediaRequests'] = media_requests
        result['passed'] = True
        print(json.dumps(result, indent=2))
    except Exception as error:
        result.update(passed=False, error=str(error), mediaRequests=media_requests)
        try:
            result['playbackDiagnostic'] = json.loads(shell('-c', component, 'cat', '/data/playback-state.json'))
        except Exception:
            pass
        try:
            (args.output / 'receiver.log').write_text(shell('loggingctl', 'log', '-v', package_id))
        except Exception:
            pass
        raise
    finally:
        release_download.set()
        try:
            touch_cleanup.close()
        except Exception as cleanup_error:
            result['touchCleanupError'] = str(cleanup_error)
        if before_downloads is not None:
            try:
                for name in download_files() - before_downloads:
                    shell('-c', component, 'rm', '-f', f'/data/downloads/{name}')
            except (RuntimeError, subprocess.TimeoutExpired) as cleanup_error:
                result['downloadCleanupError'] = str(cleanup_error)
        if saved_approval is not None:
            restore = f'printf {saved_approval} > /data/dlna-approval' if saved_approval else 'rm -f /data/dlna-approval'
            shell('-c', component, restore)
        if saved_port is not None:
            restore = 'rm -f /data/airplay-port' if saved_port == 'missing' else f'printf {saved_port} > /data/airplay-port'
            shell('-c', component, restore)
        if log_stream:
            log_stream.terminate()
            try:
                log_stream.wait(timeout=5)
            except subprocess.TimeoutExpired:
                log_stream.kill()
                log_stream.wait(timeout=5)
        if log_output:
            log_output.close()
        if client:
            client.close()
        if reverse_client:
            reverse_client.close()
        if volume_client:
            volume_client.close()
        for number, direction in reversed(forwards):
            try:
                run('device', 'stop-port-forwarding', '--device', args.serial, '--port', str(number), '--forward', direction)
            except Exception:
                pass
        if server is not None:
            server.shutdown()
            server.server_close()
        if result.get('passed') is False:
            try:
                shell('vlcm', 'terminate-app', '--pkg-id', package_id)
            except RuntimeError:
                pass
        (args.output / 'result.json').write_text(json.dumps(result, indent=2) + '\n')
        (args.output / 'commands.json').write_text(json.dumps(history, indent=2) + '\n')

if __name__ == '__main__':
    main()
