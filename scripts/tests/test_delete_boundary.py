import sys
from pathlib import Path
import unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_delete_boundary import verify_held,verify_result


class DeletionBoundaryTests(unittest.TestCase):
    def before(self,**changes):
        r=dict(passed=True,phase='complete',proofVersion=1,case='before-lock',pid=12,uid=10130,systemPins=2,capturedJobs=1,
               generationBefore=0,generationAfter=2,baselineRevision=2,beforeCipher='a'*64,finalCipher='a'*64,
               blockedAt=10,lockedAt=20,gateExitedObservedAt=30,mutationJobsCompletedAt=40,postUnlockOutcome='original',
               stack=['com.xallor.sync.SyncJournalStore.updateLocal','com.xallor.vault.EncryptedFileStore.withFileLock','sun.nio.ch.FileChannelImpl.lock'])
        r.update(changes);return r
    def after(self,**changes):
        r=self.before(case='after-lock',mainStarted=5,undoStarted=6,committedObservedAt=8,readCommittedAt=9,
                      localRevisionAtCommit=3,committedCipher='b'*64,uiStillOldAtCommit=True,postUnlockOutcome='deleted',finalCipher='c'*64,mainFinishedAt=25)
        r.update(changes);return r
    def test_realistic_before_and_after_metadata_are_accepted(self):
        verify_result(self.before(),'before-lock');verify_result(self.after(),'after-lock')
    def test_missing_native_stack_or_changed_rejected_cipher_fails(self):
        for c in [dict(stack=[]),dict(stack=['com.xallor.sync.SyncJournalStore.updateLocal']),dict(finalCipher='b'*64),dict(gateExitedObservedAt=15)]:
            with self.subTest(c=c),self.assertRaises(ValueError):verify_result(self.before(**c),'before-lock')
    def test_old_ui_already_published_or_no_commit_cannot_pass(self):
        for c in [dict(uiStillOldAtCommit=False),dict(uiStillOldAtCommit='true'),dict(committedCipher='a'*64),dict(localRevisionAtCommit=2),dict(readCommittedAt=25),dict(mainFinishedAt=4006,mutationJobsCompletedAt=4010)]:
            with self.subTest(c=c),self.assertRaises(ValueError):verify_result(self.after(**c),'after-lock')
    def test_partial_wrong_case_and_false_types_are_rejected(self):
        for c in [dict(passed='true'),dict(proofVersion=True),dict(capturedJobs=0),dict(uid=0),dict(pid=0),dict(generationAfter=0)]:
            with self.subTest(c=c),self.assertRaises(ValueError):verify_result(self.before(**c),'before-lock')
        with self.assertRaises(ValueError):verify_result(self.after(),'before-lock')
    def test_gate_must_belong_to_same_uid_and_exact_journal_lock(self):
        ready=dict(pid=12,uid=10130);held=dict(pid=13,uid=10130,lockRelative='vault-state/state.bin.lock')
        verify_held(ready,held)
        for c in [dict(pid=12),dict(uid=2000),dict(lockRelative='active-vault.lock')]:
            with self.subTest(c=c),self.assertRaises(ValueError):verify_held(ready,dict(held,**c))


if __name__=='__main__':unittest.main()
