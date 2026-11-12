from pathlib import Path
import sys
import unittest
import copy
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_profile_lock import verify_profile_lock,remove_profile_fixture


class ProfileLockProofTests(unittest.TestCase):
    def proof(self):
        r=dict(passed=True,phase='complete',proofVersion=1,pid=123,uid=10130,systemPins=2,publicRequests=2,
               responseAt=100,applyBlockedAt=200,lockedAt=300,oldTaskCompletedObservedAt=400,
               stack=['com.xallor.profile.storage.ProfileStorage.apply','com.xallor.sync.SyncJournalStore.updateLocalIf','com.xallor.vault.EncryptedFileStore.withFileLock'])
        for f in ['headPrepared','clientSecuritySettingsPreserved','oldWriterClosed','oldTaskCancelledAtLock','oldTaskCompleted','cipherUnchangedAfterLateWork','freshBindingVerified','cloudSeparatedBindingsVerified','clientRestored','publicPoolReleasedOffMain']:r[f]=True
        r['publicResponses']=[dict(request=n,status=200,tls=True,network=True,login='octocat',kind='User',remoteId='583231') for n in [1,2]]
        return r
    def test_complete_profile_lock_and_live_positive_control_is_accepted(self):
        verify_profile_lock(self.proof())
    def test_missing_closed_writer_late_completion_or_fresh_control_is_rejected(self):
        for f in ['oldWriterClosed','oldTaskCompleted','cipherUnchangedAfterLateWork','freshBindingVerified','cloudSeparatedBindingsVerified','clientRestored']:
            r=self.proof();r[f]=False
            with self.subTest(flag=f),self.assertRaises(ValueError):verify_profile_lock(r)
    def test_no_live_tls_or_only_one_public_response_cannot_pass(self):
        for field,value in [('tls',False),('network',False),('status',429),('kind','Organization'),('remoteId','0')]:
            r=self.proof();r['publicResponses'][0][field]=value
            with self.subTest(field=field),self.assertRaises(ValueError):verify_profile_lock(r)
        r=self.proof();r['publicResponses'].pop()
        with self.assertRaises(ValueError):verify_profile_lock(r)
    def test_wrong_stack_and_reversed_lock_order_are_rejected(self):
        for change in [dict(stack=[]),dict(lockedAt=150),dict(oldTaskCompletedObservedAt=250),dict(publicRequests=1)]:
            r=self.proof();r.update(change)
            with self.subTest(change=change),self.assertRaises(ValueError):verify_profile_lock(r)
    def test_partial_or_truthy_reports_do_not_pass(self):
        for change in [dict(passed='true'),dict(proofVersion=True),dict(systemPins=True),dict(phase='first-public-scan')]:
            r=self.proof();r.update(change)
            with self.subTest(change=change),self.assertRaises(ValueError):verify_profile_lock(r)
    def test_cleanup_removes_only_owned_plaintext_files_and_verifies_absence(self):
        commands=[]
        remove_profile_fixture(lambda *args:commands.append(args),lambda *args:'.\n..\ntest-evidence\nother.json\n')
        self.assertEqual(commands,[('shell','-T','run-as','com.xallor.app.debug','rm','-f','files/account-http-input.json','files/account-http-input.json.upload')])
    def test_leftover_or_unreadable_fixture_is_not_reported_as_removed(self):
        for name in ['account-http-input.json','account-http-input.json.upload']:
            with self.subTest(name=name),self.assertRaises(ValueError):remove_profile_fixture(lambda *args:None,lambda *args:name+'\n')
        def denied(*args):raise RuntimeError('test transport failure')
        with self.assertRaises(RuntimeError):remove_profile_fixture(lambda *args:None,denied)


if __name__=='__main__':unittest.main()
