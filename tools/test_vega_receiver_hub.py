#!/usr/bin/env python3
"""Verify simultaneous receivers and FCast to Cast V2 playback handoff on an isolated VVD."""
import argparse
from contextlib import ExitStack, closing
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import socket
import ssl
import struct
import subprocess
import tempfile
import threading
import time
import xml.etree.ElementTree as ET

from test_vega_airplay_url import DEFAULT_MEDIA_FILE
from test_vega_cast_v2 import Controller, MEDIA_PORT, RECEIVER
from vega_receiver_navigation import open_receiver

HOST = '127.0.0.1'
PORT_FILES = {'airplay': '/data/airplay-video-port.json', 'dlna': '/data/dlna-port.json',
              'castv2': '/data/cast-v2-port.json'}


def wait_for(read, matches, description, timeout=15):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        try:
            last = read()
            if matches(last):
                return last
        except json.JSONDecodeError:
            pass  # The native listener may still be writing its port report.
        time.sleep(0.15)
    raise RuntimeError(f'Timed out waiting for {description}, last observation {last!r}')


def serve_fixture(stack, hls):
    if hls:
        with tempfile.TemporaryDirectory() as folder:
            subprocess.run(['ffmpeg', '-hide_banner', '-loglevel', 'error', '-i', str(DEFAULT_MEDIA_FILE),
                            '-c', 'copy', '-f', 'hls', '-hls_time', '2', '-hls_list_size', '0',
                            '-hls_playlist_type', 'vod', 'stream.m3u8'], cwd=folder, check=True, timeout=20)
            files = {path.name: (path.read_bytes(), 'video/mp2t') for path in Path(folder).glob('stream*.ts')}
            files['stream.m3u8'] = ((Path(folder) / 'stream.m3u8').read_bytes(), 'application/x-mpegURL')
    else:
        files = {'stream.mp4': (DEFAULT_MEDIA_FILE.read_bytes(), 'video/mp4')}
    media = {f'/{protocol}/{name}': item for name, item in files.items() for protocol in ('fcast', 'castv2', 'dlna')}
    fetched = set()

    class Media(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_HEAD(self):
            self.serve(False)

        def do_GET(self):
            self.serve(True)

        def serve(self, body):
            if self.path not in media:
                self.send_error(404)
                return
            sample, mime = media[self.path]
            start, end = 0, len(sample) - 1
            requested = self.headers.get('Range')
            if requested:
                bounds = re.fullmatch(r'bytes=(\d+)-(\d*)', requested)
                if not bounds:
                    self.send_error(416)
                    return
                start = int(bounds[1])
                end = min(end, int(bounds[2])) if bounds[2] else end
                if start > end:
                    self.send_error(416)
                    return
            self.send_response(206 if requested else 200)
            self.send_header('Content-Type', mime)
            self.send_header('Access-Control-Allow-Origin', '*')
            self.send_header('Accept-Ranges', 'bytes')
            self.send_header('Content-Length', str(end - start + 1))
            if requested:
                self.send_header('Content-Range', f'bytes {start}-{end}/{len(sample)}')
            self.end_headers()
            if body:
                fetched.add(self.path)
                try:
                    self.wfile.write(sample[start:end + 1])
                except (BrokenPipeError, ConnectionResetError):
                    pass

    server = stack.enter_context(ThreadingHTTPServer((HOST, MEDIA_PORT), Media))
    threading.Thread(target=server.serve_forever, daemon=True).start()
    stack.callback(server.shutdown)
    return fetched


def check_airplay(port):
    with socket.create_connection((HOST, port), timeout=5) as peer:
        peer.sendall(b'OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n')
        with peer.makefile('rb') as stream:
            status = stream.readline(256)
            if not status.startswith(b'RTSP/1.0 200 '):
                raise RuntimeError(f'AirPlay OPTIONS failed with {status!r}')


def check_dlna(port):
    with closing(http.client.HTTPConnection(HOST, port, timeout=5)) as client:
        client.request('GET', '/desc.xml')
        response = client.getresponse()
        if response.status != 200:
            raise RuntimeError(f'DLNA device description returned {response.status}')
        device = ET.fromstring(response.read()).findtext('.//{urn:schemas-upnp-org:device-1-0}deviceType')
        if device != 'urn:schemas-upnp-org:device:MediaRenderer:1':
            raise RuntimeError('DLNA listener did not identify as a media renderer')


def send_fcast(client, opcode, body=None):
    packet = bytes([opcode]) + (b'' if body is None else json.dumps(body).encode())
    client.sendall(struct.pack('<I', len(packet)) + packet)


def expect_fcast(stream, opcode, matches=lambda _: True):
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        header = stream.read(4)
        if len(header) != 4:
            raise RuntimeError('FCast controller disconnected')
        size, = struct.unpack('<I', header)
        if not 1 <= size <= 32000:
            raise RuntimeError('Invalid FCast frame length')
        packet = stream.read(size)
        if len(packet) != size:
            raise RuntimeError('Truncated FCast frame')
        body = json.loads(packet[1:]) if size > 1 else None
        if packet[0] == 9 and opcode != 9:
            raise RuntimeError(f'FCast playback failed with {body}')
        if packet[0] == opcode and matches(body):
            return body
    raise RuntimeError(f'FCast did not return the expected state for opcode {opcode}')


def connect_controllers(stack, ports, checks):
    fcast = stack.enter_context(socket.create_connection((HOST, ports['fcast']), timeout=8))
    stream = stack.enter_context(fcast.makefile('rb'))
    expect_fcast(stream, 11, lambda body: body['version'] == 2)
    send_fcast(fcast, 11, {'version': 2})
    send_fcast(fcast, 12)
    expect_fcast(stream, 13)
    checks['fcastPong'] = True

    # The isolated VVD receiver generates a local, self-signed Cast certificate.
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    peer = stack.enter_context(socket.create_connection((HOST, ports['castv2']), timeout=8))
    cast = Controller(stack.enter_context(context.wrap_socket(peer)))
    cast.send('tp.heartbeat', RECEIVER, {'type': 'PING'})
    if cast.receive() != {'type': 'PONG'}:
        raise RuntimeError('Missing Cast V2 heartbeat')
    cast.send('tp.connection', RECEIVER, {'type': 'CONNECT'})
    if cast.command('receiver', RECEIVER, 'GET_STATUS')['status']['applications']:
        raise RuntimeError('Expected idle Cast V2 receiver')
    checks['castV2Pong'] = True
    return fcast, stream, cast


def dlna_transport(port, action, **values):
    service = 'urn:schemas-upnp-org:service:AVTransport:1'
    soap = 'http://schemas.xmlsoap.org/soap/envelope/'
    root = ET.Element(f'{{{soap}}}Envelope')
    request = ET.SubElement(ET.SubElement(root, f'{{{soap}}}Body'), f'{{{service}}}{action}')
    ET.SubElement(request, 'InstanceID').text = '0'
    for name, value in values.items():
        ET.SubElement(request, name).text = value
    with closing(http.client.HTTPConnection(HOST, port, timeout=5)) as client:
        client.request('POST', '/ctl/avt', ET.tostring(root),
                       {'Content-Type': 'text/xml', 'SOAPACTION': f'"{service}#{action}"'})
        response = client.getresponse()
        if response.status != 200:
            raise RuntimeError(f'DLNA {action} returned {response.status}')
        body = ET.fromstring(response.read()).find(f'{{{soap}}}Body')
        return {node.tag: node.text for node in body[0]}


def check_handoff(fcast, stream, cast, fetched, native_state, checks, hls, stop_video, dlna_port):
    filename, mime = ('stream.m3u8', 'application/x-mpegURL') if hls else ('stream.mp4', 'video/mp4')

    def verify_fetch(protocol):
        prefix = f'/{protocol}/'
        if prefix + filename not in fetched or (hls and prefix + 'stream0.ts' not in fetched):
            raise RuntimeError(f'{protocol} did not fetch its media, received {sorted(fetched)}')
        checks[protocol + 'Fetched'] = True

    base = f'http://{HOST}:{MEDIA_PORT}'
    send_fcast(fcast, 1, {'container': mime, 'url': base + '/fcast/' + filename})
    expect_fcast(stream, 6, lambda body: body['state'] == 1 and body['time'] >= 0.5)
    checks['fcastPlaying'] = native_state('playing', 0.5)
    verify_fetch('fcast')

    launch = cast.command('receiver', RECEIVER, 'LAUNCH', appId='CC1AD845')
    transport = launch['status']['applications'][0]['transportId']
    cast.send('tp.connection', transport, {'type': 'CONNECT'})
    url = base + '/castv2/' + filename
    loaded = cast.command('media', transport, 'LOAD', media={'contentId': url, 'contentType': mime})
    session = loaded['status'][0]['mediaSessionId']

    def cast_clock(settled=True):
        status = cast.command('media', transport, 'GET_STATUS')['status']
        if not status or status[0]['mediaSessionId'] != session or status[0].get('media', {}).get('contentId') != url:
            raise RuntimeError('Cast V2 lost the replacement media session')
        if settled and status[0]['playerState'] == 'PAUSED':
            raise RuntimeError('The replacement Cast V2 session was paused')
        return status[0]['currentTime'] if status[0]['playerState'] == 'PLAYING' else 0

    checks['castV2Playing'] = wait_for(lambda: cast_clock(False), lambda t: t >= 0.5, 'Cast V2 playback')
    verify_fetch('castv2')
    send_fcast(fcast, 2)
    error = expect_fcast(stream, 9)
    if error.get('message') != 'No FCast media is playing':
        raise RuntimeError(f'Unexpected stale FCast response {error}')
    checks['stalePauseRejected'] = True
    # Query by request ID after the rejection to exclude queued pre-pause updates.
    before = max(checks['castV2Playing'], cast_clock())
    checks['castV2AfterPause'] = wait_for(cast_clock, lambda t: t > before + 0.6, 'continued Cast V2 playback')
    checks['nativeAfterPause'] = native_state('playing', before + 0.5)

    # Stop only the current video. Both controller connections must remain
    # usable, and the DLNA renderer must still be available on its original port.
    stop_video()
    idle = cast.command('media', transport, 'GET_STATUS')['status']
    if not idle or idle[0]['mediaSessionId'] != session or idle[0]['playerState'] != 'IDLE':
        raise RuntimeError('Cast V2 did not report the local stop')
    checks['castV2Idle'] = True
    send_fcast(fcast, 1, {'container': mime, 'url': base + '/fcast/' + filename})
    expect_fcast(stream, 6, lambda body: body['state'] == 1 and body['time'] >= 0.5)
    native_state('playing', 0.5)
    send_fcast(fcast, 2)
    native_state('paused')
    stop_video()
    expect_fcast(stream, 6, lambda body: body['state'] == 0 and body['time'] == 0)
    send_fcast(fcast, 12)
    expect_fcast(stream, 13)
    checks['fcastStoppedFromPause'] = True
    dlna_transport(dlna_port, 'SetAVTransportURI', CurrentURI=base + '/dlna/' + filename, CurrentURIMetaData='')
    native_state('playing', 0.5)
    verify_fetch('dlna')
    if dlna_transport(dlna_port, 'GetTransportInfo')['CurrentTransportState'] != 'PLAYING':
        raise RuntimeError('The active DLNA renderer did not report playback')
    stop_video()
    if dlna_transport(dlna_port, 'GetTransportInfo')['CurrentTransportState'] != 'NO_MEDIA_PRESENT':
        raise RuntimeError('DLNA still owns the locally stopped video')
    checks['dlnaReleased'] = True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--vpkg', type=Path, required=True)
    parser.add_argument('--edition', choices=('general', 'deat'), default='general')
    parser.add_argument('--expect-os')
    parser.add_argument('--media-stop', action='store_true', help='Exercise the system Stop key instead of Back during video')
    parser.add_argument('--media', choices=('auto', 'mp4', 'hls'), default='auto',
                        help='Use HLS on Vega OS 1.1/1.2 and MP4 elsewhere by default. HLS requires ffmpeg.')
    parser.add_argument('--output', type=Path, default=Path('build/vega-receiver-hub'))
    args = parser.parse_args()
    if not re.fullmatch(r'emulator-\d+', args.serial) or not args.vpkg.is_file():
        parser.error('Supply an isolated emulator-N VVD and its built Vega package')
    args.output.mkdir(parents=True, exist_ok=True)
    package = 'com.buzincast.tv.deat' if args.edition == 'deat' else 'com.buzincast.tv'
    component = package + '.main'
    checks = {}
    launched = False
    result = {'passed': False, 'edition': args.edition, 'physicalValidation': False, 'checks': checks}

    def vega(*command, timeout=30, data=None):
        return subprocess.run(['vega', *command], input=data, capture_output=True,
                              check=True, timeout=timeout).stdout.decode()

    def shell(*command, **options):
        return vega('exec', 'vda', '-s', args.serial, 'shell', '-T', *command, **options)

    def app(*command, **options):
        return shell('-c', component, *command, **options)

    def preference(name, value):
        path = '/data/' + name
        saved = app(f'if test -f {path}; then printf Y; cat {path}; else printf N; fi')
        if saved == 'N':
            cleanup.callback(app, 'rm', '-f', path)
        elif saved.startswith('Y'):
            cleanup.callback(app, f'cat > {path}', data=saved[1:].encode())
        else:
            raise RuntimeError(f'Could not back up {name}')
        app(f'printf {value} > {path}')
        return saved == 'Y1'

    def instance():
        for line in shell('vlcm', 'list', '--app-id', component).splitlines():
            fields = line.split()
            if len(fields) >= 5 and fields[0] == component and fields[4] == 'VISIBLE':
                return fields[2:4]
        return None

    def listening_ports():
        return {int(p) for p in re.findall(r'^tcp\s+\d+\s+\d+\s+(?:0\.0\.0\.0|\*|127\.0\.0\.1):(\d+)\s+\S+\s+LISTEN',
                                            shell('netstat', '-ltn'), re.M)}

    def read_json(path):
        return json.loads(app(f'if test -f {path}; then cat {path}; fi') or '{}')

    def native_state(state, after=0):
        return wait_for(lambda: read_json('/data/playback-state.json'),
                        lambda data: data.get('state') == state and data.get('seconds', 0) >= after,
                        f'native player {state} at or past {after} s')

    def stop_video():
        shell('inputd-cli', 'button_press', 'KEY_STOP' if args.media_stop else 'KEY_BACK')
        if native_state('stopped')['seconds'] != 0:
            raise RuntimeError('Stopped video did not clear the clock')

    try:
        if not re.search(rf'^{re.escape(args.serial)}\s+device\b', vega('exec', 'vda', 'devices'), re.M):
            raise RuntimeError('The requested VVD is not connected')
        version = re.search(r'^OS_VERSION="?([\d.]+)"?\s*$', shell('cat', '/etc/os-release'), re.M)
        result['osVersion'] = version[1] if version else None
        if args.expect_os and result['osVersion'] != args.expect_os:
            raise RuntimeError(f'Expected Vega OS {args.expect_os}, found {result["osVersion"]}')
        # The older native players refuse direct HTTP MP4, including loopback.
        legacy = bool(re.fullmatch(r'1\.[12](?:\.\d+)?', result['osVersion'] or ''))
        hls = args.media == 'hls' or (args.media == 'auto' and legacy)
        result['media'] = 'hls' if hls else 'mp4'
        if component in shell('vlcm', 'list', '--app-id', component):
            shell('vlcm', 'terminate-app', '--pkg-id', package)
        vega('run-app', str(args.vpkg.resolve()), component, '-d', args.serial, timeout=120)
        launched = True
        with ExitStack() as cleanup:
            auto = preference('airplay-auto-start', 0)
            background = preference('airplay-audio-background', 0)
            preference('receiver-protocols', 7)
            preference('dlna-approval', 0)
            preference('airplay-port', 0)
            if auto or background:
                shell('vlcm', 'terminate-app', '--pkg-id', package)
                vega('device', 'launch-app', '--device', args.serial, '--appName', component)
            original = wait_for(instance, bool, 'visible app')
            app('rm', '-f', *PORT_FILES.values(), '/data/playback-state.json')
            fetched = serve_fixture(cleanup, hls)
            open_receiver(shell, 'hub')
            ports = {'fcast': 46899}
            for name, path in PORT_FILES.items():
                ports[name] = wait_for(lambda: read_json(path), lambda data: 0 < data.get('port', 0) <= 65535,
                                       f'{name} listener')['port']
            expected = set(ports.values())
            if len(expected) != 4 or MEDIA_PORT in expected:
                raise RuntimeError(f'Conflicting listener ports {ports}')
            wait_for(listening_ports, lambda active: expected <= active, 'all four simultaneous listeners')
            checks['ports'] = ports
            forwards = [(port, 'true') for port in ports.values()]
            forwards.append((MEDIA_PORT, 'false'))
            for port, direction in forwards:
                forward = ('--device', args.serial, '--port', str(port), '--forward', direction)
                vega('device', 'start-port-forwarding', *forward)
                cleanup.callback(vega, 'device', 'stop-port-forwarding', *forward)
            check_airplay(ports['airplay'])
            checks['airplayOptions'] = True
            check_dlna(ports['dlna'])
            checks['dlnaMediaRenderer'] = True
            controllers = connect_controllers(cleanup, ports, checks)
            check_handoff(*controllers, fetched, native_state, checks, hls, stop_video, ports['dlna'])
            checks['stopKey'] = 'stop' if args.media_stop else 'back'
            check_airplay(ports['airplay'])
            if instance() != original or not expected <= listening_ports():
                raise RuntimeError('Receiver process or listeners changed while testing the hub')
            checks['sameProcess'] = True
            shell('inputd-cli', 'button_press', 'KEY_BACK')
            checks['released'] = native_state('released')
            wait_for(listening_ports, lambda active: expected.isdisjoint(active), 'all four ports closed on Back')
            if any(app(f'if test -e {path}; then echo present; fi').strip() for path in PORT_FILES.values()):
                raise RuntimeError('Listener report survived Back')
            checks['allListenersStopped'] = True
        result['passed'] = True
        print(json.dumps(result, indent=2))
    except Exception as error:
        result['error'] = str(error)
        if launched:
            try:
                shell('vlcm', 'terminate-app', '--pkg-id', package)
            except subprocess.SubprocessError as cleanup_error:
                result['cleanupError'] = str(cleanup_error)
        raise
    finally:
        (args.output / 'result.json').write_text(json.dumps(result, indent=2) + '\n')


if __name__ == '__main__':
    main()
