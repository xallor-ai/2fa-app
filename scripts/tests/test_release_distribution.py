from pathlib import Path
import unittest,tempfile,zipfile,hashlib,sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_account_fixture import extract_distribution

class DistributionTest(unittest.TestCase):
    def fixture(self,folder,extra=None):
        path=Path(folder)/'input.zip'
        with zipfile.ZipFile(path,'w') as archive:
            archive.writestr('server/lib/server-0.1.0-dev.jar',b'archive-policy-fixture-only')
            if extra:
                # ZipInfo normally canonicalizes backslashes on Windows. Keep
                # raw wire names so this test reaches the untrusted ZIP boundary.
                entry=zipfile.ZipInfo('placeholder');entry.filename=extra
                archive.writestr(entry,b'outside')
        return path,hashlib.sha256(path.read_bytes()).hexdigest()
    def test_unknown_bytes_are_rejected_before_runtime_extraction(self):
        with tempfile.TemporaryDirectory() as folder:
            source,digest=self.fixture(folder);target=Path(folder)/'output'
            with self.assertRaises(ValueError):extract_distribution(source,target,'0'*64)
            self.assertFalse(target.exists())
    def test_member_cannot_escape_the_owned_distribution(self):
        for member in ('../outside','/absolute','server/../../../outside','C:/escape','server\\escape'):
            with self.subTest(member=member),tempfile.TemporaryDirectory() as folder:
                source,digest=self.fixture(folder,member);target=Path(folder)/'output'
                with self.assertRaises(ValueError):extract_distribution(source,target,digest)
                self.assertFalse(target.exists())
    def test_existing_distribution_is_not_overwritten(self):
        with tempfile.TemporaryDirectory() as folder:
            source,digest=self.fixture(folder);target=Path(folder)/'output';target.mkdir();(target/'sentinel').write_bytes(b'keep')
            with self.assertRaises(FileExistsError):extract_distribution(source,target,digest)
            self.assertEqual(b'keep',(target/'sentinel').read_bytes())
