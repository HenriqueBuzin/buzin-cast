#!/usr/bin/env python3
"""VVD-only UI/RTSP lifecycle for experimental AirPlay audio or video."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import plistlib
import re
import shlex
import shutil
import socket
import subprocess
import time
from vega_receiver_navigation import open_receiver



def txt_fields(record):
    result = {}
    offset = 0
    while offset < len(record):
        length = record[offset]
        offset += 1
        if offset + length > len(record):
            raise RuntimeError('Truncated AirPlay TXT entry')
        key, value = record[offset:offset + length].decode().split('=', 1)
        if key in result:
            raise RuntimeError('Duplicate AirPlay TXT entry')
        result[key] = value
        offset += length
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--edition', choices=('general', 'deat'), default='general')
    parser.add_argument('--vpkg', required=True, type=Path)
    parser.add_argument('--video', action='store_true', help='Test video worker ownership; no Apple media negotiation or rendering proof')
    parser.add_argument('--profiles', action='store_true', help='Select all mirror profiles with the TV control and verify RTSP /info')
    parser.add_argument('--approval', action='store_true', help='Check TV approval before RTSP dispatch')
    parser.add_argument('--sender-handoff', choices=('keep', 'replace'), help='Check ownership across two audio senders')
    parser.add_argument('--background', action='store_true', help='Keep the audio receiver active across Home and return')
    parser.add_argument('--restore', action='store_true', help='Reopen the audio receiver after terminating the app process')
    parser.add_argument('--dacp', action='store_true', help='Check controls against a synthetic AirPlay audio sender')
    parser.add_argument('--media-keys', action='store_true', help='Check the system Play/Pause key across Home and return')
    parser.add_argument('--dacp-probe', type=Path, help='Supply the matching architecture sender probe separately')
    parser.add_argument('--output', type=Path, default=Path('build/vega-airplay-audio'))
    args = parser.parse_args()
    package_id = 'com.buzincast.tv.deat' if args.edition == 'deat' else 'com.buzincast.tv'
    component = f'{package_id}.main'
    if not re.fullmatch(r'emulator-\d+', args.serial):
        parser.error('Only VVD is allowed')
    if args.profiles and not args.video:
        parser.error('--profiles requires --video')
    if args.dacp and args.video:
        parser.error('--dacp requires the audio receiver')
    if args.sender_handoff and args.video:
        parser.error('--sender-handoff uses the audio receiver')
    if args.media_keys and not (args.dacp and args.background):
        parser.error('--media-keys requires --dacp and --background')
    if args.background and args.video:
        parser.error('--background requires the audio receiver')
    if args.restore and not args.background:
        parser.error('--restore requires --background')
    args.output.mkdir(parents=True, exist_ok=True)
    sdk = shutil.which('vega')
    history, cycles, forwards = [], [], []
    mode = 'video' if args.video else 'audio'
    report = {'passed': False, 'physicalValidation': False, 'edition': args.edition, 'mode': mode, 'mediaNegotiation': False, 'visualValidation': False}
    client = None
    saved_approval = None
    saved_background = None
    saved_profile = None
    saved_handoff = None
    handoff_path = '/data/airplay-allow-new-sender'
    background_path = '/data/airplay-audio-background'
    listener_path = f'/data/airplay-{mode}-port.json'
    state_path = f'/data/airplay-{mode}-state.json'
    dacp_sender = None
    dacp_probe = '/data/buzin-dacp-sender-probe'
    dacp_log = args.output / 'dacp-sender.log'
    observed_profiles = {}
    profiles = {
        'default': (0, 95, {(1920, 1080, 30)}),
        'cinema': (80, 99, {(1920, 1080, 30), (1280, 720, 30)}),
        'presentation': (80, 90, {(1920, 1080, 60), (1920, 1080, 30), (1280, 720, 60), (1280, 720, 30)}),
        'games': (25, 0, {(1280, 720, 60), (1280, 720, 30)}),
    }

    def run(*command, timeout=30):
        result = subprocess.run([sdk, *command], capture_output=True, text=True, timeout=timeout)
        history.append({'args': command, 'exit': result.returncode, 'stdout': result.stdout, 'stderr': result.stderr})
        if result.returncode:
            raise RuntimeError(result.stderr or result.stdout)
        return result.stdout

    def shell(*command):
        return run('exec', 'vda', '-s', args.serial, 'shell', *command)

    def observation(predicate):
        deadline = time.monotonic() + 10
        last = None
        while time.monotonic() < deadline:
            try:
                last = json.loads(shell('-c', component, 'cat', state_path))
                if predicate(last):
                    return last
            except (RuntimeError, json.JSONDecodeError):
                pass
            time.sleep(0.15)
        raise RuntimeError(f'Native {mode} observation did not match: {last}')

    def listener_port():
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            try:
                port = json.loads(shell('-c', component, 'cat', listener_path))['port']
                if isinstance(port, int) and 0 < port <= 65535:
                    return port
            except (RuntimeError, json.JSONDecodeError):
                pass
            time.sleep(0.2)
        raise RuntimeError(f'{mode} listener did not start')

    def connect(port):
        if port not in forwards:
            run('device', 'start-port-forwarding', '-d', args.serial, '--port', str(port), '--forward', 'true')
            forwards.append(port)
        return socket.create_connection(('127.0.0.1', port), timeout=3)

    def request(method, sequence, body=b'', path='/audio', content_type='text/parameters', status=200, connection=None,
                headers=''):
        peer = client if connection is None else connection
        type_header = f'Content-Type: {content_type}\r\n' if content_type else ''
        peer.sendall(
            f'{method} rtsp://127.0.0.1{path} RTSP/1.0\r\nCSeq: {sequence}\r\n'
            f'{type_header}{headers}Content-Length: {len(body)}\r\n\r\n'.encode() + body)
        response = b''
        while b'\r\n\r\n' not in response:
            packet = peer.recv(4096)
            if not packet or len(response) + len(packet) > 16384:
                raise RuntimeError('Invalid RTSP response')
            response += packet
        if not response.startswith(f'RTSP/1.0 {status} '.encode()):
            raise RuntimeError(f'RTSP command failed: {response[:80]!r}')
        header, data = response.split(b'\r\n\r\n', 1)
        content_length = re.search(rb'(?:^|\r\n)Content-Length: (\d+)', header, re.I)
        length = int(content_length[1]) if content_length else 0
        if length > 16384:
            raise RuntimeError('RTSP response body exceeds probe limit')
        while len(data) < length:
            packet = peer.recv(length - len(data))
            if not packet:
                raise RuntimeError('Truncated RTSP response body')
            data += packet
        return data

    def answer_on_tv(allow):
        with ThreadPoolExecutor(max_workers=1) as pool:
            waiting = pool.submit(request, 'OPTIONS', 1, status=200 if allow else 403)
            time.sleep(0.8)
            if waiting.done():
                raise RuntimeError('RTSP request did not wait for TV approval')
            if allow:
                shell('inputd-cli', 'button_press', 'KEY_RIGHT')
            shell('inputd-cli', 'button_press', 'KEY_ENTER')
            waiting.result(timeout=5)

    def press_tv(name):
        shell('inputd-cli', 'button_press', 'KEY_' + name)

    def activity(visibility):
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            for line in shell('vlcm', 'list', '--app-id', component).splitlines():
                fields = line.split()
                if len(fields) >= 5 and fields[0] == component and fields[4] == visibility:
                    return fields[2:4]
            time.sleep(0.15)
        raise RuntimeError(f'Expected {component} to become {visibility}')

    def return_from_home(instance):
        shell('vmsgr', 'send', f'pkg://{component}')
        if activity('VISIBLE') != instance:
            raise RuntimeError('Returning from Home replaced the receiver process')

    def restart_process(instance):
        shell('vlcm', 'terminate-app', '--pkg-id', package_id, '--force')
        shell('vmsgr', 'send', f'pkg://{component}')
        if activity('VISIBLE') == instance:
            raise RuntimeError('Reopening the app did not start a new process')

    def wait_sender(predicate):
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            lines = dacp_log.read_text().splitlines()
            if predicate(lines):
                return lines
            if dacp_sender.poll() is not None:
                raise RuntimeError(f'Synthetic DACP sender stopped: {lines}')
            time.sleep(0.1)
        raise RuntimeError(f'Synthetic DACP sender did not report the expected requests: {lines}')

    def check_dacp(cycle, port):
        token = str(742300 + cycle)
        headers = f'DACP-ID: AABBCCDDEEFF0011\r\nActive-Remote: {token}\r\n'

        def setup(sequence, values, extra_headers=''):
            data = request('SETUP', sequence, plistlib.dumps(values, fmt=plistlib.FMT_BINARY),
                           content_type='application/x-apple-binary-plist', headers=extra_headers)
            return plistlib.loads(data)

        # This synthetic session checks control ownership, with no encrypted audio sent.
        request('OPTIONS', 10, headers=headers)
        observation(lambda value: value.get('remoteReady') is False)
        setup(11, {'ekey': bytes(72), 'eiv': bytes(16), 'timingPort': 52001}, headers)
        observation(lambda value: value.get('remoteReady') is False)
        stream, = setup(12, {'streams': [{'type': 96, 'ct': 2, 'spf': 352, 'controlPort': 52002}]})['streams']
        if not stream['dataPort'] or not stream['controlPort']:
            raise RuntimeError('The synthetic AirPlay audio transport did not start')
        request('RECORD', 13)
        observation(lambda value: value.get('remoteReady') is True)
        with socket.create_connection(('127.0.0.1', port), timeout=3) as browser:
            request('OPTIONS', 14, connection=browser,
                    headers='DACP-ID: AABBCCDDEEFF0011\r\nActive-Remote: 99999\r\n')

        actions = ['previtem', 'play', 'pause', 'nextitem', 'volumedown', 'volumeup']
        expected = [f'{action} {token}' for action in actions]
        press_tv('UP')
        for _ in actions:
            press_tv('LEFT')
        for index, action in enumerate(actions):
            if index:
                press_tv('RIGHT')
            press_tv('ENTER')
            wait_sender(lambda lines: f'{action} {token}' in lines)
            if action == 'volumedown':
                observation(lambda value: value.get('remoteFailed') is True)
        observation(lambda value: value.get('remoteReady') is True and value.get('remoteFailed') is False)
        if args.media_keys:
            instance = activity('VISIBLE')
            press_tv('PLAYPAUSE')
            expected.append(f'playpause {token}')
            wait_sender(lambda lines: lines[-len(expected):] == expected)
            press_tv('HOMEPAGE')
            if activity('NOT_VISIBLE') != instance:
                raise RuntimeError('Home replaced the receiver process')
            press_tv('PLAYPAUSE')
            expected.append(f'playpause {token}')
            wait_sender(lambda lines: lines[-len(expected):] == expected)
            return_from_home(instance)
            report['mediaKeyWorkedAcrossHome'] = True
        lines = dacp_log.read_text().splitlines()
        prior_actions = actions + (['playpause', 'playpause'] if args.media_keys else [])
        if lines[1:] != [f'{action} {742300 + previous}' for previous in range(cycle) for action in prior_actions] + expected:
            raise RuntimeError('DACP delivered an unexpected command, session token or order')
        return {'commands': actions, 'failedCommandReported': True, 'unrelatedSocketPreservedOwner': True}

    def choose_profile(index, profile):
        for _ in range(5):
            press_tv('LEFT')
        for name in ('RIGHT', 'RIGHT', 'RIGHT', 'RIGHT', 'ENTER', 'RIGHT'):
            press_tv(name)
        for _ in range(index):
            press_tv('RIGHT')
        press_tv('ENTER')
        saved = shell('-c', component, 'cat', '/data/experience-profile')
        if saved != profile:
            raise RuntimeError(f'TV control did not save the selected profile {profile}')
        press_tv('BACK')
        for _ in range(4):
            press_tv('LEFT')

    try:
        devices = run('exec', 'vda', 'devices')
        if not re.search(rf'^{re.escape(args.serial)}\s+device\b', devices, re.M):
            raise RuntimeError('VVD is not connected')
        if component in shell('vlcm', 'list', '--app-id', component):
            shell('vlcm', 'terminate-app', '--pkg-id', package_id)
        run('run-app', str(args.vpkg.resolve()), component, '-d', args.serial, timeout=120)
        if args.dacp:
            probe = args.dacp_probe or args.vpkg.parent / 'bin/buzin-dacp-sender-probe'
            command = [sdk, 'exec', 'vda', '-s', args.serial, 'shell', '-T', '-c', component]
            subprocess.run([*command, f'cat > {dacp_probe}'], input=probe.read_bytes(), check=True, timeout=20)
            shell('-c', component, 'chmod', '700', dacp_probe)
            with dacp_log.open('w') as output, (args.output / 'dacp-sender.stderr.log').open('w') as errors:
                dacp_sender = subprocess.Popen([*command, dacp_probe], stdin=subprocess.PIPE,
                                               stdout=output, stderr=errors)
            wait_sender(lambda lines: lines == ['ready'])
        if args.approval:
            saved = shell('-c', component, 'if test -f /data/dlna-approval; then cat /data/dlna-approval; fi')
            if saved not in ('', '0', '1'):
                raise RuntimeError('Unexpected approval preference')
            saved_approval = saved
            shell('-c', component, 'printf 1 > /data/dlna-approval')
        if args.sender_handoff:
            saved = shell('-c', component, f'if test -f {handoff_path}; then cat {handoff_path}; fi')
            if saved not in ('', '0', '1'):
                raise RuntimeError('Unexpected AirPlay handoff preference')
            saved_handoff = saved
            shell('-c', component, f'printf {int(args.sender_handoff == "replace")} > {handoff_path}')
        if args.background:
            saved = shell('-c', component, f'if test -f {background_path}; then cat {background_path}; fi')
            if saved not in ('', '0', '1'):
                raise RuntimeError('Unexpected audio background preference')
            saved_background = saved
            shell('-c', component, f'printf 1 > {background_path}')
        if args.profiles:
            saved = shell('-c', component, 'if test -f /data/experience-profile; then cat /data/experience-profile; fi')
            fields = saved.split()
            if saved and (not fields or fields[0] not in profiles or len(fields) not in (1, 4) or
                          any(re.fullmatch(r'[0-9]+', value) is None for value in fields[1:])):
                raise RuntimeError('Unexpected existing experience profile')
            saved_profile = saved
        first_identity = None
        last_cycle = 3 if args.profiles else 1
        receiver_menu_open = False
        for cycle in range(-2 if args.approval else 0, last_cycle + 1):
            profile = list(profiles)[cycle] if args.profiles and cycle >= 0 else ''
            if profile:
                if receiver_menu_open:
                    press_tv('BACK')
                    receiver_menu_open = False
                choose_profile(cycle, profile)
            shell('-c', component, 'rm', '-f', listener_path, state_path)
            if receiver_menu_open:
                press_tv('ENTER')
            else:
                open_receiver(shell, 'mirror' if args.video else 'audio')
                receiver_menu_open = True
            port = listener_port()
            listener = json.loads(shell('-c', component, 'cat', listener_path)) if profile else {}
            client = connect(port)
            if cycle == -2:
                if args.background:
                    with ThreadPoolExecutor(max_workers=1) as pool:
                        waiting = pool.submit(request, 'OPTIONS', 1, status=403)
                        time.sleep(0.8)
                        if waiting.done():
                            raise RuntimeError('RTSP request did not wait for TV approval')
                        instance = activity('VISIBLE')
                        press_tv('HOMEPAGE')
                        if activity('NOT_VISIBLE') != instance:
                            raise RuntimeError('Home replaced the receiver process')
                        waiting.result(timeout=3)
                    client.close()
                    with socket.create_connection(('127.0.0.1', port), timeout=3) as hidden_peer:
                        request('OPTIONS', 2, status=403, connection=hidden_peer)
                    return_from_home(instance)
                    client = socket.create_connection(('127.0.0.1', port), timeout=3)
                    report['backgroundCancelledUnapprovedConnection'] = True
                client.sendall(b'OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n')
                client.settimeout(0.8)
                try:
                    client.recv(1, socket.MSG_PEEK)
                    raise RuntimeError('RTSP control socket did not wait for approval')
                except TimeoutError:
                    pass
                before = time.monotonic()
                shell('inputd-cli', 'button_press', 'KEY_BACK')
                observation(lambda value: value.get('phase') == 'stopped' and value.get('released') is True)
                if time.monotonic() - before >= 5:
                    raise RuntimeError('Closing the receiver did not cancel the pending approval')
                client.close(); client = None
                report['pendingApprovalCancelledOnBack'] = True
                continue
            if args.approval:
                answer_on_tv(allow=cycle >= 0)
            else:
                request('OPTIONS', 1)
            if cycle < 0:
                client.close()
                client = socket.create_connection(('127.0.0.1', port), timeout=3)
                request('OPTIONS', 1, status=403)
                client.close(); client = None
                shell('inputd-cli', 'button_press', 'KEY_BACK')
                observation(lambda value: value.get('phase') == 'stopped' and value.get('released') is True)
                report['refusedAndCached'] = True
                continue
            waiting = observation(lambda value: value.get('phase') == 'waiting' and value.get('advertising') is True)
            if profile:
                display, = plistlib.loads(request('GET', 9, path='/info', content_type=None))['displays']
                selected = (display['width'], display['height'], display['maxFPS'])
                advertised = (listener['width'], listener['height'], listener['fps'])
                cushion, percentile, allowed = profiles[profile]
                if (selected != advertised or selected not in allowed or listener['startupCushionMs'] != cushion or
                        listener['audioBufferPercentile'] != percentile):
                    raise RuntimeError('AirPlay advertised an unexpected profile')
                observed_profiles[profile] = {'mode': selected, 'startupCushionMs': cushion,
                                              'audioBufferPercentile': percentile}
            if args.video:
                txt = {}
                for index, key in enumerate(('txtAirPlay', 'txtRAOP'), start=7):
                    qualifier = plistlib.dumps({'qualifier': [key]}, fmt=plistlib.FMT_BINARY)
                    info = plistlib.loads(request('GET', index, qualifier, '/info', 'application/x-apple-binary-plist'))
                    txt[key] = txt_fields(info[key])
                airplay, raop = txt['txtAirPlay'], txt['txtRAOP']
                feature_bits = int(airplay['features'].split(',')[0], 16)
                identity = (airplay['deviceid'], airplay['pk'])
                if (not feature_bits & (1 << 7) or raop['ft'] != airplay['features'] or
                        raop['pk'] != identity[1] or raop['cn'] != '1,2,3' or
                        airplay['pw'] != 'true' or raop['pw'] != 'true'):
                    raise RuntimeError('AirPlay and RAOP identity records disagree')
                if first_identity is not None and first_identity != identity:
                    raise RuntimeError('AirPlay identity changed when reopening the receiver')
                first_identity = identity
                # An accepted socket that closes before any RTSP request can
                # emit a generic flush, but it never owned the media session.
                with socket.create_connection(('127.0.0.1', port), timeout=3):
                    time.sleep(0.15)
                # Round-trip through the listener after the auxiliary close.
                request('OPTIONS', 6)
            else:
                qualifier = plistlib.dumps({'qualifier': ['txtRAOP']}, fmt=plistlib.FMT_BINARY)
                info = plistlib.loads(request('GET', 7, qualifier, '/info', 'application/x-apple-binary-plist'))
                raop = txt_fields(info['txtRAOP'])
                feature_bits = int(raop['ft'].split(',')[0], 16)
                metadata_bits = (1 << 15) | (1 << 16) | (1 << 17)
                audio_bits = (1 << 9) | (1 << 19) | (1 << 20) | (1 << 21)
                if (raop.get('md') != '0,1,2' or raop.get('cn') != '1,2,3'
                        or feature_bits & metadata_bits != metadata_bits or feature_bits & audio_bits != audio_bits
                        or feature_bits & ((1 << 0) | (1 << 7))):
                    raise RuntimeError('AirPlay audio advertised unexpected media capabilities')
                if waiting.get('advertising') is not True:
                    raise RuntimeError('AirPlay audio DNS-SD did not start')
                report['metadataAdvertised'] = True
            if waiting.get('volumeDb') != 0:
                raise RuntimeError('New receiver session inherited stale volume')
            if args.video:
                request('SET_PARAMETER', 2, b'volume: -18.000000\r\n', status=470)
                request('SETUP', 3, status=470)
                protected = observation(lambda value: value.get('phase') == 'waiting')
                if protected['generation'] != waiting['generation'] or protected['volumeDb'] != 0:
                    raise RuntimeError('An unpaired request modified the mirror session')
                cycle_result = {'authenticationRequired': True}
            else:
                request('SET_PARAMETER', 2, b'volume: -18.000000\r\n')
                gain = observation(lambda value: value.get('volumeDb') == -18)
                with socket.create_connection(('127.0.0.1', port), timeout=3) as browser:
                    request('OPTIONS', 3, connection=browser)
                    request('GET', 4, path='/info', content_type=None, connection=browser)
                request('SET_PARAMETER', 5, b'volume: -144.000000\r\n')
                muted = observation(lambda value: value.get('volumeDb') == -144)
                cycle_result = {'gain': gain, 'muted': muted, 'discoveryPreservedControlSocket': True}
                if args.sender_handoff:
                    replace = args.sender_handoff == 'replace'
                    challenger = socket.create_connection(('127.0.0.1', port), timeout=3)
                    try:
                        request('OPTIONS', 6, connection=challenger)
                        request('GET_PARAMETER', 7, b'volume\r\n', connection=challenger,
                                status=200 if replace else 409)
                        if replace:
                            if client.recv(1) != b'':
                                raise RuntimeError('The replaced sender still owns its connection')
                            observation(lambda value: value.get('volumeDb') == 0)
                            client.close()
                            client, challenger = challenger, None
                        else:
                            observation(lambda value: value.get('volumeDb') == -144)
                        request('SET_PARAMETER', 8, b'volume: -12.000000\r\n')
                        observation(lambda value: value.get('volumeDb') == -12)
                        cycle_result['senderHandoff'] = args.sender_handoff
                    finally:
                        if challenger is not None:
                            challenger.close()
                if args.dacp:
                    cycle_result['dacp'] = check_dacp(cycle, port)
                    if cycle == last_cycle:
                        client.close()
                        client = None
                    else:
                        command = plistlib.dumps({'streams': [{'type': 96}]}, fmt=plistlib.FMT_BINARY)
                        request('TEARDOWN', 15, command, content_type='application/x-apple-binary-plist')
                    observation(lambda value: value.get('remoteReady') is False)
                    cycle_result['dacp']['released'] = 'disconnect' if client is None else 'teardown'
            if args.background and cycle == last_cycle:
                instance = activity('VISIBLE')
                press_tv('HOMEPAGE')
                if activity('NOT_VISIBLE') != instance:
                    raise RuntimeError('Home replaced the receiver process')
                if client is not None:
                    request('OPTIONS', 20)
                with socket.create_connection(('127.0.0.1', port), timeout=3) as hidden_peer:
                    request('OPTIONS', 21, connection=hidden_peer)
                return_from_home(instance)
                if client is not None:
                    request('OPTIONS', 22)
                report['backgroundPreservedReceiver'] = True
            press_tv('HOMEPAGE' if cycle == last_cycle and not args.background else 'BACK')
            stopped = observation(lambda value: value.get('phase') == 'stopped' and value.get('released') is True)
            if stopped.get('advertising') is not False:
                raise RuntimeError('The receiver kept advertising after shutdown')
            if client is not None:
                if client.recv(1) != b'':
                    raise RuntimeError('Leaving the screen did not close the native control socket')
                client.close(); client = None
            cycles.append({**cycle_result, 'waiting': waiting, 'stopped': stopped,
                           'controlSocketClosed': True, 'rtspIdentityVerified': args.video})
        if args.restore:
            press_tv('ENTER')
            listener_port()
            press_tv('HOMEPAGE')
            instance = activity('NOT_VISIBLE')
            shell('-c', component, 'rm', '-f', listener_path, state_path)
            restart_process(instance)
            client = connect(listener_port())
            if args.approval:
                answer_on_tv(allow=True)
            else:
                request('OPTIONS', 1)
            observation(lambda value: value.get('advertising') is True)
            press_tv('BACK')
            observation(lambda value: value.get('phase') == 'stopped' and value.get('released') is True)
            if client.recv(1) != b'':
                raise RuntimeError('The restored receiver still accepted traffic after Back')
            client.close(); client = None
            restart_process(activity('VISIBLE'))
            # A fresh manual activation should be the first listener after that explicit stop.
            time.sleep(0.8)
            if shell('-c', component, f'if test -f {listener_path}; then echo listening; fi').strip():
                raise RuntimeError('The receiver reopened after an explicit stop')
            open_receiver(shell, 'audio')
            listener_port()
            press_tv('BACK')
            observation(lambda value: value.get('phase') == 'stopped' and value.get('released') is True)
            report['reopenedAfterProcessDeath'] = True
            report['explicitStopClearedRestore'] = True
        if observed_profiles:
            report['experienceProfiles'] = observed_profiles
        report.update(passed=True, cycles=cycles, approvalAfterReopen=args.approval)
        print(json.dumps(report, indent=2))
    except Exception as error:
        report['error'] = str(error)
        raise
    finally:
        if client:
            client.close()
        if dacp_sender is not None:
            dacp_sender.stdin.close()
            try:
                dacp_sender.wait(timeout=3)
            except subprocess.TimeoutExpired:
                dacp_sender.terminate()
                dacp_sender.wait(timeout=3)
            shell('-c', component, 'rm', '-f', dacp_probe)
        if saved_approval is not None:
            restore = f'printf {saved_approval} > /data/dlna-approval' if saved_approval else 'rm -f /data/dlna-approval'
            shell('-c', component, restore)
        if saved_background is not None:
            restore = f'printf {saved_background} > {background_path}' if saved_background else f'rm -f {background_path}'
            shell('-c', component, restore)
        if saved_profile is not None:
            restore = (f"printf '%s' {shlex.quote(saved_profile)} > /data/experience-profile"
                       if saved_profile else 'rm -f /data/experience-profile')
            shell('-c', component, restore)
        if saved_handoff is not None:
            restore = f'printf {saved_handoff} > {handoff_path}' if saved_handoff else f'rm -f {handoff_path}'
            shell('-c', component, restore)
        for port in forwards:
            try:
                run('device', 'stop-port-forwarding', '-d', args.serial, '--port', str(port), '--forward', 'true')
            except Exception:
                pass
        (args.output / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
        (args.output / 'commands.json').write_text(json.dumps(history, indent=2) + '\n')


if __name__ == '__main__':
    main()
