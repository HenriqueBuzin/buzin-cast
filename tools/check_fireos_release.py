"""Check Fire OS release identities, receiver ABIs, signatures and emulator smoke evidence."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parents[1]
ANDROID = '{http://schemas.android.com/apk/res/android}'
TARGETS = ('legacy', 'compat', 'modern')
REGIONS = ('general', 'nodownload')
EDITIONS = {f'{target}.{region}' for target in TARGETS for region in REGIONS}
SMOKE_APIS = {'legacy': (17, 22), 'compat': (22,), 'modern': (25, 28, 30)}
DEVICE_ABIS = {
    'legacy': {'armeabi-v7a'},
    'compat': {'armeabi-v7a', 'arm64-v8a'},
    'modern': {'armeabi-v7a', 'arm64-v8a'},
}


def load_plan(path):
    plan = {}
    for line in path.read_text(encoding='utf-8').splitlines():
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        key, value = line.split('=', 1)
        if key in plan:
            raise ValueError('Duplicate release plan property: ' + key)
        plan[key] = value.strip()
    if not re.fullmatch(r'\d+\.\d+\.\d+', plan['versionName']):
        raise ValueError('Expected a semantic base versionName')
    if [int(plan[target + '.minSdk']) for target in TARGETS] != [17, 22, 25]:
        raise ValueError('Release must retain the API17/22/25 coverage boundaries')
    for region in REGIONS:
        codes = [int(plan[f'{target}.{region}.versionCode']) for target in TARGETS]
        if not 0 < codes[0] < codes[1] < codes[2] <= 2100000000:
            raise ValueError('Higher minimum API requires a higher versionCode: ' + region)
    return plan


def expected(plan, edition):
    target, region = edition.split('.')
    suffix = '-legacy' if target == 'legacy' else '-compat' if target == 'compat' else ''
    return {
        'package': 'com.buzincast.tv' + ('.deat' if region == 'nodownload' else ''),
        'versionCode': int(plan[edition + '.versionCode']),
        'versionName': plan['versionName'] + suffix + ('-nodownload' if region == 'nodownload' else ''),
        'minSdk': int(plan[target + '.minSdk']),
        'debuggable': False,
    }


def read_manifest(path):
    root = ET.parse(path).getroot()
    sdk = root.find('uses-sdk')
    app = root.find('application')
    if sdk is None or app is None or sdk.get(ANDROID + 'maxSdkVersion') is not None:
        raise ValueError('Missing application/SDK or an unexpected maximum SDK filter')
    return {'package': root.get('package'), 'versionCode': int(root.get(ANDROID + 'versionCode')),
            'versionName': root.get(ANDROID + 'versionName'), 'minSdk': int(sdk.get(ANDROID + 'minSdkVersion')),
            'debuggable': app.get(ANDROID + 'debuggable', 'false') != 'false'}


def read_apk(path, aapt):
    output = subprocess.check_output([aapt, 'dump', 'badging', str(path)], timeout=60).decode('utf-8', 'replace')
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", output, re.M)
    sdk = re.search(r"^sdkVersion:'(\d+)'", output, re.M)
    if not package or not sdk or re.search(r'^maxSdkVersion:', output, re.M):
        raise ValueError('Missing APK identity/SDK or an unexpected maximum SDK filter')
    return {'package': package[1], 'versionCode': int(package[2]), 'versionName': package[3],
            'minSdk': int(sdk[1]), 'debuggable': 'application-debuggable' in output}


def receiver_abis(path, target):
    library = 'libfireos3_probe.so' if target == 'legacy' else 'libairplay_native.so'
    pattern = re.compile(r'lib/([^/]+)/' + re.escape(library))
    with ZipFile(path) as archive:
        return {match[1] for name in archive.namelist() if (match := pattern.fullmatch(name))}


def extract_signer_fingerprint(output):
    certificates = {value.lower() for value in re.findall(
        r'^(?:V\d+ Signer(?: #\d+)?:|Signer #\d+) certificate SHA-256 digest: ([0-9a-f]{64})\s*$',
        output, re.M | re.I,
    )}
    if len(certificates) != 1 or 'CN=Android Debug' in output:
        raise ValueError('Expected a single non-debug signing certificate')
    return certificates.pop()


def signer_fingerprint(path, apksigner_jar, min_sdk):
    output = subprocess.check_output(
        ['java', '-jar', str(apksigner_jar), 'verify', '--print-certs',
         '--min-sdk-version', str(min_sdk), str(path)],
        stderr=subprocess.STDOUT, timeout=60,
    ).decode('utf-8', 'replace')
    return extract_signer_fingerprint(output)


def verify_smoke(inputs, verified_apks, require_all):
    results = {}
    executions = []
    seen_executions = set()
    for item in inputs:
        edition, filename = item.split('=', 1)
        apk = verified_apks.get(edition)
        if not apk:
            raise ValueError('Smoke report needs its APK input: ' + edition)
        evidence = json.loads(Path(filename).read_text(encoding='utf-8'))
        if not isinstance(evidence, dict):
            raise ValueError('Expected a JSON object in smoke report: ' + edition)
        api = evidence.get('device_sdk')
        target = edition.split('.')[0]
        if type(api) is not int or api not in SMOKE_APIS[target] or evidence.get('target') != target:
            raise ValueError('Unexpected target or device API in smoke report: ' + edition)
        if evidence.get('apk_sha256') != apk['sha256'] or evidence.get('package') != apk['package']:
            raise ValueError(f'Smoke report is for a different APK: {edition} API{api}')
        if (evidence.get('status') != 'pass' or evidence.get('native_rtsp') != 'pass'
                or evidence.get('matching_public_key') != 'pass'
                or evidence.get('certificate_sha256') != apk['certificate_sha256']):
            raise ValueError(f'Smoke report did not pass all required checks: {edition} API{api}')
        device_abi = evidence.get('device_abi')
        installed_abi = evidence.get('installed_abi')
        native_bridge = evidence.get('native_bridge')
        if native_bridge == '0':
            native_bridge = None
        if installed_abi and installed_abi not in apk['nativeReceiverAbis']:
            raise ValueError(f'Smoke report used an ABI missing from the APK: {edition} API{api}')
        execution = (edition, api, device_abi, installed_abi, native_bridge or None)
        if execution in seen_executions:
            raise ValueError(f'Repeated smoke report: {edition} API{api} ({device_abi}, {installed_abi})')
        seen_executions.add(execution)
        results.setdefault(edition, set()).add(api)
        executions.append({'edition': edition, 'api': api, 'deviceAbi': device_abi,
                           'installedAbi': installed_abi, 'nativeBridge': native_bridge or None})
    if require_all:
        missing = [f'{edition} API{api}' for edition in sorted(EDITIONS)
                   for api in SMOKE_APIS[edition.split('.')[0]] if api not in results.get(edition, [])]
        if missing:
            raise ValueError('Missing smoke evidence: ' + ', '.join(missing))
    return {edition: sorted(apis) for edition, apis in results.items()}, executions


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--plan', type=Path, default=ROOT / 'gradle/fireos-release.properties')
    parser.add_argument('--manifest', action='append', default=[], metavar='EDITION=PATH')
    parser.add_argument('--apk', action='append', default=[], metavar='EDITION=PATH')
    parser.add_argument('--aapt', help='Required with --apk')
    parser.add_argument('--apksigner-jar', type=Path, help='Verify APK signatures and require the same signer within each listing')
    parser.add_argument('--require-all', action='store_true', help='Require all six editions and ARM receiver libraries in APK inputs')
    parser.add_argument('--smoke', action='append', default=[], metavar='EDITION=REPORT_JSON', help='Match passing emulator evidence to the signed APK')
    parser.add_argument('--require-smoke', action='store_true', help='Require the full six-APK emulator smoke matrix')
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    report = {'status': 'failed', 'verified': [], 'completeSet': False, 'deviceTargetingVerified': False,
              'signaturesVerified': False, 'scope': 'Version/package/API identity, APK receiver ABIs and optional signing checks'}
    try:
        if args.apksigner_jar and (not args.apk or args.manifest):
            raise ValueError('Signature verification requires APK inputs only')
        if (args.smoke or args.require_smoke) and not args.apksigner_jar:
            raise ValueError('Matching smoke reports requires --apksigner-jar')
        plan = load_plan(args.plan)
        report['plan_sha256'] = hashlib.sha256(args.plan.read_bytes()).hexdigest()
        seen = set()
        listing_signers = {}
        for kind, inputs in (('manifest', args.manifest), ('apk', args.apk)):
            for item in inputs:
                edition, filename = item.split('=', 1)
                if edition not in EDITIONS or edition in seen:
                    raise ValueError('Unknown or repeated edition: ' + edition)
                if kind == 'apk' and not args.aapt:
                    raise ValueError('--apk requires --aapt')
                path = Path(filename)
                actual = read_manifest(path) if kind == 'manifest' else read_apk(path, args.aapt)
                wanted = expected(plan, edition)
                if actual != wanted:
                    raise ValueError(f'{edition}: identity differs; expected {wanted}, found {actual}')
                item_report = {'edition': edition, 'kind': kind, **actual,
                               'sha256': hashlib.sha256(path.read_bytes()).hexdigest()}
                if kind == 'apk':
                    target = edition.split('.')[0]
                    abis = receiver_abis(path, target)
                    missing_abis = DEVICE_ABIS[target] - abis
                    if missing_abis and (args.require_all or args.require_smoke):
                        raise ValueError(f'{edition}: missing native receiver libraries for ' + ', '.join(sorted(missing_abis)))
                    item_report['nativeReceiverAbis'] = sorted(abis)
                if args.apksigner_jar:
                    try:
                        fingerprint = signer_fingerprint(path, args.apksigner_jar, actual['minSdk'])
                    except subprocess.CalledProcessError as error:
                        raise ValueError(f'{edition}: apksigner rejected the APK (exit {error.returncode})') from error
                    previous = listing_signers.setdefault(actual['package'], fingerprint)
                    if fingerprint != previous:
                        raise ValueError(f'{edition}: signing certificate differs within {actual["package"]}')
                    item_report['certificate_sha256'] = fingerprint
                seen.add(edition)
                report['verified'].append(item_report)
        report['completeSet'] = seen == EDITIONS
        if args.require_all and not report['completeSet']:
            raise ValueError('Missing editions: ' + ', '.join(sorted(EDITIONS - seen)))
        report['signaturesVerified'] = bool(args.apksigner_jar)
        if args.smoke or args.require_smoke:
            apks = {item['edition']: item for item in report['verified']}
            report['emulatorSmoke'], report['emulatorExecutions'] = verify_smoke(
                args.smoke, apks, args.require_smoke,
            )
        report['status'] = 'pass'
    except (ValueError, KeyError, TypeError, OSError, BadZipFile, ET.ParseError, subprocess.SubprocessError) as error:
        report['error'] = str(error)
    serialized = json.dumps(report, indent=2) + '\n'
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(serialized, encoding='utf-8')
    print(serialized, end='')
    return 0 if report['status'] == 'pass' else 1


if __name__ == '__main__':
    raise SystemExit(main())
