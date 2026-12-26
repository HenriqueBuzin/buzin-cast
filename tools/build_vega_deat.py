#!/usr/bin/env python3
"""Build the separate DE/AT Vega edition from the current checkout."""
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


def check_identity(manifest, app, package_id):
    interactive, = manifest['components']['interactive']
    if (manifest['package']['id'] != package_id or interactive['id'] != f'{package_id}.main'
            or app['name'] != f'{package_id}.main'):
        raise RuntimeError(f'Expected {package_id} with matching manifest and React component IDs')


def stage_edition(workspace):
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
    check_identity(tomllib.loads(manifest_text), app, GENERAL_ID)
    manifest_text = re.sub(
        rf'(^id\s*=\s*"){re.escape(GENERAL_ID)}(\.main)?"',
        lambda match: match[1] + REGIONAL_ID + (match[2] or '') + '"', manifest_text, flags=re.MULTILINE)
    app['name'] = f'{REGIONAL_ID}.main'
    check_identity(tomllib.loads(manifest_text), app, REGIONAL_ID)
    manifest_file.write_text(manifest_text, encoding='utf-8')
    app_file.write_text(json.dumps(app, indent=2) + '\n', encoding='utf-8')

    shutil.copytree(ROOT / 'vega/node_modules', project / 'node_modules', symlinks=True)
    generated = project / 'generated'
    generated.mkdir()
    prepare_airplay(generated / 'UxPlay')
    subprocess.run(['npm', 'run', 'prepare:adaptive'], cwd=ROOT / 'vega', check=True)
    for filename in ('shaka-player.compiled.js', 'Shaka-LICENSE'):
        shutil.copy2(ROOT / 'vega/generated' / filename, generated / filename)
    return project


def verify_package(package, architecture, build_number):
    def read(entry):
        return subprocess.check_output(['vega', 'exec', 'vpt', 'dump', package, entry])

    manifest = tomllib.loads(read('manifest.toml').decode('utf-8'))
    app = json.loads(read('bundle/assets/app.json'))
    check_identity(manifest, app, REGIONAL_ID)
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
    if (b'Media saving is unavailable in this edition' not in native
            or any(marker in native for marker in (b'/data/recordings', b'/data/downloads', b'libopenh264'))):
        raise RuntimeError(f'{package.name} has unexpected native media saving support')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--target', choices=ARCHITECTURES, help='Build a single architecture')
    parser.add_argument('--build-number', type=int)
    parser.add_argument('--output', type=Path, default=ROOT / 'build/vega-deat')
    args = parser.parse_args()
    if args.build_number is not None and not 1 <= args.build_number <= 9223372036854775807:
        parser.error('--build-number must be a positive 64-bit integer')
    if not (ROOT / 'vega/node_modules/.bin/react-native').is_file():
        parser.error('Install the Vega project dependencies with npm ci first')

    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.stage-', dir=output) as work:
        project = stage_edition(Path(work))
        command = ['node_modules/.bin/react-native', 'build-vega', '--build-type', 'Release']
        if args.target:
            command += ['--target', args.target]
        if args.build_number is not None:
            command += ['--build-number', str(args.build_number)]
        subprocess.run(command, cwd=project, check=True)
        packages = {}
        for architecture in (args.target,) if args.target else ARCHITECTURES:
            source = project / f'build/{architecture}-release/buzincast_{architecture}.vpkg'
            verify_package(source, architecture, args.build_number)
            packages[architecture] = source
        for architecture, source in packages.items():
            destination = output / f'buzincast_deat_{architecture}.vpkg'
            source.replace(destination)
            print(destination)


if __name__ == '__main__':
    try:
        main()
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
