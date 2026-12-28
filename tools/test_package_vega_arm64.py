"""Exercise the release matrix without needing the Vega SDK in CI."""
from contextlib import redirect_stdout
import hashlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from build_vega_deat import GENERAL_ID, REGIONAL_ID, edition_directory, package_filename
from package_vega_arm64 import package_matrix


class PackageMatrixTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        self.enterContext(redirect_stdout(io.StringIO()))

    def test_build_targets_are_isolated_and_can_be_archived_again(self):
        calls = []

        def build(command, cwd, check):
            self.assertTrue(check)
            options = dict(zip(command[2::2], command[3::2]))
            self.assertEqual(options['--target'], 'aarch64')
            self.assertEqual(options['--build-number'], '72')
            edition = options['--edition']
            version = options.get('--os-min', '2.0')
            location = Path(options['--output'])
            calls.append((edition, version, location.name))
            # A collision between the two compatibility builds would overwrite
            # the first candidate before the archive-only invocation.
            location.mkdir()
            name = 'buzincast_deat' if edition == 'deat' else 'buzincast'
            (location / f'{name}_aarch64.vpkg').write_bytes(f'{edition}/{version}'.encode())

        def verify(package, architecture, number, identifier, os_range, project):
            self.assertEqual((architecture, number), ('aarch64', 72))
            edition, version = package.read_text().split('/')
            self.assertEqual(identifier, GENERAL_ID if edition == 'general' else REGIONAL_ID)
            expected = None if version == '1.1' else {'min': version, 'target': '2.0'}
            self.assertEqual(os_range, expected)
            self.assertEqual(package.name, f'buzincast-{edition}-vega-{version}-arm64-72.vpkg')

        with patch('package_vega_arm64.subprocess.run', side_effect=build), \
                patch('package_vega_arm64.verify_package', side_effect=verify) as checked:
            archive = package_matrix(self.root, 72, build=True)
            original = archive.read_bytes()
            self.assertEqual(package_matrix(self.root, 72, build=False).read_bytes(), original)
            self.assertEqual(checked.call_count, 12)
        self.assertCountEqual(calls, [
            (edition, version, f'{folder}-{edition}')
            for version, folder in [('1.1', 'vega-1.1'), ('1.2', 'vega-1.2'), ('2.0', 'vega')]
            for edition in ['general', 'deat']
        ])
        with zipfile.ZipFile(archive) as saved:
            self.assertEqual(len(saved.namelist()), 7)
            sums = saved.read('SHA256SUMS.txt').decode().splitlines()
            self.assertEqual(len(sums), 6)
            for line in sums:
                digest, name = line.split()
                self.assertEqual(hashlib.sha256(saved.read(name)).hexdigest(), digest)

    def test_verification_failure_preserves_previous_archive(self):
        previous = self.root / 'Buzin-Cast-Vega-72-arm64.zip'
        previous.write_bytes(b'previous')
        location = self.root / edition_directory('general', '1.1')
        location.mkdir()
        (location / package_filename('general', 'aarch64')).write_bytes(b'wrong version')
        with patch('package_vega_arm64.verify_package', side_effect=RuntimeError('wrong version')):
            with self.assertRaisesRegex(RuntimeError, 'wrong version'):
                package_matrix(self.root, 72, build=False)
        self.assertEqual(previous.read_bytes(), b'previous')
        self.assertEqual(set(self.root.iterdir()), {location, previous})

    def test_missing_build_does_not_create_a_partial_archive(self):
        with self.assertRaises(FileNotFoundError):
            package_matrix(self.root, 72, build=False)
        self.assertEqual(list(self.root.iterdir()), [])


if __name__ == '__main__':
    unittest.main()
