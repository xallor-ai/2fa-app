"""Negative witness checks, not a replacement for actual Android process death."""
import copy
import sys
from pathlib import Path
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_sync_crash import validate_cut,validate_before_restart,validate_replay


class SyncCrashWitnessTest(unittest.TestCase):
    def inputs(self):
        scope=dict(accountId='public-account',vaultId='public-vault')
        expected=dict(generation='public-generation',epoch=1,revision=2)
        head=dict(scope=scope,version=dict(expected,revision=3),enabled=True)
        upload=dict(pid=100,operationId='public-operation',requestSha256='a'*64,expected=expected)
        pending=dict(pid=100,journal=dict(scope=scope,pending=True,caughtUp=False,baseline=expected))
        gate=dict(target='write',prepared=True,released=False,completed=False,timedOut=False,downstreamWritten=False,
                  upstreamStatus=200,preparedAgeMillis=250,operationId=upload['operationId'],requestSha256=upload['requestSha256'],head=head)
        cloud=dict(scope=scope,version=head['version'],ciphertextPresent=True,enabled=True,requiresConfirmation=False)
        receipt=dict(operationId=upload['operationId'],head=head)
        return [pending,upload,gate,cloud,receipt]

    def test_cut_requires_exact_unacknowledged_real_commit_identity_and_deadline(self):
        good=self.inputs();validate_cut(*good)
        for index,key,value in [(0,'pid',200),(2,'operationId','other'),(2,'requestSha256','b'*64),
                                (2,'downstreamWritten',True),(2,'upstreamStatus',401),(2,'preparedAgeMillis',12000),
                                (2,'timedOut',True),(2,'released',True),(3,'ciphertextPresent',False)]:
            bad=copy.deepcopy(good);bad[index][key]=value
            with self.subTest(index=index,key=key):
                with self.assertRaises(AssertionError):validate_cut(*bad)
        bad=copy.deepcopy(good);bad[0]['journal']['pending']=False
        with self.assertRaises(AssertionError):validate_cut(*bad)
        bad=copy.deepcopy(good);bad[3]['version']['revision']=4
        with self.assertRaises(AssertionError):validate_cut(*bad)

    def test_replay_rejects_single_write_other_operation_changed_payload_and_rejection(self):
        upload=self.inputs()[1]
        event=dict(method='PUT',path='/v1/sync/snapshot',operationId=upload['operationId'],requestSha256=upload['requestSha256'],status=200)
        audit=dict(events=[dict(event,sequence=1),dict(event,sequence=3)],lastSequence=4)
        self.assertEqual(2,len(validate_replay(upload,audit,2)))
        for key,value in [('operationId','other'),('requestSha256','b'*64),('status',409)]:
            bad=copy.deepcopy(audit);bad['events'][1][key]=value
            with self.subTest(key=key):
                with self.assertRaises(AssertionError):validate_replay(upload,bad,2)
        with self.assertRaises(AssertionError):validate_replay(upload,dict(events=[event]),2)
        with self.assertRaises(AssertionError):validate_replay(upload,dict(events=[event]*3),2)

    def test_both_writes_before_kill_cannot_be_claimed_as_process_restart_replay(self):
        upload=self.inputs()[1]
        event=dict(method='PUT',path='/v1/sync/snapshot',operationId=upload['operationId'],requestSha256=upload['requestSha256'],status=200)
        before=dict(events=[dict(event,sequence=1)],lastSequence=2)
        self.assertEqual(2,validate_before_restart(upload,before))
        counterexample=dict(events=[dict(event,sequence=1),dict(event,sequence=2)],lastSequence=3)
        with self.assertRaises(AssertionError):validate_before_restart(upload,counterexample)
        with self.assertRaises(AssertionError):validate_replay(upload,counterexample,3)


if __name__=='__main__':unittest.main()
