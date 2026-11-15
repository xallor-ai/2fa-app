from pathlib import Path
import sys,json,unittest,copy
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_account_enrollment import seal_fixture_envelope,build_enrollment
from release_account_oracle import PasswordMaterial,verify_network_document,_expand,_context,_wire,_b64

ROOT=Path(__file__).resolve().parents[2]

class EnrollmentTest(unittest.TestCase):
    def test_seal_matches_published_snapshot_and_wraps_open_with_password(self):
        v=json.loads((ROOT/'core/account/src/test/resources/account-key-v1.json').read_text(encoding='utf-8'))
        scope=v['bundle']['scope'];root=bytes.fromhex(v['root'])
        key=_expand(root,_context(scope,'snapshot-key')+':7')
        data=seal_fixture_envelope(v['plaintext'].encode(),key,_context(scope,'snapshot')+':7:23',nonce=bytes(range(12)))
        self.assertEqual(v['snapshot'],_b64(data))
        enrolled=build_enrollment(scope,v['password'],root,bytes(range(32,64)),bytes(range(64,96)))
        self.assertEqual(root,PasswordMaterial(scope,enrolled.bundle['password'],v['password']).open_root(enrolled.bundle))
        self.assertNotIn(enrolled.authentication.hex(),repr(enrolled))
    def test_other_fixture_kind_is_explicit_and_cannot_accept_account_a(self):
        token=dict(id='11111111-1111-4111-8111-111111111111',issuer='Release Other',account='release-other-user',secret='GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA',algorithm='SHA1',digits=6,period=30)
        raw=json.dumps(dict(version=1,vault=dict(version=1,entries=[token],groups=[]),deletedGroups=[])).encode()
        self.assertTrue(verify_network_document(raw,fixture_kind='other')['credentialAndParametersVerified'])
        with self.assertRaises(ValueError):verify_network_document(raw)
        with self.assertRaises(ValueError):verify_network_document(raw,fixture_kind='unknown')
        token['secret']='GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ'
        with self.assertRaises(ValueError):verify_network_document(json.dumps(dict(version=1,vault=dict(version=1,entries=[token],groups=[]),deletedGroups=[])).encode(),fixture_kind='other')
