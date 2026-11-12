"""Reject changed cached tools and unsafe executable members without downloading or executing them."""
import hashlib
import importlib.util
import io
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile

path = Path(__file__).resolve().parents[1]/'check-workflows.py'
spec = importlib.util.spec_from_file_location('check_workflows', path)
checker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checker)


class WorkflowToolTest(unittest.TestCase):
    def fixture(self, root, data, host='Windows', expected=None):
        suffix = checker.ARCHIVES[host][0]
        folder = root/'.tools'/f'actionlint-{checker.VERSION}-{host.lower()}'
        folder.mkdir(parents=True)
        (folder/f'actionlint_{checker.VERSION}_{suffix}').write_bytes(data)
        self.enterContext(patch.object(checker, 'ROOT', root))
        self.enterContext(patch.object(checker, 'ARCHIVES', {host: (suffix, expected or hashlib.sha256(data).hexdigest())}))
        self.enterContext(patch.object(checker.platform, 'system', return_value=host))
        self.enterContext(patch.object(checker.platform, 'machine', return_value='x86_64'))
        self.enterContext(patch.object(checker.urllib.request, 'urlopen', side_effect=AssertionError('No network in gate tests')))
        return folder

    def archive(self, name='actionlint.exe'):
        out = io.BytesIO()
        with zipfile.ZipFile(out, 'w') as archive:
            archive.writestr(name, b'public nonexecutable tool fixture')
            archive.writestr('../outside.txt', b'must not be extracted')
        return out.getvalue()

    def test_corrupt_cached_archive_is_not_executed_or_silently_replaced(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            folder = self.fixture(root, self.archive(), expected='0'*64)
            with self.assertRaisesRegex(RuntimeError, 'archive differs'):
                checker.executable()
            self.assertFalse((folder/'actionlint.exe').exists())

    def test_only_exact_member_is_written_and_changed_binary_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); folder = self.fixture(root, self.archive())
            binary, provenance = checker.executable()
            self.assertEqual(folder/'actionlint.exe', binary)
            self.assertFalse((folder.parent/'outside.txt').exists())
            self.assertEqual(hashlib.sha256(binary.read_bytes()).hexdigest(), provenance['executableSha256'])
            binary.write_bytes(b'changed')
            with self.assertRaisesRegex(RuntimeError, 'Installed workflow checker differs'):
                checker.executable()
            self.assertEqual(b'changed', binary.read_bytes())

    def test_zip_without_the_exact_root_executable_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); folder = self.fixture(root, self.archive('../actionlint.exe'))
            with self.assertRaisesRegex(RuntimeError, 'Unexpected.*entry'):
                checker.executable()
            self.assertFalse((folder.parent/'actionlint.exe').exists())

    def test_linux_symlink_cannot_be_installed_as_the_executable(self):
        out = io.BytesIO()
        with tarfile.open(fileobj=out, mode='w:gz') as archive:
            member = tarfile.TarInfo('actionlint'); member.type = tarfile.SYMTYPE; member.linkname = '../outside'
            archive.addfile(member)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); folder = self.fixture(root, out.getvalue(), 'Linux')
            with self.assertRaisesRegex(RuntimeError, 'Unexpected.*entry'):
                checker.executable()
            self.assertFalse((folder/'actionlint').exists())


if __name__ == '__main__':
    unittest.main()
