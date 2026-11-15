from pathlib import Path
import json,sys,unittest,copy,base64
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_account_oracle import PasswordMaterial,open_snapshot,verify_network_document

ROOT=Path(__file__).resolve().parents[2]

class AccountOracleTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):cls.vector=json.loads((ROOT/'core/account/src/test/resources/account-key-v1.json').read_text(encoding='utf-8'))
    def test_published_independent_vector_auth_root_and_snapshot(self):
        v=self.vector;bundle=v['bundle'];material=PasswordMaterial(bundle['scope'],bundle['password'],v['password'])
        self.assertEqual(v['authentication'],material.authentication.hex())
        root=material.open_root(bundle);self.assertEqual(v['root'],root.hex())
        self.assertEqual(v['plaintext'].encode(),open_snapshot(root,bundle['scope'],v['epoch'],v['revision'],v['snapshot']))
        self.assertNotIn(v['authentication'],repr(material));self.assertNotIn(v['password'],repr(material))
    def test_wrong_password_tamper_and_revision_context_rejected(self):
        v=self.vector;bundle=v['bundle'];material=PasswordMaterial(bundle['scope'],bundle['password'],'wrong-public-vector-password')
        with self.assertRaises(ValueError):material.open_root(bundle)
        root=bytes.fromhex(v['root'])
        with self.assertRaises(ValueError):open_snapshot(root,bundle['scope'],v['epoch'],v['revision']+1,v['snapshot'])
        damaged=bytearray(base64.urlsafe_b64decode(v['snapshot']+'='*(-len(v['snapshot'])%4)));damaged[-1]^=1
        encoded=base64.urlsafe_b64encode(damaged).decode().rstrip('=')
        with self.assertRaises(ValueError):open_snapshot(root,bundle['scope'],v['epoch'],v['revision'],encoded)
        other=bundle['scope']|{'vaultId':'44444444-4444-4444-8444-444444444444'}
        with self.assertRaises(ValueError):open_snapshot(root,other,v['epoch'],v['revision'],v['snapshot'])
        altered=copy.deepcopy(bundle);altered['password']['profile']='other'
        with self.assertRaises(ValueError):PasswordMaterial(bundle['scope'],altered['password'],v['password'])
        with self.assertRaises(ValueError):open_snapshot(root,bundle['scope'],True,v['revision'],v['snapshot'])
    def test_known_public_network_document_cannot_accept_wrong_secret_or_parameters(self):
        token=dict(id='11111111-1111-4111-8111-111111111111',issuer='Release Network',account='release-network-user',secret='GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ',algorithm='SHA1',digits=6,period=30)
        value=dict(version=1,vault=dict(version=1,entries=[token]),deletedGroups=[])
        self.assertTrue(verify_network_document(json.dumps(value).encode())['credentialAndParametersVerified'])
        for key,replacement in [('secret','A'*32),('digits',True),('period',60),('account','other')]:
            changed=copy.deepcopy(value);changed['vault']['entries'][0][key]=replacement
            with self.subTest(field=key),self.assertRaises(ValueError):verify_network_document(json.dumps(changed).encode())
