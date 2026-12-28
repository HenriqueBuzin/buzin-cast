#!/usr/bin/env python3
"""Build a Vega edition in an isolated staging directory (DE/AT by default)."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib

from prepare_vega_airplay import prepare as prepare_airplay
from vega_brand_contract import check_manifest_icon, stage_brand_files, verify_staged_brand, verify_packaged_brand

ROOT = Path(__file__).resolve().parents[1]
GENERAL_ID = 'com.buzincast.tv'
REGIONAL_ID = 'com.buzincast.tv.deat'
ARCHITECTURES = ('armv7', 'aarch64', 'x86_64')
RN_1_2 = '@amazon-devices/react-native-kepler@4.0.0+rn0.83.0'
LEGACY_RUNTIME = '/com.amazon.kepler.keplerscript.runtime.loader_2@IKeplerScript_2_0'
MEDIA_INTERFACE_SDK = '2.0.13986'


def stage_legacy_runtime(project):
    profile = ROOT / 'vega-rn072'
    sdk_requirements = json.loads((profile / 'vega-sdk-requirements.json').read_text())
    legacy_version = sdk_requirements['vegaSdkVersion']
    installed = json.loads(subprocess.check_output(['vega', 'sdk', 'ls', '--json']))
    sdks = {entry['semver']: Path(entry['sdkPath']) for entry in installed['versions']
            if entry['channel'] == 'main' and not entry['isCorrupted']}
    for version in (legacy_version, MEDIA_INTERFACE_SDK):
        if version not in sdks:
            raise RuntimeError(f'Install Vega SDK {version} to build the OS 1.1 candidate')
    for filename in ('package.json', 'package-lock.json', 'babel.config.js', 'metro.config.js',
                     'vega-sdk-requirements.json'):
        shutil.copy2(profile / filename, project / filename)

    # SDK 0.23 accepts the legacy manifest format and RN 0.72 loader.
    manifest = project / 'manifest.toml'
    text = re.sub(r'(?ms)^\[(os\.version|network-traffic-policy\.cleartext)\]\n.*?(?=^\[|\Z)',
                  '', manifest.read_text(encoding='utf-8'))
    text = re.sub(r'(?m)^runtime-module = ".*"$', f'runtime-module = "{LEGACY_RUNTIME}"', text)
    manifest.write_text(text, encoding='utf-8')
    verify_staged_brand(ROOT / 'vega', project)

    # The old SDK can compile the import bindings but lacks the media IDL inputs.
    interface_dir = project / 'apmf/iface/com/amazon/kepler'
    interface_dir.mkdir(parents=True)
    packages = sdks[MEDIA_INTERFACE_SDK] / 'packages'
    for package, filename in {
        'W3CMediaInterface': 'w3cmedia.idl',
        'KeplerAudioInterface': 'audio.idl',
        'KeplerGraphicsInterface': 'graphics.idl',
        'KeplerMediaDescriptorInterface': 'media_descriptor.idl',
    }.items():
        include_path = f'*/*/*/build/aarch64/include/apmf/iface/com/amazon/kepler/{filename}'
        matches = list((packages / package).glob(include_path))
        if len(matches) != 1:
            raise RuntimeError(f'Expected {filename} in the installed Vega SDK {MEDIA_INTERFACE_SDK}')
        shutil.copy2(matches[0], interface_dir / filename)
        for document in matches[0].parent.glob('*.md'):
            shutil.copy2(document, interface_dir / document.name)

    node_bin = sdks[legacy_version] / 'runtimes/node/bin'
    if not (node_bin / 'node').is_file():
        raise RuntimeError(f'Vega SDK {legacy_version} is missing its Node runtime')
    env = {**os.environ, 'PATH': f'{node_bin}{os.pathsep}{os.environ.get("PATH", os.defpath)}'}
    subprocess.run(['npm', 'ci', '--ignore-scripts', '--no-audit', '--no-fund'], cwd=project, env=env, check=True)
    return env


def edition_directory(edition, os_min=None):
    return f'vega-{os_min}-{edition}' if os_min else f'vega-{edition}'


def package_filename(edition, architecture):
    prefix = 'buzincast_deat' if edition == 'deat' else 'buzincast'
    return f'{prefix}_{architecture}.vpkg'


def check_identity(manifest, app, package_id):
    check_manifest_icon(manifest)
    interactive, = manifest['components']['interactive']
    providers = [extra['component-id'] for extra in manifest.get('extras', [])
                 if extra.get('key') == 'interface.provider']
    if (manifest['package']['id'] != package_id or interactive['id'] != f'{package_id}.main'
            or app['name'] != f'{package_id}.main' or providers != [f'{package_id}.main']):
        raise RuntimeError(f'Expected {package_id} with matching manifest and React component IDs')


def stage_edition(workspace, package_id, os_min):
    project = workspace / 'vega'
    # Stage only the project's source files. Native CMake also uses the
    # existing shared C/C++ sources and pinned submodules under app/.
    paths = subprocess.check_output(
        ['git', 'ls-files', '-z', '--cached', '--', 'vega/'], cwd=ROOT)
    for path in set(paths.decode().split('\0')) - {''}:
        source = ROOT / path
        dest = workspace / path
        if source.is_file():
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, dest)
    # Ensure every newly authored brand source is staged even before Git add.
    # Both package IDs and all supported Vega OS runtime profiles use this art.
    stage_brand_files(ROOT / 'vega', project)
    shared = workspace / 'app/src/main/cpp'
    shared.parent.mkdir(parents=True)
    shared.symlink_to(ROOT / 'app/src/main/cpp', target_is_directory=True)

    manifest_file = project / 'manifest.toml'
    app_file = project / 'app.json'
    manifest_text = manifest_file.read_text(encoding='utf-8')
    app = json.loads(app_file.read_text(encoding='utf-8'))
    manifest = tomllib.loads(manifest_text)
    check_identity(manifest, app, GENERAL_ID)
    if package_id == REGIONAL_ID:
        manifest_text = re.sub(
            rf'(^(?:id|component-id)\s*=\s*"){re.escape(GENERAL_ID)}(\.main)?"',
            lambda match: match[1] + package_id + (match[2] or '') + '"',
            manifest_text, flags=re.MULTILINE)
        app['name'] = f'{package_id}.main'
        check_identity(tomllib.loads(manifest_text), app, package_id)
        manifest_file.write_text(manifest_text, encoding='utf-8')
        app_file.write_text(json.dumps(app, indent=2) + '\n', encoding='utf-8')
    if os_min == '1.2':
        target = manifest['os']['version']['target']
        subprocess.run(['vega', 'project', 'update-manifest', '--os-min', os_min,
                        '--os-version', target], cwd=project, check=True)
        staged_os = tomllib.loads(manifest_file.read_text(encoding='utf-8'))['os']['version']
        if staged_os != {'min': os_min, 'target': target}:
            raise RuntimeError('The SDK did not write the requested OS version range')
    verify_staged_brand(ROOT / 'vega', project)

    if os_min != '1.1':
        shutil.copytree(ROOT / 'vega/node_modules', project / 'node_modules', symlinks=True)
    if os_min == '1.2':
        # The 1.2 W3C system bundle reads the PlayerSession error enum. The
        # 4.0.2 npm package ships an empty module at that import path.
        subprocess.run(['npm', 'install', '--save-exact', '--ignore-scripts',
                        '--no-audit', '--no-fund', RN_1_2], cwd=project, check=True)
    generated = project / 'generated'
    generated.mkdir()
    prepare_airplay(generated / 'UxPlay')
    subprocess.run(['npm', 'run', 'prepare:adaptive'], cwd=ROOT / 'vega', check=True)
    for filename in ('shaka-player.compiled.js', 'Shaka-LICENSE'):
        shutil.copy2(ROOT / 'vega/generated' / filename, generated / filename)
    return project


def verify_package(package, architecture, build_number, package_id, os_version, project):
    def read(entry):
        return subprocess.check_output(['vega', 'exec', 'vpt', 'dump', package, entry], cwd=project)

    manifest = tomllib.loads(read('manifest.toml').decode('utf-8'))
    app = json.loads(read('bundle/assets/app.json'))
    check_identity(manifest, app, package_id)
    if manifest.get('os', {}).get('version') != os_version:
        raise RuntimeError(f'{package.name} has an unexpected OS version range')
    if os_version is None:
        modules = {entry['id'] for entry in manifest['needs']['module']}
        if (manifest['components']['interactive'][0]['runtime-module'] != LEGACY_RUNTIME
                or '/com.amazon.kepler.keplerscript_2@IKeplerScript_1' not in modules
                or '/com.amazon.kepler.w3cmedia_2@IW3cmedia_1' not in modules):
            raise RuntimeError(f'{package.name} has unexpected legacy runtime dependencies')
    if build_number is not None:
        # The SDK writes the build-number override to the package metadata.
        built = json.loads(read('meta-info/build-info.json'))['data']['build-number']
        if built != build_number:
            raise RuntimeError(f'{package.name} has an unexpected build number')
    with tempfile.TemporaryDirectory(prefix='vega-edition-check-') as work:
        def extract(entry):
            output = Path(work) / Path(entry).name
            subprocess.run(['vega', 'exec', 'vpt', 'dump', '--dest-path', output, package, entry],
                           cwd=project, check=True, stdout=subprocess.DEVNULL)
            return output.read_bytes()

        verify_packaged_brand(project, extract)
        library = Path(work) / 'libBuzinNetwork.so'
        subprocess.run(['vega', 'exec', 'vpt', 'dump', '--dest-path', library, package,
                        f'lib/{architecture}/libBuzinNetwork.so'], cwd=project, check=True, stdout=subprocess.DEVNULL)
        native = library.read_bytes()
    # Check the ELF itself as well as the architecture in its VPKG path.
    elf_class, machine = {'aarch64': (2, 183), 'armv7': (1, 40), 'x86_64': (2, 62)}[architecture]
    if (len(native) < 20 or native[:6] != b'\x7fELF' + bytes([elf_class, 1])
            or int.from_bytes(native[18:20], 'little') != machine):
        raise RuntimeError(f'{package.name} does not contain a {architecture} native library')
    saving_markers = (b'/data/recordings', b'/data/downloads', b'libopenh264')
    saving_unavailable = b'Media saving is unavailable in this edition' in native
    if package_id == REGIONAL_ID:
        matches_edition = saving_unavailable and not any(marker in native for marker in saving_markers)
    else:
        matches_edition = not saving_unavailable and all(marker in native for marker in saving_markers)
    if not matches_edition:
        raise RuntimeError(f'{package.name} has unexpected native media saving support')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--edition', choices=('general', 'deat'), default='deat')
    parser.add_argument('--os-min', choices=('1.1', '1.2'), help='Build a Vega OS compatibility candidate')
    parser.add_argument('--target', choices=ARCHITECTURES, help='Build a single architecture')
    parser.add_argument('--build-number', type=int)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    if args.build_number is not None and not 1 <= args.build_number <= 9223372036854775807:
        parser.error('--build-number must be a positive 64-bit integer')
    if not (ROOT / 'vega/node_modules/.bin/react-native').is_file():
        parser.error('Install the Vega project dependencies with npm ci first')

    package_id = REGIONAL_ID if args.edition == 'deat' else GENERAL_ID
    default_directory = edition_directory(args.edition, args.os_min)
    output = (args.output or ROOT / 'build' / default_directory).resolve()
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.stage-', dir=output) as work:
        project = stage_edition(Path(work), package_id, args.os_min)
        env = stage_legacy_runtime(project) if args.os_min == '1.1' else None
        os_version = tomllib.loads((project / 'manifest.toml').read_text(encoding='utf-8')).get('os', {}).get('version')
        command = ['node_modules/.bin/react-native', 'build-vega', '--build-type', 'Release']
        if args.target:
            command += ['--target', args.target]
        if args.build_number is not None:
            command += ['--build-number', str(args.build_number)]
        subprocess.run(command, cwd=project, env=env, check=True)
        packages = {}
        for architecture in (args.target,) if args.target else ARCHITECTURES:
            source = project / f'build/{architecture}-release/buzincast_{architecture}.vpkg'
            verify_package(source, architecture, args.build_number, package_id, os_version, project)
            packages[architecture] = source
        for architecture, source in packages.items():
            destination = output / package_filename(args.edition, architecture)
            source.replace(destination)
            print(destination)


if __name__ == '__main__':
    try:
        main()
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
