"""A real Windows-style checkout must retain hash-bound text bytes."""
from pathlib import Path
import tempfile,subprocess,unittest,hashlib

ROOT=Path(__file__).resolve().parents[2]

class CheckoutBytesTest(unittest.TestCase):
    def test_autocrlf_checkout_does_not_change_reviewed_resource_or_license_bytes(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);repository=root/'repo';repository.mkdir();checkout=root/'checkout';checkout.mkdir()
            def git(*args):
                command=['git','-c','core.autocrlf=true','-c','commit.gpgsign=false','-c','core.hooksPath='+str(root/'empty-hooks'),'-c','user.name=Xallor fixture','-c','user.email=fixture@example.test',*args]
                return subprocess.run(command,cwd=repository,capture_output=True,check=True)
            git('init','--initial-branch=fixture')
            (repository/'.gitattributes').write_bytes((ROOT/'.gitattributes').read_bytes())
            fixtures={'app/src/main/res/drawable/brand_fixture.xml':b'<vector/>\n','third-party/brand-assets/sources/fixture.svg':b'<svg/>\n','third-party/brand-assets/sources/vendor_crlf.svg':b'<svg>vendor bytes</svg>\r\n','third-party/texts/fixture.txt':b'Reviewed license fixture\n','third-party/texts/vendor-crlf.txt':b'Reviewed original CRLF license\r\n'}
            for name,data in fixtures.items():
                path=repository/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(data)
            git('add','.');git('diff','--cached','--check');git('commit','-m','fixture')
            git('checkout-index','--all','--prefix='+checkout.as_posix()+'/')
            for name,data in fixtures.items():
                self.assertEqual(hashlib.sha256(data).hexdigest(),hashlib.sha256((checkout/name).read_bytes()).hexdigest(),name)
