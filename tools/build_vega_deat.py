#!/usr/bin/env python3
"""Build a Vega edition in an isolated staging directory (DE/AT by default)."""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib

from prepare_vega_airplay import prepare as prepare_airplay

ROOT = Path(__file__).resolve().parents[1]
GENERAL_ID = 'com.buzincast.tv'
REGIONAL_ID = 'com.buzincast.tv.deat'
ARCHITECTURES = ('armv7', 'aarch64', 'x86_64')
RN_1_2 = '@amazon-devices/react-native-kepler@4.0.0+rn0.83.0'


def check_identity(manifest, app, package_id):
    interactive, = manifest['components']['interactive']
    if (manifest['package']['id'] != package_id or interactive['id'] != f'{package_id}.main'
            or app['name'] != f'{package_id}.main'):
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
            rf'(^id\s*=\s*"){re.escape(GENERAL_ID)}(\.main)?"',
            lambda match: match[1] + package_id + (match[2] or '') + '"',
            manifest_text, flags=re.MULTILINE)
        app['name'] = f'{package_id}.main'
        check_identity(tomllib.loads(manifest_text), app, package_id)
        manifest_file.write_text(manifest_text, encoding='utf-8')
        app_file.write_text(json.dumps(app, indent=2) + '\n', encoding='utf-8')
    if os_min:
        target = manifest['os']['version']['target']
        subprocess.run(['vega', 'project', 'update-manifest', '--os-min', os_min,
                        '--os-version', target], cwd=project, check=True)
        staged_os = tomllib.loads(manifest_file.read_text(encoding='utf-8'))['os']['version']
        if staged_os != {'min': os_min, 'target': target}:
            raise RuntimeError('The SDK did not write the requested OS version range')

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


def verify_package(package, architecture, build_number, package_id, os_version):
    def read(entry):
        return subprocess.check_output(['vega', 'exec', 'vpt', 'dump', package, entry])

    manifest = tomllib.loads(read('manifest.toml').decode('utf-8'))
    app = json.loads(read('bundle/assets/app.json'))
    check_identity(manifest, app, package_id)
    if manifest['os']['version'] != os_version:
        raise RuntimeError(f'{package.name} has an unexpected OS version range')
    if build_number is not None:
        # The SDK writes the build-number override to the package metadata.
        built = json.loads(read('meta-info/build-info.json'))['data']['build-number']
        if built != build_number:
            raise RuntimeError(f'{package.name} has an unexpected build number')
    with tempfile.TemporaryDirectory(prefix='vega-edition-check-') as work:
        library = Path(work) / 'libBuzinNetwork.so'
        subprocess.run(['vega', 'exec', 'vpt', 'dump', '--dest-path', library, package,
                        f'lib/{architecture}/libBuzinNetwork.so'], check=True, stdout=subprocess.DEVNULL)
        native = library.read_bytes()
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
    parser.add_argument('--os-min', choices=('1.2',), help='Build a Vega OS 1.2 test candidate')
    parser.add_argument('--target', choices=ARCHITECTURES, help='Build a single architecture')
    parser.add_argument('--build-number', type=int)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    if args.build_number is not None and not 1 <= args.build_number <= 9223372036854775807:
        parser.error('--build-number must be a positive 64-bit integer')
    if not (ROOT / 'vega/node_modules/.bin/react-native').is_file():
        parser.error('Install the Vega project dependencies with npm ci first')

    package_id = REGIONAL_ID if args.edition == 'deat' else GENERAL_ID
    filename = 'buzincast_deat' if args.edition == 'deat' else 'buzincast'
    default_directory = f'vega-1.2-{args.edition}' if args.os_min else f'vega-{args.edition}'
    output = (args.output or ROOT / 'build' / default_directory).resolve()
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.stage-', dir=output) as work:
        project = stage_edition(Path(work), package_id, args.os_min)
        os_version = tomllib.loads((project / 'manifest.toml').read_text(encoding='utf-8'))['os']['version']
        command = ['node_modules/.bin/react-native', 'build-vega', '--build-type', 'Release']
        if args.target:
            command += ['--target', args.target]
        if args.build_number is not None:
            command += ['--build-number', str(args.build_number)]
        subprocess.run(command, cwd=project, check=True)
        packages = {}
        for architecture in (args.target,) if args.target else ARCHITECTURES:
            source = project / f'build/{architecture}-release/buzincast_{architecture}.vpkg'
            verify_package(source, architecture, args.build_number, package_id, os_version)
            packages[architecture] = source
        for architecture, source in packages.items():
            destination = output / f'{filename}_{architecture}.vpkg'
            source.replace(destination)
            print(destination)


if __name__ == '__main__':
    try:
        main()
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
