#!/usr/bin/env python3
"""Verify PIN-paired AirPlay URL playback on the combined receiver of an isolated VVD.

Use Python with cryptography and a local Kepler Appium server with response logging
disabled. HLS uses ffmpeg to remux the bundled MP4 fixture. Only the test outcome
and check names are written to disk.
"""
import argparse
from contextlib import ExitStack, closing
from functools import partial
import http.client
import json
from pathlib import Path
import plistlib
import re
import subprocess
import time
from urllib.request import ProxyHandler, Request, build_opener
import uuid
import xml.etree.ElementTree as ET

from test_vega_airplay_url import ROOT, start_reverse_hls
from test_vega_hub_audio import (AUDIO, DEFAULT_ADVERTISEMENT, PORT, TOOLKIT, VIDEO, CheckFailed,
                                 check_discovery, pair, rtsp, send_track, start_stream, temporary_preference, wait_for)
from test_vega_receiver_hub import HOST, MEDIA_PORT, serve_fixture
from test_vega_touch import center
from vega_receiver_navigation import open_receiver

PLAYER = '/data/playback-state.json'
BASE = f'http://{HOST}:{MEDIA_PORT}'
# The second path lets us verify a replacement in the same AirPlay session.
MEDIA_PATH = '/fcast'


def request(peer, method, path, body=b'', content_type='text/parameters', *, session_id, expected=(200,)):
    """Switch the paired RTSP connection to HTTP, retaining its buffered reader."""
    session = f'X-Apple-Session-ID: {session_id}\r\n' if session_id else ''
    upgrade = ('Connection: Upgrade\r\nUpgrade: PTTH/1.0\r\nX-Apple-Purpose: event\r\n'
               if path == '/reverse' else '')
    peer.socket.sendall(
        (f'{method} {path} HTTP/1.1\r\nHost: {HOST}\r\n{session}{upgrade}'
         f'Content-Type: {content_type}\r\nContent-Length: {len(body)}\r\n\r\n').encode('ascii') + body)
    status = peer.stream.readline(4096).split()
    if len(status) < 2 or status[0] != b'HTTP/1.1' or int(status[1]) not in expected:
        raise CheckFailed('Unexpected AirPlay HTTP response')
    headers = http.client.parse_headers(peer.stream)
    # UxPlay omits the length on empty POST acknowledgements.
    size = int(headers.get('Content-Length', '0'))
    if not 0 <= size <= 65536 or headers.get('Transfer-Encoding'):
        raise CheckFailed('Invalid AirPlay HTTP response size')
    data = peer.stream.read(size)
    if len(data) != size:
        raise CheckFailed('Truncated AirPlay HTTP response')
    return data


def reverse_playlist(fetched):
    # Read the generated VOD playlist on the host before forwarding starts.
    # The receiver only gets /master.m3u8 and /variant.m3u8 via /event and
    # /action. Neither path exists at the fixture HTTP server.
    with closing(http.client.HTTPConnection(HOST, MEDIA_PORT, timeout=5)) as client:
        client.request('GET', f'{MEDIA_PATH}/stream.m3u8')
        response = client.getresponse()
        if response.status != 200:
            raise CheckFailed('Could not prepare the HLS sender')
        playlist = response.read().decode()
    fetched.clear()
    if '#EXT-X-ENDLIST' not in playlist or not re.search(r'^stream\d+\.ts$', playlist, re.M):
        raise CheckFailed('Invalid HLS sender fixture')
    return playlist.replace('\nstream', f'\n{BASE}{MEDIA_PATH}/stream')


def check_playback(control, unpaired, read, checks, replace=None, *, local_stop=False):
    def info():
        return plistlib.loads(control('GET', '/playback-info'))

    def playing(after):
        try:
            return wait_for(info, lambda s: s.get('rate', 0) > 0 and s.get('position', 0) > after and
                            s.get('duration', 0) > 5, 'advancing AirPlay playback', timeout=20)
        except CheckFailed:
            native = read(PLAYER).get('state')
            if native in ('error', 'loading', 'playing', 'paused', 'ended', 'released'):
                raise CheckFailed(f'Playback did not advance with native player {native}') from None
            raise

    started = playing(1.3)
    # This is a second socket with the same session ID but no PIN exchange.
    unpaired('POST', '/stop', expected=(470,))
    control('POST', '/stop', session_id=str(uuid.uuid4()), expected=(400,))
    if b'#EXTM3U' in unpaired('GET', '/master.m3u8', expected=(403, 404, 470), session_id=None):
        raise CheckFailed('An unpaired client received the playlist')
    playing(started['position'] + 0.3)
    wait_for(lambda: read(PLAYER), lambda s: s.get('state') == 'playing' and s.get('seconds', 0) > 1,
             'native URL playback')
    checks['unpairedStopRejected'] = True
    checks['wrongSessionRejected'] = True
    checks['noPublicPlaylist'] = True
    checks['playing'] = True

    control('POST', '/rate?value=0')
    paused = wait_for(info, lambda s: s.get('rate') == 0 and s.get('duration', 0) > 0, 'AirPlay pause')
    native_pause = wait_for(lambda: read(PLAYER), lambda s: s.get('state') == 'paused', 'native pause')
    settled = info()
    time.sleep(0.5)
    held = info()
    if (settled['rate'] != 0 or held['rate'] != 0 or abs(held['position'] - settled['position']) > 0.3 or
            abs(held['position'] - paused['position']) > 0.3):
        checks['pauseTiming'] = {
            'initial': paused['position'], 'native': native_pause.get('seconds'),
            'settled': settled['position'], 'held': held['position'], 'rate': held['rate'],
        }
        raise CheckFailed('Paused playback clock advanced')
    checks['paused'] = True

    target = 3 if abs(held['position'] - 3) > 0.8 else 5
    control('POST', f'/scrub?position={target}')
    wait_for(info, lambda s: s.get('rate') == 0 and abs(s.get('position', 0) - target) < 0.4,
             'paused AirPlay seek')
    wait_for(lambda: read(PLAYER), lambda s: s.get('state') == 'paused' and abs(s.get('seconds', 0) - target) < 0.4,
             'paused native seek')
    checks['seek'] = True
    control('POST', '/rate?value=1')
    playing(target + 0.3)
    wait_for(lambda: read(PLAYER), lambda s: s.get('state') == 'playing' and s.get('seconds', 0) > target + 0.3,
             'native resume')
    checks['resumed'] = True
    if replace:
        replace()
        playing(0.3)
        wait_for(lambda: read(PLAYER), lambda s: s.get('state') == 'playing', 'replacement playback')
        checks['replaced'] = True
    if not local_stop:
        control('POST', '/stop')
        wait_for(info, lambda s: s.get('rate') == 0 and s.get('duration') == 0, 'AirPlay stop')
        checks['stopped'] = True


def play_direct(control, filename, prefix, start=0):
    body = f'Content-Location: {BASE}/{prefix}/{filename}\r\nStart-Position: {start}\r\n'.encode()
    control('POST', '/play', body)


def play_reverse(reverse, session_id, playlist, control):
    observed = start_reverse_hls(reverse.socket, session_id, 1, BASE, playlist, control)
    if observed != ['/master.m3u8', '/variant.m3u8']:
        raise CheckFailed('The sender did not provide both reverse playlists')


def reject_delayed_commands(control):
    for path in ('/scrub?position=4', '/rate?value=1', '/stop'):
        control('POST', path, expected=(409,))


def wait_for_replay(control, read, previous=None):
    def info():
        return plistlib.loads(control('GET', '/playback-info'))

    started = wait_for(info, lambda s: s.get('rate', 0) > 0 and s.get('position', 0) > 1.3 and
                       s.get('duration', 0) > 5, 'playback after local stop', timeout=20)
    if previous:
        reject_delayed_commands(previous)
        previous('GET', '/playback-info', expected=(409,))
    wait_for(info, lambda s: s.get('rate', 0) > 0 and s.get('position', 0) > started['position'] + 0.3,
             'advancing playback after local stop')
    wait_for(lambda: read(PLAYER), lambda s: s.get('state') == 'playing' and s.get('seconds', 0) > 1,
             'native playback after local stop')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--vpkg', required=True, type=Path)
    parser.add_argument('--edition', choices=('general', 'deat'), default='general')
    parser.add_argument('--expect-os')
    parser.add_argument('--appium-port', type=int, default=4723)
    parser.add_argument('--reverse-hls', action='store_true', help='Pair both sockets and serve playlists over PTTH')
    parser.add_argument('--local-stop', action='store_true',
                        help='Stop with Back, then replay and test touch or a new reverse HLS session')
    parser.add_argument('--advertise', choices=('video', 'audio'),
                        help='Advertise just video or just audio and AAC on the combined receiver')
    parser.add_argument('--output', type=Path, default=Path('build/vega-hub-url'))
    args = parser.parse_args()
    if not re.fullmatch(r'emulator-[0-9]+', args.serial) or not args.vpkg.is_file():
        parser.error('Supply an isolated emulator-N VVD and its built Vega package')
    if not 1 <= args.appium_port <= 65535:
        parser.error('Invalid local Appium port')
    if args.advertise == 'audio' and (args.local_stop or args.reverse_hls):
        parser.error('The audio-only scenario rejects both direct URLs and reverse HLS')
    try:
        from legacy_pin_client import Client
    except ModuleNotFoundError:
        parser.error('Use a Python environment with cryptography installed')
    args.output.mkdir(parents=True, exist_ok=True)
    package = 'com.buzincast.tv.deat' if args.edition == 'deat' else 'com.buzincast.tv'
    component = package + '.main'
    http_local = build_opener(ProxyHandler({}))
    checks = {}
    report = {'passed': False, 'edition': args.edition, 'checks': checks, 'physicalValidation': False}

    def vega(*command, timeout=30, data=None):
        return subprocess.run(['vega', *command], input=data, capture_output=True,
                              check=True, timeout=timeout).stdout.decode()

    def shell(*command, **options):
        return vega('exec', 'vda', '-s', args.serial, 'shell', '-T', *command, **options)

    def app(*command, **options):
        return shell('-c', component, *command, **options)

    def disable(name):
        return temporary_preference(cleanup, app, name, 0)

    def read(path):
        return json.loads(app(f'if test -f {path}; then cat {path}; fi') or '{}')

    def appium(path, body=None, method=None):
        request = Request(f'http://127.0.0.1:{args.appium_port}{path}',
                          data=json.dumps(body).encode() if body is not None else None,
                          headers={'Content-Type': 'application/json'}, method=method)
        with http_local.open(request, timeout=20) as response:
            return json.load(response)['value']

    def screen():
        tree = ET.fromstring(appium(f'/session/{session}/source'))
        return tree.find(f".//app[@appName='{package}']")

    def texts():
        root = screen()
        return [] if root is None else [node.text or '' for node in root.iter('text')]

    def terminate():
        if component in shell('vlcm', 'list', '--app-id', component):
            shell('vlcm', 'terminate-app', '--pkg-id', package)

    def welcome():
        wait_for(texts, lambda labels: ready.intersection(labels), 'receiver ready screen')
        if read(PORT).get('port') != port:
            raise CheckFailed('AirPlay listener changed')

    def stop_locally(control, touch=False):
        def stop_button():
            root = screen()
            if root is None:
                return None
            button = root.find(".//*[@test_id='hub-stop-video']")
            if button is not None and min(int(button.get(key, 0)) for key in ('width', 'height')) > 0:
                return button.attrib

        def info():
            return plistlib.loads(control('GET', '/playback-info'))

        def stopped(state):
            return all(state.get(key) == 0 for key in ('position', 'duration', 'rate'))

        def native_stopped(state):
            return state.get('state') == 'stopped' and state.get('seconds') == 0

        button = wait_for(stop_button, bool, 'the hub Stop video button', timeout=5)
        if info().get('rate', 0) <= 0:
            raise CheckFailed('The video was no longer playing before local stop')
        if touch:
            shell('inputd-cli', 'touch', *map(str, center(button)), 'short')
        else:
            shell('inputd-cli', 'button_press', 'KEY_BACK')
        welcome()
        wait_for(info, stopped, 'zero position, duration and rate after local stop')
        wait_for(lambda: read(PLAYER), native_stopped, 'stopped native player at zero')
        reject_delayed_commands(control)
        time.sleep(0.4)  # Allow the receiver's next state publication.
        if not stopped(info()) or not native_stopped(read(PLAYER)):
            raise CheckFailed('Delayed controls changed playback after local stop')
        welcome()
        checks['touchStoppedVideo' if touch else 'backStoppedVideo'] = True
        checks['delayedCommandsRejected'] = True

    stage = 'VVD startup'
    try:
        if not re.search(rf'^{re.escape(args.serial)}\s+device\b', vega('exec', 'vda', 'devices'), re.M):
            raise CheckFailed('Requested VVD is unavailable')
        version = re.search(r'^OS_VERSION="?([\d.]+)"?\s*$', shell('cat', '/etc/os-release'), re.M)
        report['osVersion'] = version[1] if version else None
        if args.expect_os and args.expect_os != report['osVersion']:
            raise CheckFailed('Unexpected Vega OS version')
        hls = args.reverse_hls or (report['osVersion'] or '').startswith('1.')
        report['media'] = 'reverse-hls' if args.reverse_hls else 'hls' if hls else 'mp4'
        with ExitStack() as cleanup:
            stage = 'local media preparation'
            fetched = serve_fixture(cleanup, hls)
            playlist = reverse_playlist(fetched) if args.reverse_hls else None
            if shell(f'if ! test -e {TOOLKIT}; then touch {TOOLKIT} && echo created; fi').strip() == 'created':
                cleanup.callback(shell, 'rm', '-f', TOOLKIT)
            terminate()
            stage = 'package launch'
            vega('run-app', str(args.vpkg.resolve()), component, '-d', args.serial, timeout=120)
            cleanup.callback(terminate)
            stage = 'receiver preferences'
            auto = disable('airplay-auto-start')
            background = disable('airplay-audio-background')
            disable('receiver-protocols')
            disable('dlna-approval')
            disable('airplay-port')
            disable('airplay-allow-new-sender')
            advertisement = {'video': 17, 'audio': 20}.get(args.advertise)
            temporary_preference(cleanup, app, 'airplay-advertisement', advertisement)
            if auto or background:
                terminate()
                vega('device', 'launch-app', '--device', args.serial, '--appName', component)
            stage = 'Appium and receiver startup'
            session = appium('/session', {'capabilities': {'alwaysMatch': {
                'platformName': 'Kepler', 'appium:automationName': 'automation-toolkit/JSON-RPC',
                'kepler:device': f'vda://{args.serial}', 'kepler:appURL': component,
            }, 'firstMatch': [{}]}})['sessionId']
            cleanup.callback(appium, f'/session/{session}', method='DELETE')
            i18n = ROOT / 'vega/src/i18n'
            nav = json.loads((i18n / 'navigation.json').read_text())
            strings = json.loads((i18n / 'fireosStrings.json').read_text())
            ready = {row['receiverReady'] for row in strings.values() if 'receiverReady' in row}
            wait_for(texts, lambda labels: any(row['receive'] in labels and row['about'] in labels
                                               for row in nav.values()), 'the home menu')
            app('rm', '-f', PORT, AUDIO, VIDEO, PLAYER)
            open_receiver(shell, 'hub')
            port = wait_for(lambda: read(PORT), lambda s: 0 < s.get('port', 0) <= 65535, 'AirPlay listener')['port']
            welcome()
            if port == MEDIA_PORT:
                raise CheckFailed('Fixture and listener ports conflict')
            for number, direction in ((port, 'true'), (MEDIA_PORT, 'false')):
                forward = ('--device', args.serial, '--port', str(number), '--forward', direction)
                vega('device', 'start-port-forwarding', *forward)
                cleanup.callback(vega, 'device', 'stop-port-forwarding', *forward)

            session_id = str(uuid.uuid4())

            def unpaired(method, path, body=b'', expected=(470,), session_id=session_id):
                with Client(port) as guest:
                    return request(guest, method, path, body, session_id=session_id, expected=expected)

            stage = 'discovery and pairing requirement'
            with Client(port) as probe:
                check_discovery(probe, advertisement or DEFAULT_ADVERTISEMENT)
            checks['advertised'] = args.advertise or 'default'
            stage = 'unpaired URL commands'
            filename = 'stream.m3u8' if hls else 'stream.mp4'
            play = f'Content-Location: {BASE}{MEDIA_PATH}/{filename}\r\nStart-Position: 1\r\n'.encode()
            unpaired('POST', '/play', play)
            unpaired('GET', '/playback-info')
            if args.reverse_hls or args.advertise == 'audio':
                unpaired('POST', '/reverse')
            if fetched:
                raise CheckFailed('An unpaired request loaded media')
            checks['unpairedCommandsRejected'] = True

            def exercise_video(channels):
                nonlocal stage
                stage = 'control channel pairing'
                peer = channels.enter_context(Client(port))
                pair(peer, texts)
                control = partial(request, peer, session_id=session_id)
                checks['pairedControl'] = True
                if args.advertise == 'audio':
                    stage = 'disabled video routes'
                    control('POST', '/play', play, expected=(403,))
                    control('POST', '/reverse', expected=(403,))
                    welcome()
                    if fetched:
                        raise CheckFailed('The receiver loaded a URL with video off')
                    checks['disabledVideoRejected'] = True
                    return
                if args.reverse_hls:
                    stage = 'reverse channel pairing'
                    reverse = channels.enter_context(Client(port))
                    pair(reverse, texts)
                    checks['pairedReverse'] = True
                    stage = 'reverse HLS exchange'
                    play_reverse(reverse, session_id, playlist, control)
                    checks['reversePlaylists'] = True
                else:
                    stage = 'direct URL playback'
                    play_direct(control, filename, 'fcast', 1)

                def replace():
                    play_direct(control, filename, 'castv2')
                    wait_for(lambda: fetched, lambda paths: f'/castv2/{filename}' in paths, 'replacement URL')

                stage = 'AirPlay and native playback controls'
                check_playback(control, unpaired, read, checks, None if args.reverse_hls else replace,
                               local_stop=args.local_stop)
                if hls and f'{MEDIA_PATH}/stream0.ts' not in fetched:
                    raise CheckFailed('No HLS segment fetched from the sender')
                if args.reverse_hls:
                    if any(path.endswith('.m3u8') for path in fetched):
                        raise CheckFailed('The receiver used a direct playlist instead of the reverse sender')
                elif f'{MEDIA_PATH}/{filename}' not in fetched:
                    raise CheckFailed('The receiver did not load the direct URL')
                checks['fixtureFetched'] = True
                if args.local_stop:
                    stage = 'stop video with Back'
                    stop_locally(control)
                stage = 'receiver ready after URL'
                welcome()
                checks['readyAfterStop'] = True
                if args.local_stop and args.reverse_hls:
                    # Keep both old sockets open while a freshly paired sender
                    # takes over. A distinct segment path proves the new playlist ran.
                    stage = 'new paired reverse HLS session after Back'
                    next_id = str(uuid.uuid4())
                    with Client(port) as next_peer, Client(port) as next_reverse:
                        pair(next_peer, texts)
                        pair(next_reverse, texts)
                        next_control = partial(request, next_peer, session_id=next_id)
                        play_reverse(next_reverse, next_id, playlist.replace('/fcast/', '/castv2/'), next_control)
                        wait_for_replay(next_control, read, previous=control)
                        if '/castv2/stream0.ts' not in fetched or any(path.endswith('.m3u8') for path in fetched):
                            raise CheckFailed('The new reverse sender did not supply the replay')
                        checks['reverseReplayedAfterBack'] = True
                        checks['priorSessionRejected'] = True
                        next_control('POST', '/stop')
                        welcome()
                elif args.local_stop:
                    stage = 'replay on the same control connection after Back'
                    play_direct(control, filename, 'fcast', 1)
                    wait_for_replay(control, read)
                    checks['directReplayedAfterBack'] = True
                    stage = 'stop video by touch'
                    stop_locally(control, touch=True)
                elif args.reverse_hls:
                    # Leave the old client's socket open. A new sender should
                    # still be able to reserve the return channel after /stop.
                    stage = 'new reverse channel after stop'
                    with Client(port) as another:
                        pair(another, texts)
                        request(another, 'POST', '/reverse', session_id=str(uuid.uuid4()), expected=(101,))
                    checks['reverseReleased'] = True
                else:
                    stage = 'playlist removal'
                    play_direct(control, filename, 'fcast')
                    wait_for(lambda: read(PLAYER), lambda s: s.get('state') == 'playing' and
                             s.get('seconds', 0) > 0.3, 'video before playlist removal')
                    remove = plistlib.dumps({'type': 'playlistRemove', 'params': {
                        'item': {'uuid': session_id},
                    }}, fmt=plistlib.FMT_BINARY)
                    control('POST', '/action', remove, 'application/x-apple-binary-plist')
                    welcome()
                    checks['playlistRemoved'] = True

            with ExitStack() as channels:
                exercise_video(channels)

            # Music visibility affects discovery only. A paired RTSP sender
            # must still be able to use the underlying audio transport.
            stage = 'paired music after URL'
            with Client(port) as audio:
                start_stream(audio, texts, using_screen=False)
                send_track(audio, 'VVD After URL')
                wait_for(lambda: read(AUDIO), lambda s: s.get('musicActive') is True and
                         s.get('phase') != 'error', 'music after video')
                wait_for(texts, lambda labels: any('VVD After URL' in label for label in labels),
                         'music metadata after video')
                rtsp(audio, 'TEARDOWN', {'streams': [{'type': 96}]})
                wait_for(lambda: read(AUDIO), lambda s: s.get('musicActive') is False and
                         s.get('released') is True, 'music release')
            welcome()
            checks['pairedMusicOnSameListener'] = True
            if args.advertise == 'audio' and fetched:
                raise CheckFailed('Disabled video fetched media during music')
            stage = 'receiver shutdown'
            shell('inputd-cli', 'button_press', 'KEY_BACK')
            wait_for(lambda: read(PLAYER), lambda s: s.get('state') == 'released', 'native player release')
            wait_for(lambda: read(PORT), lambda s: not s, 'listener shutdown')
            checks['stoppedOnBack'] = True
            stage = 'VVD cleanup'
        checks['receiverPreferencesRestored'] = True
        report['passed'] = True
    except Exception as error:
        # Never serialize raw Appium, pairing, process, URL or protocol exceptions.
        reason = str(error) if isinstance(error, CheckFailed) else type(error).__name__
        report['error'] = f'{stage} failed ({reason})'
        raise SystemExit(report['error']) from None
    finally:
        (args.output / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
