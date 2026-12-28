#!/usr/bin/env python3
"""Build and verify a ZIP with both Vega ARM64 editions for each supported runtime."""
import argparse
import hashlib
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

from build_vega_deat import (GENERAL_ID, REGIONAL_ID, ROOT, edition_directory,
                             package_filename, verify_package)

VERSIONS = ('1.1', '1.2', '2.0')
EDITIONS = {'general': GENERAL_ID, 'deat': REGIONAL_ID}


def write_member(output, name, contents):
    # A fresh archive of the same six packages must have the same digest.
    entry = zipfile.ZipInfo(name)
    entry.create_system = 3
    entry.external_attr = 0o100644 << 16
    output.writestr(entry, contents, compress_type=zipfile.ZIP_DEFLATED)


def package_matrix(directory, number, *, build):
    archive = directory / f'Buzin-Cast-Vega-{number}-arm64.zip'
    directory.mkdir(parents=True, exist_ok=True)
    # Verify immutable copies. Other builds can replace files in the shared
    # output directories while the SDK is inspecting their manifests.
    with tempfile.TemporaryDirectory(prefix='.vega-arm64-', dir=directory) as work:
        pending = Path(work) / archive.name
        checksums = {}
        with zipfile.ZipFile(pending, 'w') as output:
            for version in VERSIONS:
                minimum = None if version == '2.0' else version
                os_range = None if version == '1.1' else {'min': version, 'target': '2.0'}
                for edition, package_id in EDITIONS.items():
                    source = directory / edition_directory(edition, minimum)
                    if build:
                        command = [sys.executable, str(ROOT / 'tools/build_vega_deat.py'),
                                   '--edition', edition, '--target', 'aarch64',
                                   '--build-number', str(number), '--output', str(source)]
                        if minimum:
                            command.extend(['--os-min', minimum])
                        subprocess.run(command, cwd=ROOT, check=True)
                    name = f'buzincast-{edition}-vega-{version}-arm64-{number}.vpkg'
                    package = Path(work) / name
                    data = (source / package_filename(edition, 'aarch64')).read_bytes()
                    package.write_bytes(data)
                    verify_package(package, 'aarch64', number, package_id, os_range, ROOT / 'vega')
                    checksums[name] = hashlib.sha256(data).hexdigest()
                    write_member(output, name, data)
                    print(f'Validated {edition} {version} {number}', flush=True)
            manifest = ''.join(f'{digest}  {name}\n' for name, digest in checksums.items())
            write_member(output, 'SHA256SUMS.txt', manifest)
        with zipfile.ZipFile(pending) as saved:
            if (saved.namelist() != [*checksums, 'SHA256SUMS.txt']
                    or saved.read('SHA256SUMS.txt') != manifest.encode()
                    or any(hashlib.sha256(saved.read(name)).hexdigest() != digest
                           for name, digest in checksums.items())):
                raise RuntimeError('Failed to verify the contents of the ARM64 archive')
        pending.replace(archive)
    return archive


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--build-number', type=int, required=True)
    parser.add_argument('--output', type=Path, default=ROOT / 'build',
                        help='Parent of the six edition directories and the resulting ZIP')
    parser.add_argument('--archive-only', action='store_true',
                        help='Verify and package existing VPKGs without compiling them again')
    args = parser.parse_args()
    if not 1 <= args.build_number <= 9223372036854775807:
        parser.error('--build-number must be a positive 64-bit integer')
    archive = package_matrix(args.output.resolve(), args.build_number, build=not args.archive_only)
    print(f'{hashlib.sha256(archive.read_bytes()).hexdigest()}  {archive}')


if __name__ == '__main__':
    try:
        main()
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError, zipfile.BadZipFile) as error:
        sys.exit(str(error))
