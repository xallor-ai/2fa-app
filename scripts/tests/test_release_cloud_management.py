from pathlib import Path
import sys,json,copy,unittest
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from release_cloud_management import verify_management_document,ManagementBridge,verify_clear_head,validate_management_proof,verify_offline_cloud,STAGES

GROUP='11111111-1111-4111-8111-111111111111'
FIRST='22222222-2222-4222-8222-222222222222'
EXTRA='33333333-3333-4333-8333-333333333333'
def document():
    base=dict(algorithm='SHA1',digits=6,period=30,groupId=GROUP)
    a=base|dict(id=FIRST,issuer='Release Network',account='release-network-user',secret='GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ')
    b=base|dict(id=EXTRA,issuer='Release Extra',account='release-extra-user',secret='GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA')
    return dict(version=1,vault=dict(version=1,entries=[a,b],groups=[dict(id=GROUP,name='Release')]),deletedGroups=[])

class ManagementTest(unittest.TestCase):
    def test_cold_proof_requires_both_token_group_checks(self):
        good={key:True for key in ('passed','groupAndTwoCredentialsUploaded','syncOffLocalEditVerified','cloudOnlyEditVerified','cloudOnlyDeleteVerified','realPasswordReauthenticationVerified','cloudClearWithLocalPreservation','reloginDidNotRecreateCloud','coldLocalGroupAndOtpPreserved','coldBothGroupsChecked')}
        good.update(caseId='a'*32,appDebuggable=False,productPrivateFilesRead=False,productionDebugHooksUsed=False,credentialsRecorded=False,appLock=False,
            checkedStages=list(STAGES),driverUid=10101,appUid=10102,firstPid='123',secondPid='124')
        validate_management_proof(good,'a'*32,'OK (1 test)',0,len(STAGES))
        with self.assertRaises(ValueError):validate_management_proof(good|dict(coldBothGroupsChecked=False),'a'*32,'OK (1 test)',0,len(STAGES))
    def test_same_cloud_does_not_excuse_upload_attempts_while_off(self):
        proof=dict(passed=True,ciphertextSha256='a'*64,version=dict(generation=GROUP,epoch=1,revision=3))
        verify_offline_cloud(proof,proof,4,4)
        for start,end in ((4,5),(4,3),(True,True)):
            with self.assertRaises(ValueError):verify_offline_cloud(proof,proof,start,end)
    def test_edit_preserves_identity_group_secret_and_delete_requires_correct_tombstone(self):
        value=document();reference=verify_management_document(json.dumps(value).encode(),'grouped')
        edited=copy.deepcopy(value);edited['vault']['entries'][0].update(issuer='Release Cloud',alias='cloud-only-alias')
        verify_management_document(json.dumps(edited).encode(),'edited',reference)
        for key,replacement in (('secret','A'*32),('groupId',None),('id',EXTRA),('digits',True)):
            bad=copy.deepcopy(edited);bad['vault']['entries'][0][key]=replacement
            with self.assertRaises(ValueError):verify_management_document(json.dumps(bad).encode(),'edited',reference)
        deleted=copy.deepcopy(edited);deleted['vault'].update(version=2,entries=[deleted['vault']['entries'][1]],deletions=[dict(tokenId=FIRST,operationId='44444444-4444-4444-8444-444444444444',deletedAtMillis=1)])
        verify_management_document(json.dumps(deleted).encode(),'deleted',reference)
        deleted['vault']['deletions'][0]['tokenId']=EXTRA
        with self.assertRaises(ValueError):verify_management_document(json.dumps(deleted).encode(),'deleted',reference)
    def test_clear_needs_changed_generation_incremented_epoch_null_and_disabled(self):
        scope=dict(accountId=FIRST,vaultId=EXTRA);before=dict(scope=scope,enabled=True,version=dict(generation=GROUP,epoch=2,revision=4))
        after=dict(scope=scope,enabled=False,requiresConfirmation=True,version=dict(generation='55555555-5555-4555-8555-555555555555',epoch=3,revision=0))
        verify_clear_head(before,after,None)
        for bad in (after|dict(enabled=True),after|dict(requiresConfirmation=False),after|dict(version=before['version'])):
            with self.assertRaises(ValueError):verify_clear_head(before,bad,None)
        with self.assertRaises(ValueError):verify_clear_head(before,after,'ciphertext')
    def test_stage_bridge_rejects_replay_skip_wrong_case_and_extra_fields(self):
        bridge=ManagementBridge('a'*32)
        first=dict(version=1,caseId='a'*32,sequence=1,stage='grouped')
        self.assertEqual('checked',bridge.accept(first)['event'])
        for change in ({},{'caseId':'b'*32},{'sequence':True},{'sequence':3,'stage':'edited'},{'extra':'secret'}):
            with self.assertRaises(ValueError):bridge.accept(first|change)
