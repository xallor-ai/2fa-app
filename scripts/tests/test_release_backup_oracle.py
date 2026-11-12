import base64
import hashlib
import json
import os
from pathlib import Path
import sys
import unittest
import uuid

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_backup_oracle import PASSWORD, SECRET, HEADER, decrypt_public_backup, verify_public_backup, verify_release_backup_proof


class BackupOracleTests(unittest.TestCase):
    def fixture(self, **changes):
        group=str(uuid.uuid4())
        token=dict(id=str(uuid.uuid4()), issuer='Release Backup', account='release-backup-user',alias='release-backup-alias',
                   secret=SECRET, algorithm='SHA512', digits=8, period=45, groupId=group, iconId='github')
        token.update(changes)
        return dict(version=1,entries=[token],groups=[dict(id=group,name='Backup')])

    def encrypt(self, value):
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
        plain=json.dumps(value).encode();salt=os.urandom(16);nonce=os.urandom(12)
        header=HEADER.pack(b'XALE',1,1,32768,salt,nonce,len(plain)+16)
        key=hashlib.scrypt(PASSWORD.encode(),salt=salt,n=32768,r=8,p=1,dklen=32,maxmem=128*1024*1024)
        return header+AESGCM(key).encrypt(nonce,plain,header+b'xallor:backup:v1')

    def test_public_nondefault_fields_and_password_control(self):
        self.assertTrue(verify_public_backup(self.encrypt(self.fixture()))['passed'])

    def test_header_cost_tag_truncation_and_password_are_rejected(self):
        data=self.encrypt(self.fixture())
        for value in [data[:-1],data[:-1]+bytes([data[-1]^1]),data[:6]+(2**30).to_bytes(4,'big')+data[10:]]:
            with self.assertRaises(ValueError): decrypt_public_backup(value)
        with self.assertRaises(ValueError): decrypt_public_backup(data,'not-the-password')

    def test_valid_encryption_with_lost_metadata_cannot_count_as_round_trip(self):
        for key,value in [('algorithm','SHA1'),('digits',6),('period',30),('alias',None),('iconId',None),('secret',base64.b32encode(b'wrong-secret').decode())]:
            with self.subTest(key=key):
                with self.assertRaises(ValueError): verify_public_backup(self.encrypt(self.fixture(**{key:value})))

    def test_deleted_snapshot_is_not_portable_data(self):
        value=self.fixture();value['deletions']=[{'public':'not allowed'}]
        with self.assertRaises(ValueError): verify_public_backup(self.encrypt(value))

    def proof(self):
        p=dict(proofVersion=1,scenario='release-backup',driverUid=10100,appUid=10101,firstPid='200',deletedPid='201',restoredPid='202',systemPinInputs=9)
        for k in ('passed','protectedExportSaved','independentSafRead','deletedColdVerified','undoExpiredNaturally','wrongPasswordRejected',
                  'cancelPreviewKeptEmpty','restoreCommittedAndOtpVerified','duplicateRestoreDisabled','coldRestoredOtpAndMetadata',
                  'restoredIconAndGroupVerified','restoredUriVerified','fixtureDocumentRemoved','appLock'):p[k]=True
        for k in ('appDebuggable','privateAppFilesRead','productionDebugHooksUsed'):p[k]=False
        return p

    def test_complete_ui_chain_and_private_boundary(self):
        self.assertTrue(verify_release_backup_proof(self.proof()))
        self.assertFalse(verify_release_backup_proof(dict(self.proof(),privateAppFilesRead=True)))

    def test_old_ui_only_wrong_uid_or_missing_cleanup_does_not_count(self):
        for k in ('independentSafRead','deletedColdVerified','undoExpiredNaturally','fixtureDocumentRemoved','coldRestoredOtpAndMetadata'):
            p=self.proof();p.pop(k);self.assertFalse(verify_release_backup_proof(p))
        self.assertFalse(verify_release_backup_proof(dict(self.proof(),appUid=10100)))
        self.assertFalse(verify_release_backup_proof(dict(self.proof(),restoredPid='201')))
