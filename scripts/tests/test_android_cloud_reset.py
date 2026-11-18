"""Observer/rejection guards only. These fixtures are not Android acceptance."""
import copy
from contextlib import closing
import hashlib
from pathlib import Path
import sqlite3
import sys
import tempfile
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_cloud_reset import cloud_state,assert_same_vault,assert_old_session_denied,run_cloud_reset
from unittest.mock import Mock,patch


class CloudResetObserverTest(unittest.TestCase):
    scope=dict(accountId='account',vaultId='vault')

    def test_offline_gate_releases_only_the_owned_application_route(self):
        with tempfile.TemporaryDirectory() as folder:
            a,b=Mock(),Mock();stop=RuntimeError('controlled stop after offline transition')
            b.signal.side_effect=stop
            seed={'journal':{'scope':self.scope,'baseline':{'revision':2}}}
            with patch('android_cloud_reset.cloud_state',return_value=dict(enabled=True,ciphertextPresent=True,version=seed['journal']['baseline'])):
                with self.assertRaises(RuntimeError) as failure:
                    run_cloud_reset(a,b,{'heldHeadPort':5000},Path(folder),Path(folder),seed)
            self.assertIs(stop,failure.exception)
            b.scoped.remove_reverse.assert_called_once_with(5000)
            b.text.assert_not_called()

    def fixture(self,p):
        with closing(sqlite3.connect(p)) as db:
            db.executescript('''CREATE TABLE accounts(id TEXT,vault_id TEXT);
                CREATE TABLE sync_vaults(account_id TEXT,generation TEXT,epoch INTEGER,revision INTEGER,enabled INTEGER,confirmation INTEGER,ciphertext TEXT);
                CREATE TABLE families(id TEXT,account_id TEXT);
                CREATE TABLE sync_families(family_id TEXT,generation TEXT);
                CREATE TABLE sync_authorizations(family_id TEXT,generation TEXT);
                INSERT INTO accounts VALUES ('account','vault');
                INSERT INTO sync_vaults VALUES ('account','generation',1,2,1,0,'public ciphertext fixture');
                INSERT INTO families VALUES ('family','account');
                INSERT INTO sync_families VALUES ('family','generation');
                INSERT INTO sync_authorizations VALUES ('family','generation');''')
            db.commit()

    def test_observer_does_not_create_missing_database_or_accept_foreign_scope(self):
        with tempfile.TemporaryDirectory() as folder:
            p=Path(folder)/'test.db'
            with self.assertRaises(sqlite3.OperationalError):cloud_state(p,self.scope)
            self.assertFalse(p.exists());self.fixture(p)
            with self.assertRaises(AssertionError):cloud_state(p,dict(accountId='account',vaultId='other'))

    def test_observer_records_consistent_metadata_and_digest_without_writing_or_exposing_ciphertext(self):
        with tempfile.TemporaryDirectory() as folder:
            p=Path(folder)/'test.db';self.fixture(p);original=p.read_bytes()
            result=cloud_state(p,self.scope)
            self.assertEqual(original,p.read_bytes());self.assertTrue(result['enabled'])
            self.assertEqual(2,result['version']['revision']);self.assertEqual(1,result['familyCount'])
            self.assertEqual({'generation':1},result['authorizedFamiliesByGeneration'])
            self.assertEqual(hashlib.sha256(b'public ciphertext fixture').hexdigest(),result['ciphertextSha256'])
            self.assertNotIn('public ciphertext fixture',str(result))

    def test_reauthentication_metadata_is_allowed_but_cloud_change_is_not(self):
        with tempfile.TemporaryDirectory() as folder:
            p=Path(folder)/'test.db';self.fixture(p);before=cloud_state(p,self.scope)
            after=dict(before,familyCount=2);assert_same_vault(before,after)
            for key,value in [('enabled',False),('ciphertextSha256','other'),('requiresConfirmation',True),('version',dict(generation='other',epoch=2,revision=0))]:
                changed=copy.deepcopy(after);changed[key]=value
                with self.assertRaises(AssertionError):assert_same_vault(before,changed)

    def test_only_actual_new_generation_bound_rejection_satisfies_denial(self):
        event=dict(sequence=2,method='POST',path='/v1/sync/authorize',status=403,error='sync_reauthentication_required')
        assert_old_session_denied(dict(events=[event]),1)
        for changed in [dict(status=401),dict(error='reauthentication_required'),dict(path='/v1/sync/snapshot'),dict(sequence=1),dict(sequence=4)]:
            row=dict(event,**changed)
            with self.assertRaises(AssertionError):assert_old_session_denied(dict(events=[row]),1)
