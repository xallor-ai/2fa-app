import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location('source_package', Path(__file__).resolve().parents[1]/'package-source.py')
pack = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pack)


class SourcePackageTest(unittest.TestCase):
    def fixture(self, root):
        for name in pack.ROOT_FILES:
            (root/name).write_text('fixture '+name, encoding='utf-8')
        for name in pack.SOURCE_DIRS:
            (root/name).mkdir()
            (root/name/'source.txt').write_text('fixture '+name, encoding='utf-8')

    def test_reproducible_archive_has_exact_hashes_and_excludes_workstation_state(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); self.fixture(root)
            for name in ['app/build', '.tools', 'evidence', 'server/runtime', 'scripts/__pycache__']:
                (root/name).mkdir(parents=True)
                (root/name/'must-not-ship.txt').write_text('not source')
            (root/'app/local.properties').write_text('sdk.dir=workstation')
            a, b = pack.package(root, root/'a.zip'), pack.package(root, root/'b.zip')
            self.assertEqual(a['sha256'], b['sha256'])
            with zipfile.ZipFile(root/'a.zip') as archive:
                self.assertFalse(any('must-not-ship' in n or n.endswith('local.properties') for n in archive.namelist()))
                manifest = json.loads(archive.read('SOURCE-PACKAGE.json'))
                self.assertEqual(set(archive.namelist()), {r['path'] for r in manifest['files']} | {'SOURCE-PACKAGE.json'})
                for row in manifest['files']:
                    self.assertEqual(row['sha256'], hashlib.sha256(archive.read(row['path'])).hexdigest())
                self.assertTrue(archive.getinfo('gradlew').external_attr >> 16 & 0o111)
            self.assertFalse(a['buildVerified'])

    def test_runtime_material_in_source_is_rejected_instead_of_silently_shipped(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); self.fixture(root)
            for name in ['release.p12', '.env.production', '.ENV.Production', 'database.SQLITE', 'server.secret', 'SERVER.SECRET']:
                path = root/'server'/name; path.write_bytes(b'fixture')
                with self.assertRaisesRegex(ValueError, 'credential/runtime'):
                    pack.package(root, root/'bad.zip')
                self.assertFalse((root/'bad.zip').exists()); path.unlink()

    def test_harmony_generated_output_is_excluded_and_signing_material_is_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder).resolve(); self.fixture(root)
            harmony = root/'clients/harmony'
            for name in ['oh_modules/dep', '.hvigor/cache', 'entry/build/outputs', '.preview/x']:
                (harmony/name).mkdir(parents=True)
                (harmony/name/'generated.txt').write_text('not source')
            (harmony/'core').mkdir(); (harmony/'core/BuildProfile.ets').write_text('generated')
            (harmony/'entry').mkdir(exist_ok=True); (harmony/'entry/oh-package-lock.json5').write_text('generated')
            (harmony/'entry/oh-package.json5').write_text('{}')
            names = [p.relative_to(root).as_posix() for p in pack.select_sources(root)]
            self.assertIn('clients/harmony/entry/oh-package.json5', names)
            self.assertFalse(any('generated' in n or n.endswith(('BuildProfile.ets', 'oh-package-lock.json5')) for n in names))
            for name in ['entry-default-signed.hap', 'debug.p7b', 'debug.cer', 'request.csr']:
                path = harmony/name; path.write_bytes(b'fixture')
                with self.assertRaisesRegex(ValueError, 'credential/runtime'):
                    pack.select_sources(root)
                path.unlink()

    def test_missing_source_or_existing_export_is_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); self.fixture(root)
            out = root/'existing.zip'; out.write_bytes(b'keep')
            with self.assertRaises(ValueError): pack.package(root, out)
            self.assertEqual(b'keep', out.read_bytes())
            (root/'gradlew').unlink()
            with self.assertRaisesRegex(ValueError, 'Required source'): pack.package(root, root/'new.zip')


if __name__ == '__main__': unittest.main()
