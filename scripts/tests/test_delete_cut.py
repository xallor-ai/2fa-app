import copy
import base64
import hashlib
from pathlib import Path
import sys
import unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_delete_cut import verify_witness,verify_cut,cut_command,publish_challenge


class DeletionCutProofTests(unittest.TestCase):
    challenge='11111111-1111-4111-8111-111111111111'
    obj1='objects/22222222-2222-4222-8222-222222222222.bin'
    obj2='objects/33333333-3333-4333-8333-333333333333.bin'
    obj3='objects/44444444-4444-4444-8444-444444444444.bin'
    def fixture(self,cut='before'):
        row=lambda h,bytes=100:dict(bytes=bytes,sha256=h*64)
        files={'state.bin':row('a'),'ready.bin':row('b'),'state.bin.lock':row('c',0),'ready.bin.lock':row('c',0),self.obj1:row('d'),self.obj2:row('e')}
        ready=dict(cut=cut,pid=123,uid=10130,baselineRevision=2,id=self.challenge,survivorId='55555555-5555-4555-8555-555555555555',keyEnvelopeSha='f'*64,files=files)
        current=copy.deepcopy(files);del current[self.obj2];current[self.obj3]=row('e')
        w=dict(ready,files=current,passed=True,proofVersion=1,challenge=self.challenge,heldActive=True,uiStillOld=True,heldSince=1000,holdDeadline=31000 if cut=='before' else 13000,observedAt=1100,newObjects=[self.obj3])
        if cut=='before':
            current['.state.bin-123.tmp']=row('a');w.update(temporary='.state.bin-123.tmp',monitorOnActualManifest=True,
                frames=['com.xallor.vault.EncryptedFileStore.replaceAtomically','com.xallor.sync.SyncJournalStore.updateLocal'])
        else:
            current['state.bin']=row('e');w.update(frames=['com.xallor.app.DeleteCommitCutTest.holdUiForDeletionCut'],revisionAtCommit=3,mainStarted=900,undoStarted=910,committedAt=990)
        return ready,w
    def test_realistic_staged_and_committed_witnesses(self):
        for cut in ['before','after']:
            r,w=self.fixture(cut);verify_witness(r,w,cut,self.challenge)
    def test_stale_challenge_pid_or_false_active_state_are_rejected(self):
        for change in [dict(challenge='stale'),dict(pid=124),dict(heldActive=False),dict(uiStillOld='true'),dict(observedAt=31000),dict(proofVersion=True)]:
            r,w=self.fixture();w.update(change)
            with self.subTest(change=change),self.assertRaises(ValueError):verify_witness(r,w,'before',self.challenge)
    def test_no_temp_or_already_replaced_index_cannot_pass_before(self):
        for target in ['.state.bin-123.tmp','state.bin']:
            r,w=self.fixture()
            if target.startswith('.'):del w['files'][target]
            else:w['files'][target]=dict(bytes=100,sha256='f'*64)
            with self.subTest(target=target),self.assertRaises(ValueError):verify_witness(r,w,'before',self.challenge)
    def test_wrong_stack_or_missing_new_blob_is_rejected(self):
        for change in [dict(frames=[]),dict(newObjects=[]),dict(monitorOnActualManifest=False)]:
            r,w=self.fixture();w.update(change)
            with self.subTest(change=change),self.assertRaises(ValueError):verify_witness(r,w,'before',self.challenge)
    def test_committed_case_requires_new_revision_main_hold_and_order(self):
        for change in [dict(revisionAtCommit=2),dict(frames=[]),dict(undoStarted=2000),dict(committedAt=1100)]:
            r,w=self.fixture('after');w.update(change)
            with self.subTest(change=change),self.assertRaises(ValueError):verify_witness(r,w,'after',self.challenge)
    def test_other_existing_ciphertext_must_not_change(self):
        r,w=self.fixture();w['files'][self.obj1]['sha256']='f'*64
        with self.assertRaises(ValueError):verify_witness(r,w,'before',self.challenge)
    def test_actual_cut_must_be_fresh_inside_hold_and_remove_same_pid(self):
        _,w=self.fixture()
        good=dict(passed=True,pid=123,gone=True,before=1150,after=1200);verify_cut(w,good)
        for c in [dict(gone=False),dict(pid=124),dict(before=5000,after=5100),dict(after=31000),dict(after=30999),dict(after=30990),dict(passed='true')]:
            with self.subTest(c=c),self.assertRaises(ValueError):verify_cut(w,dict(good,**c))
        # Exact review counterexample: /proc can print 13000 for a real 13009,
        # which is already outside a native deadline of 13005.
        nonaligned=dict(w,heldSince=1005,holdDeadline=13005,observedAt=12700)
        with self.assertRaises(ValueError):verify_cut(nonaligned,dict(good,before=12750,after=13000))
    def test_cut_script_rejects_noninteger_parameters_and_targets_fixed_package(self):
        for pid in [True,'123',0]:
            with self.subTest(pid=pid),self.assertRaises(ValueError):cut_command(pid,10000,2000)
        script=cut_command(123,10000,2000)
        self.assertIn('am force-stop com.xallor.app.debug',script);self.assertNotIn('__PID__',script)
    def test_challenge_is_published_only_after_complete_verified_upload(self):
        events=[];uploaded=None
        def run(*args,**kwargs):
            nonlocal uploaded
            if 'payload' in kwargs:uploaded=base64.b64decode(kwargs['payload']);events.append('upload')
            else:
                self.assertEqual(events,['upload','hash']);self.assertIn('mv',args);events.append('publish')
        def text(*args):
            self.assertEqual(uploaded,self.challenge.encode());events.append('hash')
            return hashlib.sha256(uploaded).hexdigest()+'  upload'
        publish_challenge(run,text,'files/test-evidence/delete-cut-before-challenge.txt',self.challenge)
        self.assertEqual(events,['upload','hash','publish'])
    def test_corrupt_challenge_upload_never_publishes_ready_file(self):
        published=[]
        def run(*args,**kwargs):
            if 'mv' in args:published.append(True)
        with self.assertRaises(ValueError):publish_challenge(run,lambda *args:'0'*64+' upload','files/test-evidence/delete-cut-after-challenge.txt',self.challenge)
        self.assertEqual(published,[])


if __name__=='__main__':unittest.main()
