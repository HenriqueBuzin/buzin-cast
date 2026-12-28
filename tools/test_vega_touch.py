#!/usr/bin/env python3
"""Verify Buzin Cast touch and remote focus on a Vega Virtual Device."""
import argparse
from contextlib import ExitStack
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


class TouchFailed(RuntimeError):
    """A diagnostic generated here, with no raw UI or connection data."""


def save_observation(destination, app):
    # A waiting receiver can expose the live pairing code in text and labels.
    xml = ET.tostring(app, encoding='unicode')
    destination.write_text(re.sub(r'\bPIN\s*[0-9]{4}\b', 'PIN ****', xml), encoding='utf-8')


def center(button):
    x, y, width, height = (int(button[key]) for key in ('x', 'y', 'width', 'height'))
    if min(width, height) <= 0:
        raise TouchFailed('Button has no visible touch area')
    return x + width // 2, y + height // 2


def hub_discovery(port, advertisement):
    from test_vega_hub_audio import check_discovery

    with socket.create_connection(('127.0.0.1', port), timeout=5) as client, client.makefile('rb') as stream:
        peer = SimpleNamespace(socket=client, stream=stream, sequence=0)
        return check_discovery(peer, advertisement)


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
    parser.add_argument('--airplay-advertisement', action='store_true',
                        help='Check hub switches, persistence, /info and PIN on an isolated VVD with Appium response logging off')
    parser.add_argument('--appium-port', type=int, default=4723)
    parser.add_argument('--output', type=Path, default=ROOT / 'build/vega-touch-checks')
    args = parser.parse_args()
    check_airplay = args.mirror_hevc or args.airplay_advertisement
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

    def shell(*command, data=None):
        result = subprocess.run(['vega', 'exec', 'vda', '-s', args.serial, 'shell', *command],
                                input=data, capture_output=True, timeout=15)
        if result.returncode:
            if check_airplay:
                raise TouchFailed('VVD shell command failed')
            raise RuntimeError((result.stderr or result.stdout).decode())
        return result.stdout.decode()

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
                if not check_airplay:
                    save_observation(args.output / f'{step}.xml', app)
                report['checks'][step] = True
                return buttons
            if time.monotonic() >= deadline:
                if app is not None and not check_airplay:
                    save_observation(args.output / 'last-observation.xml', app)
                raise TouchFailed(f'App did not reach the expected screen or focus state for {step}')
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

    def prepare_airplay():
        from test_vega_hub_audio import temporary_preference

        def app(*command, data=None):
            return shell('-T', '-c', component, *command, data=data)

        # Remove both settings so we test the actual defaults.
        # Access to the app's data directory needs a running component.
        # ExitStack restores the saved preferences before terminating it.
        cleanup.callback(terminate)
        for name in ('airplay-mirror-hevc', 'airplay-advertisement'):
            temporary_preference(cleanup, app, name)
        for name in ('airplay-auto-start', 'airplay-audio-restore', 'dlna-approval', 'receiver-protocols', 'airplay-port'):
            temporary_preference(cleanup, app, name, 0)
        sandbox('rm -f /data/media-capabilities.json /data/airplay-video-port.json')
        terminate()
        vega('device', 'launch-app', '--device', args.serial, '--appName', component)

    def check_hub_options(home, locale, words):
        from test_vega_hub_audio import DEFAULT_ADVERTISEMENT, wait_for as wait_native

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

        def hub(buttons, stage, enabled, mask=DEFAULT_ADVERTISEMENT):
            touch(buttons[receive])
            wait_for(stage + '_hub_selected', lambda b, _: flag(b, start, 'focused') and flag(b, start, 'selected'))
            key('ENTER')
            wait_for(stage + '_hub_ready', lambda b, _: flag(b, words['stopReceiver'], 'focused'))
            info = wait_native(lambda: read(listener), lambda value: 0 < value.get('port', 0) <= 65535,
                               'the combined AirPlay listener')
            effective = info.get('hevc')
            if type(effective) is not bool or (effective and (not enabled or not decoders)):
                raise TouchFailed('Unexpected HEVC mode for this preference and decoder count')
            # A generic decoder does not necessarily support this resolution and frame rate.
            forward = ('--device', args.serial, '--port', str(info['port']), '--forward', 'true')
            vega('device', 'start-port-forwarding', *forward)
            try:
                advertised = hub_discovery(info['port'], mask)
            finally:
                vega('device', 'stop-port-forwarding', *forward)
            if advertised != bool(effective and mask & 2):
                raise TouchFailed('Discovery bit 42 disagrees with the negotiated HEVC mode')
            checks[stage + '_mode'] = {'effective': effective, 'bit42': advertised}
            if args.airplay_advertisement:
                checks[stage + '_mode'].update(mask=mask, pinRequired=True)

                def instructions(_, app):
                    texts = {item.text or '' for item in app.iter('text')}
                    if not any(re.fullmatch(r'PIN\s*[0-9]{4}', text.strip()) for text in texts):
                        return False
                    if (words['stepMirror'] in texts) != bool(mask & 2):
                        return False
                    if (words['stepChoose'] in texts) != bool(mask & 7):
                        return False
                    expected = None if mask & 2 else 'video' if mask & 1 else 'music' if mask & 4 else 'hidden'
                    for mode, identifier in (('video', 'airplay-step-video'), ('music', 'airplay-step-music'),
                                             ('hidden', 'airplay-hidden')):
                        shown = app.find(f".//*[@test_id='{identifier}']") is not None
                        if shown != (expected == mode):
                            return False
                    return True

                wait_for(stage + '_instructions', instructions)
            key('BACK')
            wait_for(stage + '_hub_closed', lambda b, _: flag(b, start, 'focused') and flag(b, start, 'selected'))
            wait_native(lambda: read(listener), lambda value: not value, 'listener shutdown')
            key('BACK')
            return wait_for(stage + '_back', lambda b, _: flag(b, receive, 'focused') and flag(b, receive, 'selected'))

        def relaunch(step):
            nonlocal session
            appium(f'/session/{session}', method='DELETE')
            session = None
            terminate()
            vega('device', 'launch-app', '--device', args.serial, '--appName', component)
            session = open_session()
            return wait_for(step, lambda b, _: flag(b, receive, 'focused') and flag(b, receive, 'selected'))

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

        home = hub(home, 'hevc_default' if args.mirror_hevc else 'advertisement_default', False)
        if not args.mirror_hevc:
            check_advertisement(home, words, state_words, hub, relaunch)
            return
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
            raise TouchFailed('HEVC switch outside the visible settings area')
        touch(buttons[label])
        switch('hevc_touch_focus', True, True)
        for enabled in (False, True):
            key('ENTER')
            switch('hevc_remote_' + ('on' if enabled else 'off'), enabled, True)
            wait_native(lambda: sandbox(f'cat {pref}'), lambda value: value == str(int(enabled)), 'saved HEVC preference')
        key('BACK')
        wait_for('hevc_settings_back', lambda b, _: flag(b, settings, 'focused') and flag(b, settings, 'selected'))
        home = relaunch('hevc_relaunch')
        touch(home[settings])
        switch('hevc_persisted', True)
        key('BACK')
        home = wait_for('hevc_reopened_back', lambda b, _: flag(b, settings, 'focused') and flag(b, settings, 'selected'))
        home = hub(home, 'hevc_requested', True)
        if sandbox(f'cat {pref}') != '1':
            raise TouchFailed('Capability fallback changed the stored HEVC preference')
        if args.airplay_advertisement:
            check_advertisement(home, words, state_words, hub, relaunch)

    def check_advertisement(home, words, state_words, hub, relaunch):
        from test_vega_hub_audio import DEFAULT_ADVERTISEMENT, wait_for as wait_native

        settings = words['settings']
        names = {'video': 1, 'mirroring': 2, 'audio': 4, 'alac': 8, 'aac': 16}
        mask = DEFAULT_ADVERTISEMENT
        pref = '/data/airplay-advertisement'

        def switches(step, focused=None, warning=False, settle=False):
            previous = None

            def matches(buttons, app):
                nonlocal previous
                if not flag(buttons, settings, 'selected') or words['back'] not in buttons:
                    return False
                for name, bit in names.items():
                    item = app.find(f".//*[@test_id='airplay-advertise-{name}']")
                    if item is None or 'width' not in item.attrib:
                        return False
                    caption = words['advertise' + name.capitalize()] + ' · ' + state_words['on' if mask & bit else 'off']
                    if (item.findtext('.//text') != caption and
                            item.get('checked') != str(bool(mask & bit)).lower()):
                        return False
                    if focused == name and item.get('focused') != 'true':
                        return False
                    buttons[name] = item.attrib
                if settle:
                    # inputd-cli returns before the list stops moving. A tap
                    # during the animation stops the scroll without activating.
                    positions = [center(buttons[name]) for name in names]
                    if positions != previous:
                        previous = positions
                        return False
                if warning:
                    notice = app.find(".//*[@test_id='airplay-advertise-codec-required']")
                    return notice is not None and bool(''.join(notice.itertext()).strip())
                return True

            return wait_for('advertisement_' + step, matches)

        def open_settings(home, step):
            # A return from the receiver can expose the focused tab while
            # the menu is still moving. Tap once, using its settled position.
            previous = center(home[settings]) if settings in home else None

            def stable_home(buttons, _):
                nonlocal previous
                if (settings not in buttons or words['back'] in buttons or
                        not flag(buttons, receive, 'focused') or not flag(buttons, receive, 'selected')):
                    previous = None
                    return False
                position = center(buttons[settings])
                stable = position == previous
                previous = position
                return stable

            current = wait_for('advertisement_' + step + '_home', stable_home)
            touch(current[settings])

            # The VVD omits switches outside the visible scroll area from
            # the accessibility tree. Reveal the group before reading it.
            def loaded(buttons, app):
                if not flag(buttons, settings, 'selected') or words['back'] not in buttons:
                    return False
                buttons['group_visible'] = all(
                    app.find(f".//*[@test_id='airplay-advertise-{name}']") is not None for name in names)
                return True

            buttons = wait_for('advertisement_' + step + '_open', loaded)
            if not buttons['group_visible']:
                top = int(buttons[settings]['y']) + int(buttons[settings]['height'])
                bottom = int(buttons[words['back']]['y']) - 72
                x = str(center(buttons[settings])[0])
                shell('inputd-cli', 'swipe', x, str(bottom), x, str(top + (bottom - top) // 4), '--delay-release')
                time.sleep(1.1)
            return switches(step, settle=True)

        def visible(buttons, name, step):
            for attempt in range(3):
                top = int(buttons[settings]['y']) + int(buttons[settings]['height']) + 18
                bottom = int(buttons[words['back']]['y']) - 64  # Leave room for the live hint.
                x, y = center(buttons[name])
                if top < y < bottom:
                    return buttons[name]
                mid = (top + bottom) // 2
                start = bottom if y >= bottom else top
                shell('inputd-cli', 'swipe', str(x), str(start), str(x), str(mid), '--delay-release')
                time.sleep(1.1)
                buttons = switches(f'{step}_scroll_{attempt}', settle=True)
            raise TouchFailed('AirPlay switch outside the visible settings area')

        def saved():
            wait_native(lambda: sandbox(f'if test -f {pref}; then cat {pref}; fi'), lambda value: value == str(mask),
                        'the selected AirPlay advertisement')

        def back(step):
            key('BACK')
            return wait_for('advertisement_' + step + '_settings_back',
                            lambda b, _: flag(b, settings, 'focused') and flag(b, settings, 'selected'))

        # Only the UI changes the mask. Start and stop a real listener for
        # each selection, including when all three media announcements are off.
        for stage, target in (('both_codecs', 31), ('audio_only', 12), ('mirror_only', 10),
                              ('video_only', 9), ('all_off', 8)):
            buttons = open_settings(home, stage + '_before')
            for name, bit in names.items():
                if (mask ^ target) & bit:
                    step = stage + '_' + name
                    touch(visible(buttons, name, step))
                    mask ^= bit
                    buttons = switches(step, name)
                    saved()
            if stage == 'both_codecs':
                # Touch focused ALAC. Toggle it with the remote without
                # disturbing any of the other four choices.
                for suffix in ('off', 'on'):
                    key('ENTER')
                    mask ^= names['alac']
                    switches('remote_alac_' + suffix, 'alac')
                    saved()
            if stage == 'audio_only':
                touch(visible(buttons, 'alac', 'last_codec'))
                switches('last_codec_kept', 'alac', warning=True)
                saved()
                back('before_relaunch')
                home = relaunch('advertisement_relaunch')
                open_settings(home, 'persisted')
                saved()
            home = hub(back(stage), 'advertisement_' + stage, args.mirror_hevc, target)
            saved()

    try:
        version = re.search(r'^OS_VERSION="?([\d.]+)"?\s*$', shell('cat', '/etc/os-release'), re.M)
        report['osVersion'] = version[1] if version else None
        if report['osVersion'] != args.expect_os:
            if check_airplay:
                raise TouchFailed('Unexpected Vega OS version')
            raise RuntimeError(f'Expected Vega OS {args.expect_os}, found {report["osVersion"]}')
        enabled_toolkit = shell(f'if test -e {TOOLKIT_FLAG}; then echo existing; '
                                f'else touch {TOOLKIT_FLAG} && echo enabled; fi').strip() == 'enabled'
        if component in shell('vlcm', 'list', '--app-id', component):
            shell('vlcm', 'terminate-app', '--pkg-id', package)
        launch = subprocess.run(['vega', 'run-app', str(args.vpkg.resolve()), component, '-d', args.serial],
                                capture_output=True, text=True, timeout=120)
        if launch.returncode:
            if check_airplay:
                raise TouchFailed('VPKG launch failed')
            raise RuntimeError(launch.stderr or launch.stdout)
        if check_airplay:
            prepare_airplay()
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
        if args.receivers or check_airplay:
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
        if check_airplay:
            check_hub_options(buttons, locale, words)
        report['passed'] = True
    except Exception as error:
        if check_airplay:
            # Never save UI trees, identities, PINs or raw protocol errors.
            from test_vega_hub_audio import CheckFailed
            reason = str(error) if type(error) in (TouchFailed, CheckFailed) else type(error).__name__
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
            if check_airplay and report.get('passed'):
                report['checks']['receiverPreferencesRestored'] = True
        except Exception:
            if not check_airplay:
                raise
            report.update(passed=False, error='AirPlay test cleanup failed')
            raise SystemExit(report['error']) from None
        finally:
            try:
                if enabled_toolkit:
                    shell('rm', '-f', TOOLKIT_FLAG)
            finally:
                (args.output / 'result.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
