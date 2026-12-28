#!/usr/bin/env python3
"""Verify Buzin Cast touch and remote focus on a Vega Virtual Device."""
import argparse
from contextlib import ExitStack
import plistlib
import socket
from types import SimpleNamespace
import json
from pathlib import Path
import re
import subprocess
import time
from urllib.request import ProxyHandler, Request, build_opener
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
TOOLKIT_FLAG = '/tmp/automation-toolkit.enable'


def save_observation(destination, app):
    # A waiting receiver can expose the live pairing code in text and labels.
    xml = ET.tostring(app, encoding='unicode')
    destination.write_text(re.sub(r'\bPIN\s*[0-9]{4}\b', 'PIN ****', xml), encoding='utf-8')


def center(button):
    x, y, width, height = (int(button[key]) for key in ('x', 'y', 'width', 'height'))
    if min(width, height) <= 0:
        raise RuntimeError('Button has no visible touch area')
    return x + width // 2, y + height // 2


def hevc_discovery(port):
    # Reuse the bounded /info reader. This check requires no pairing or media.
    from test_vega_airplay_audio import txt_fields
    from test_vega_hub_audio import rtsp

    flags = []
    with socket.create_connection(('127.0.0.1', port), timeout=5) as client, client.makefile('rb') as stream:
        peer = SimpleNamespace(socket=client, stream=stream, sequence=0)
        for key, field in (('txtAirPlay', 'features'), ('txtRAOP', 'ft')):
            body = rtsp(peer, 'GET', {'qualifier': [key]}, path='/info')
            value = txt_fields(plistlib.loads(body)[key])[field]
            low, high = (int(word, 16) for word in value.split(','))
            if not (0 <= low < 2**32 and 0 <= high < 2**32 and low & (1 << 7)):
                raise RuntimeError('Invalid mirroring features in /info')
            flags.append((high << 32) | low)
    if flags[0] != flags[1]:
        raise RuntimeError('AirPlay and RAOP features differ')
    return bool(flags[0] & (1 << 42))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--edition', choices=('general', 'deat'), default='general')
    parser.add_argument('--expect-os', required=True)
    parser.add_argument('--vpkg', type=Path, required=True)
    parser.add_argument('--receivers', action='store_true',
                        help='On an isolated VVD, also start and stop the configured receivers by touch')
    parser.add_argument('--mirror-hevc', action='store_true',
                        help='Check H.265 focus, persistence and fallback on an isolated VVD with Appium response logging off')
    parser.add_argument('--appium-port', type=int, default=4723)
    parser.add_argument('--output', type=Path, default=ROOT / 'build/vega-touch-checks')
    args = parser.parse_args()
    if not re.fullmatch(r'emulator-\d+', args.serial):
        parser.error('Only the VVD is allowed')
    if not args.vpkg.is_file():
        parser.error('The VPKG must exist')
    if not 1 <= args.appium_port <= 65535:
        parser.error('--appium-port must be between 1 and 65535')

    package = 'com.buzincast.tv' if args.edition == 'general' else 'com.buzincast.tv.deat'
    component = package + '.main'
    args.output.mkdir(parents=True, exist_ok=True)
    report = {'edition': args.edition, 'osVersion': None, 'physicalValidation': False, 'checks': {}}
    session = None
    cleanup = ExitStack()
    enabled_toolkit = False
    local_http = build_opener(ProxyHandler({}))

    def shell(*command):
        result = subprocess.run(['vega', 'exec', 'vda', '-s', args.serial, 'shell', *command],
                                text=True, capture_output=True, timeout=15)
        if result.returncode:
            raise RuntimeError('VVD shell command failed' if args.mirror_hevc else result.stderr or result.stdout)
        return result.stdout

    def appium(path, body=None, method=None):
        request = Request(f'http://127.0.0.1:{args.appium_port}{path}',
                          data=json.dumps(body).encode() if body is not None else None,
                          headers={'Content-Type': 'application/json'}, method=method)
        with local_http.open(request, timeout=20) as response:
            return json.load(response)['value']

    def open_session():
        return appium('/session', {'capabilities': {'alwaysMatch': {
            'platformName': 'Kepler', 'appium:automationName': 'automation-toolkit/JSON-RPC',
            'kepler:device': f'vda://{args.serial}', 'kepler:appURL': component,
        }, 'firstMatch': [{}]}})['sessionId']

    def wait_for(step, predicate):
        deadline = time.monotonic() + 6
        while True:
            tree = ET.fromstring(appium(f'/session/{session}/source'))
            app = tree.find(f".//app[@appName='{package}']")
            buttons = {} if app is None else {
                element.findtext('.//text'): element.attrib
                for element in app.findall(".//*[@role='button']") if element.findtext('.//text')
            }
            if app is not None and predicate(buttons, app):
                if not args.mirror_hevc:
                    save_observation(args.output / f'{step}.xml', app)
                report['checks'][step] = True
                return buttons
            if time.monotonic() >= deadline:
                if app is not None and not args.mirror_hevc:
                    save_observation(args.output / 'last-observation.xml', app)
                raise RuntimeError(f'App did not reach the expected screen or focus state for {step}')
            time.sleep(0.2)

    def key(name):
        shell('inputd-cli', 'button_press', f'KEY_{name}')

    def touch(button):
        shell('inputd-cli', 'touch', *(str(value) for value in center(button)), 'short')

    def flag(buttons, name, attribute):
        return buttons.get(name, {}).get(attribute) == 'true'

    def vega(*command):
        subprocess.run(['vega', *command], check=True, capture_output=True, timeout=45)

    def sandbox(command):
        return shell('-T', '-c', component, command).strip()

    def terminate():
        if component in shell('vlcm', 'list', '--app-id', component):
            shell('vlcm', 'terminate-app', '--pkg-id', package)

    def prepare_hevc():
        # Test the default by removing the setting, never by writing false.
        # Access to the app's data directory needs a running component.
        # ExitStack restores the saved preferences before terminating it.
        cleanup.callback(terminate)
        for name in ('airplay-mirror-hevc', 'airplay-auto-start', 'airplay-audio-restore',
                     'dlna-approval', 'receiver-protocols', 'airplay-port'):
            path = '/data/' + name
            saved = sandbox(f'if test -f {path}; then cat {path}; else printf absent; fi')
            if saved == 'absent':
                cleanup.callback(sandbox, f'rm -f {path}')
            elif re.fullmatch('[0-9]{1,5}', saved):
                cleanup.callback(sandbox, f'printf {saved} > {path}')
            else:
                raise RuntimeError('Could not preserve a receiver setting')
            sandbox(f'rm -f {path}' if name == 'airplay-mirror-hevc' else f'printf 0 > {path}')
        sandbox('rm -f /data/media-capabilities.json /data/airplay-video-port.json')
        terminate()
        vega('device', 'launch-app', '--device', args.serial, '--appName', component)

    def check_hevc(home, locale, words):
        from test_vega_hub_audio import wait_for as wait_native

        nonlocal session
        checks = report['checks']
        settings = words['settings']
        label = words['mirrorHevc']
        start = words['startReceiver'] + ' · Buzin Cast'
        listener = '/data/airplay-video-port.json'
        pref = '/data/airplay-mirror-hevc'
        state_words = {'on': 'ativado', 'off': 'desativado'} if locale == 'pt-BR' else words

        def read(path):
            return json.loads(sandbox(f'if test -f {path}; then cat {path}; fi') or '{}')

        # Opening Media in the standard touch path refreshed this report.
        decoders = wait_native(lambda: read('/data/media-capabilities.json'), lambda value:
                               type(value.get('hevcDecoders')) is int and value['hevcDecoders'] >= 0,
                               'the HEVC decoder count')['hevcDecoders']
        checks['hevcDecoders'] = decoders

        def hub(buttons, stage, enabled):
            touch(buttons[receive])
            wait_for(stage + '_hub_selected', lambda b, _: flag(b, start, 'focused') and flag(b, start, 'selected'))
            key('ENTER')
            wait_for(stage + '_hub_ready', lambda b, _: flag(b, words['stopReceiver'], 'focused'))
            info = wait_native(lambda: read(listener), lambda value: 0 < value.get('port', 0) <= 65535,
                               'the combined AirPlay listener')
            effective = info.get('hevc')
            if type(effective) is not bool or (effective and (not enabled or not decoders)):
                raise RuntimeError('Unexpected HEVC mode for this preference and decoder count')
            # A generic decoder does not necessarily support this resolution and frame rate.
            forward = ('--device', args.serial, '--port', str(info['port']), '--forward', 'true')
            vega('device', 'start-port-forwarding', *forward)
            try:
                advertised = hevc_discovery(info['port'])
            finally:
                vega('device', 'stop-port-forwarding', *forward)
            if advertised != effective:
                raise RuntimeError('Discovery bit 42 disagrees with the negotiated HEVC mode')
            checks[stage + '_mode'] = {'effective': effective, 'bit42': advertised}
            key('BACK')
            wait_for(stage + '_hub_closed', lambda b, _: flag(b, start, 'focused') and flag(b, start, 'selected'))
            wait_native(lambda: read(listener), lambda value: not value, 'listener shutdown')
            key('BACK')
            return wait_for(stage + '_back', lambda b, _: flag(b, receive, 'focused') and flag(b, receive, 'selected'))

        def switch(step, enabled, focused=False):
            caption = label + ' · ' + state_words['on' if enabled else 'off']

            def matches(buttons, app):
                if not flag(buttons, settings, 'selected'):
                    return False
                for item in app.iter():
                    if not item.get('role') or 'width' not in item.attrib:
                        continue
                    text = item.findtext('.//text', '')
                    checked = item.get('checked') == str(enabled).lower()
                    if text != caption and not (checked and label in (text, *item.attrib.values())):
                        continue
                    if focused and item.get('focused') != 'true':
                        continue
                    buttons[label] = item.attrib
                    return True
                return False

            return wait_for(step, matches)

        home = hub(home, 'hevc_default', False)
        touch(home[settings])
        buttons = switch('hevc_default_off', False)
        # A smaller viewport can clip the last row of the scrolling settings.
        top = int(buttons[settings]['y']) + int(buttons[settings]['height'])
        bottom = int(buttons[words['back']]['y'])
        if center(buttons[label])[1] >= bottom:
            x = center(buttons[label])[0]
            shell('inputd-cli', 'swipe', str(x), str(bottom - 28), str(x), str(top + 28))
            time.sleep(0.4)
            buttons = switch('hevc_visible', False)
        if not top < center(buttons[label])[1] < bottom:
            raise RuntimeError('HEVC switch outside the visible settings area')
        touch(buttons[label])
        switch('hevc_touch_focus', True, True)
        for enabled in (False, True):
            key('ENTER')
            switch('hevc_remote_' + ('on' if enabled else 'off'), enabled, True)
            wait_native(lambda: sandbox(f'cat {pref}'), lambda value: value == str(int(enabled)), 'saved HEVC preference')
        key('BACK')
        wait_for('hevc_settings_back', lambda b, _: flag(b, settings, 'focused') and flag(b, settings, 'selected'))
        appium(f'/session/{session}', method='DELETE')
        session = None
        terminate()
        vega('device', 'launch-app', '--device', args.serial, '--appName', component)
        session = open_session()
        home = wait_for('hevc_relaunch', lambda b, _: flag(b, receive, 'focused') and flag(b, receive, 'selected'))
        touch(home[settings])
        switch('hevc_persisted', True)
        key('BACK')
        home = wait_for('hevc_reopened_back', lambda b, _: flag(b, settings, 'focused') and flag(b, settings, 'selected'))
        hub(home, 'hevc_requested', True)
        if sandbox(f'cat {pref}') != '1':
            raise RuntimeError('Capability fallback changed the stored HEVC preference')

    try:
        version = re.search(r'^OS_VERSION="?([\d.]+)"?\s*$', shell('cat', '/etc/os-release'), re.M)
        report['osVersion'] = version[1] if version else None
        if report['osVersion'] != args.expect_os:
            raise RuntimeError(f'Expected Vega OS {args.expect_os}, found {report["osVersion"]}')
        enabled_toolkit = shell(f'if test -e {TOOLKIT_FLAG}; then echo existing; '
                                f'else touch {TOOLKIT_FLAG} && echo enabled; fi').strip() == 'enabled'
        if component in shell('vlcm', 'list', '--app-id', component):
            shell('vlcm', 'terminate-app', '--pkg-id', package)
        launch = subprocess.run(['vega', 'run-app', str(args.vpkg.resolve()), component, '-d', args.serial],
                                capture_output=True, text=True, timeout=120)
        if launch.returncode:
            raise RuntimeError('VPKG launch failed' if args.mirror_hevc else launch.stderr or launch.stdout)
        if args.mirror_hevc:
            prepare_hevc()
        session = open_session()
        catalog = json.loads((ROOT / 'vega/src/i18n/navigation.json').read_text())
        menus = [(labels['receive'], labels['media'], labels['about']) for labels in catalog.values()]
        buttons = wait_for('home', lambda b, _: any(
            set(names) <= b.keys() and flag(b, names[0], 'focused') and flag(b, names[0], 'selected')
            for names in menus))
        receive, media, about = next(names for names in menus if set(names) <= buttons.keys())
        touch(buttons[media])
        wait_for('touch_opens_media', lambda b, _: flag(b, media, 'selected') and not flag(b, media, 'focused'))
        key('BACK')
        buttons = wait_for('remote_back_restores_media', lambda b, _: flag(b, media, 'selected') and flag(b, media, 'focused'))
        direction = 'RIGHT' if center(buttons[about])[0] > center(buttons[media])[0] else 'LEFT'
        key(direction)
        buttons = wait_for('remote_focus_keeps_selection', lambda b, _: flag(b, media, 'selected') and flag(b, about, 'focused'))
        start = center(buttons[about])
        end = center(buttons[media])
        shell('inputd-cli', 'swipe', *(str(value) for value in (*start, *end)))
        time.sleep(0.3)
        buttons = wait_for('swipe_keeps_selection', lambda b, _: flag(b, media, 'selected') and flag(b, about, 'focused'))
        touch(buttons[about])
        wait_for('touch_opens_about', lambda b, _: flag(b, about, 'selected') and not flag(b, media, 'selected'))
        os_label = f'• Vega OS {report["osVersion"]} •'
        wait_for('about_reports_os_version', lambda _, app: any(os_label in (text.text or '') for text in app.iter('text')))
        key('BACK')
        buttons = wait_for('remote_back_restores_about', lambda b, _: flag(b, about, 'selected') and flag(b, about, 'focused'))
        if args.receivers or args.mirror_hevc:
            locale = next(key for key, nav in catalog.items()
                          if (nav['receive'], nav['media'], nav['about']) == (receive, media, about))
            words = json.loads((ROOT / 'vega/src/i18n/fireosStrings.json').read_text())[locale]
        if args.receivers:
            start = words['startReceiver'] + ' · Buzin Cast'
            stop = words['stopReceiver']
            touch(buttons[receive])
            buttons = wait_for('receivers_open', lambda b, _: flag(b, start, 'focused') and flag(b, start, 'selected'))
            touch(buttons[start])
            buttons = wait_for('receivers_ready', lambda b, app: flag(b, stop, 'focused') and
                               all(any(text.text == words[word] for text in app.iter('text'))
                                   for word in ('receiverReady', 'stepWifi', 'stepMirror', 'stepChoose')))
            touch(buttons[stop])
            wait_for('receivers_stopped', lambda b, _: flag(b, start, 'focused') and flag(b, start, 'selected'))
            key('DOWN')
            wait_for('receivers_focus_keeps_selection', lambda b, _:
                     flag(b, catalog[locale]['mirror'], 'focused') and flag(b, start, 'selected'))
            key('BACK')
            buttons = wait_for('receivers_return_home', lambda b, _: flag(b, receive, 'focused') and flag(b, receive, 'selected'))
        if args.mirror_hevc:
            check_hevc(buttons, locale, words)
        report['passed'] = True
    except Exception as error:
        if args.mirror_hevc:
            # Never save raw UI trees or protocol errors in the HEVC exercise.
            reason = str(error) if type(error) is RuntimeError else type(error).__name__
            report.update(passed=False, error=reason)
            raise SystemExit(reason) from None
        report.update(passed=False, error=str(error))
        raise
    finally:
        try:
            try:
                if session:
                    appium(f'/session/{session}', method='DELETE')
            finally:
                cleanup.close()
        finally:
            try:
                if enabled_toolkit:
                    shell('rm', '-f', TOOLKIT_FLAG)
            finally:
                (args.output / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
