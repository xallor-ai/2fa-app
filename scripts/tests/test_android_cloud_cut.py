"""Engineering counterexamples; actual cloud recovery uses installed Android + CIO."""
import copy
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_backend_fixture import BackendFixture
from android_cloud_cut import validate_auth,validate_selector_recovery,validate_quiet,validate_final


class CloudCutWitnessTest(unittest.TestCase):
    def test_rejected_foreign_runtime_is_never_deleted_by_close(self):
        with tempfile.TemporaryDirectory() as folder:
            out=Path(folder);fixture=BackendFixture(out,out,Mock(),0)
            fixture.runtime.mkdir();path=fixture.runtime/'input.json';path.write_bytes(b'pre-existing input')
            with self.assertRaises(FileExistsError):fixture.ensure_runtime()
            errors=[];fixture.close(errors)
            self.assertTrue(path.exists(),'Rejected runtime input belongs to someone else')
            self.assertEqual(b'pre-existing input',path.read_bytes())
            self.assertEqual([],errors)

    def test_fixture_accepts_runner_created_empty_runtime_but_rejects_nonempty_runtime(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder); fixture=BackendFixture(root,root,Mock(),0)
            fixture.runtime.mkdir()
            fixture.ensure_runtime()
            (fixture.runtime/'input.json').write_text('public fixture')
            with self.assertRaises(FileExistsError): fixture.ensure_runtime()
    def test_selector_readability_proof_rejects_wrong_state_missing_fields_and_nonboolean_claims(self):
        for state in ('legacy','damaged','missing'):
            good=dict(selectorState=state,readableLegacyVerified=state!='legacy',readablePriorVerified=state=='missing')
            validate_selector_recovery(good,state)
            for key in good:
                bad=copy.deepcopy(good);del bad[key]
                with self.assertRaises((AssertionError,KeyError)):validate_selector_recovery(bad,state)
            for key in ('readableLegacyVerified','readablePriorVerified'):
                for value in (not good[key],int(good[key]),str(good[key])):
                    bad=copy.deepcopy(good);bad[key]=value
                    with self.assertRaises(AssertionError):validate_selector_recovery(bad,state)
            with self.assertRaises(AssertionError):validate_selector_recovery(good,'other')

    def test_method_and_identity_only_barriers_cannot_be_inferred_from_password_result(self):
        validate_auth({'method':'password'},'password')
        good=dict(method='email-recovery-key',identityOnlyRejected=True,wrongRecoveryKeyRejected=True)
        validate_auth(good,'email-recovery-key')
        for key in good:
            missing=copy.deepcopy(good);del missing[key]
            with self.assertRaises((KeyError,AssertionError)):validate_auth(missing,'email-recovery-key')
        for key in ('identityOnlyRejected','wrongRecoveryKeyRejected'):
            for value in (False,1,'true'):
                bad=copy.deepcopy(good);bad[key]=value
                with self.assertRaises(AssertionError):validate_auth(bad,'email-recovery-key')
        for record,method in [(good,'password'),({'method':'password'},'email-recovery-key'),(good,'other')]:
            with self.assertRaises(AssertionError):validate_auth(record,method)

    def audit(self,entries):return dict(events=[],requests=entries,lastRequestSequence=entries[-1]['sequence'] if entries else 0)
    def test_disabled_or_unselected_rejects_any_new_app_sync(self):
        validate_quiet(self.audit([dict(sequence=1,method='GET',path='/v1/sync/head')]),1,True)
        with self.assertRaises(AssertionError):validate_quiet(self.audit([dict(sequence=2,method='GET',path='/v1/sync/head')]),1,True)
        with self.assertRaises(AssertionError):validate_quiet(self.audit([dict(sequence=4,method='GET',path='/v1/sync/head')]),1,False)

    def test_enabled_quiet_window_allows_only_read_or_authorization_not_write_clear(self):
        for method,path in [('GET','/v1/sync/head'),('GET','/v1/sync/snapshot'),('POST','/v1/sync/authorize')]:
            validate_quiet(self.audit([dict(sequence=2,method=method,path=path)]),1,False)
        for method,path in [('PUT','/v1/sync/snapshot'),('POST','/v1/sync/clear'),('DELETE','/v1/sync/authorize')]:
            with self.assertRaises(AssertionError):validate_quiet(self.audit([dict(sequence=2,method=method,path=path)]),1,False)

    def test_cloud_changes_only_after_explicit_resumed_ui_upload(self):
        before=dict(scope={'accountId':'public'},version=dict(generation='public',epoch=1,revision=1),enabled=True,requiresConfirmation=False,ciphertextSha256='a')
        validate_final(before,copy.deepcopy(before),'before')
        after=copy.deepcopy(before);after['version']['revision']=2;after['ciphertextSha256']='b';validate_final(before,after,'after')
        for version,digest in [(1,'b'),(2,'a'),(3,'b')]:
            bad=copy.deepcopy(after);bad['version']['revision']=version;bad['ciphertextSha256']=digest
            with self.assertRaises(AssertionError):validate_final(before,bad,'after')
        with self.assertRaises(AssertionError):validate_final(before,after,'before')

    def test_terminate_error_does_not_skip_owned_escalation_or_credential_input_cleanup(self):
        with tempfile.TemporaryDirectory() as folder:
            out=Path(folder);stopped=Mock();fixture=BackendFixture(out,out,stopped,0)
            fixture.ensure_runtime();(fixture.runtime/'input.json').write_text('public test input')
            fixture.stream=io.StringIO();fixture.process=Mock();fixture.process.poll.return_value=None
            fixture.process.terminate.side_effect=OSError('fixture termination refusal')
            errors=[];fixture.close(errors)
            stopped.assert_called_once();self.assertTrue(errors);self.assertTrue(fixture.stream.closed)
            receipt=json.loads((out/'backend-receipt.json').read_text(encoding='utf-8'))
            self.assertFalse(receipt['passed']);self.assertIn('runtime database remains local evidence',receipt['scope'])
            self.assertFalse((fixture.runtime/'input.json').exists())

    def test_exited_backend_still_closes_owned_tree_and_fails_closed(self):
        with tempfile.TemporaryDirectory() as folder:
            out=Path(folder);fixture=BackendFixture(out,out,Mock(),0)
            fixture.ensure_runtime();(fixture.runtime/'input.json').write_text('public test input')
            fixture.stream=io.StringIO();fixture.process=Mock();fixture.process.poll.return_value=1
            fixture.tree=Mock();fixture.tree.close.return_value=dict(stopped=False,descendantObserved=False,remaining=['child'])
            errors=[];fixture.close(errors)
            fixture.tree.close.assert_called_once_with()
            receipt=json.loads((out/'backend-receipt.json').read_text(encoding='utf-8'))
            self.assertFalse(receipt['passed']);self.assertFalse(receipt['receipt']['stopped'])
            self.assertTrue(errors, 'A failed tree receipt must fail the calling runner too')
            self.assertFalse((fixture.runtime/'input.json').exists())

    def test_backend_terminate_error_still_closes_owned_tree(self):
        with tempfile.TemporaryDirectory() as folder:
            out=Path(folder);fixture=BackendFixture(out,out,Mock(),0)
            fixture.ensure_runtime();fixture.stream=io.StringIO();fixture.process=Mock();fixture.process.poll.return_value=None
            fixture.process.terminate.side_effect=OSError('termination refusal')
            fixture.tree=Mock();fixture.tree.close.return_value=dict(stopped=False,descendantObserved=False,remaining=['child'])
            errors=[];fixture.close(errors)
            fixture.tree.close.assert_called_once_with()
            self.assertTrue(errors)


if __name__=='__main__':unittest.main()
