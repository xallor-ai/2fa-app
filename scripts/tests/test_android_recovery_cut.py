"""Fail-closed host witness parsing; actual recovery is verified separately on Android."""
import copy
from pathlib import Path
import sys
import unittest
import subprocess
from unittest.mock import Mock,call

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from android_recovery_cut import *


class RecoveryCutWitnessTest(unittest.TestCase):
    def test_path_query_is_once_per_package_and_saves_nonzero_diagnostics_before_failure(self):
        good=subprocess.CompletedProcess([],0,b'package:/data/app/~~abc/test-123/base.apk\n',b'')
        run=Mock(return_value=good);save=Mock()
        self.assertEqual('/data/app/~~abc/test-123/base.apk:/data/app/~~abc/test-123/base.apk',resolve_apk_classpath(run,save))
        self.assertEqual([call('shell','pm','path',PACKAGE,check=False),call('shell','pm','path',PACKAGE+'.test',check=False)],run.call_args_list)
        run=Mock(return_value=subprocess.CompletedProcess([],1,b'',b'Package manager rejected path query'));save=Mock()
        with self.assertRaises(AssertionError):resolve_apk_classpath(run,save)
        self.assertEqual(1,run.call_count);self.assertEqual(1,save.call_count)
        name,data=save.call_args.args
        self.assertEqual('apk-path-app',name);self.assertEqual(1,data['exitCode']);self.assertIn('rejected',data['stderr'])

    def test_path_query_rejects_invalid_success_or_oversize_output_with_bounded_saved_data(self):
        for stdout,stderr in [(b'package:/tmp/untrusted.apk\n',b''),(b'package:/data/app/x/base.apk\n'*300,b''),(b'package:/data/app/x/base.apk\n',b'e'*4097)]:
            run=Mock(return_value=subprocess.CompletedProcess([],0,stdout,stderr));save=Mock()
            with self.assertRaises(AssertionError):resolve_apk_classpath(run,save)
            self.assertEqual(1,run.call_count);data=save.call_args.args[1]
            self.assertLessEqual(len(data['stdout']),4096);self.assertLessEqual(len(data['stderr']),4096)
            self.assertEqual(len(stdout),data['stdoutBytes']);self.assertEqual(len(stderr),data['stderrBytes'])

    def test_cloud_selector_repair_still_requires_poison_or_missing_established_generation_and_retained_record(self):
        for state in ('damaged','missing'):
            ready,held,before=self.fixture(state=state)
            ready['recoverySource']='cloud'
            ready['cloud']=dict(syncEnabled=False,head=dict(enabled=True,requiresConfirmation=False,
                scope=dict(accountId='11111111-1111-4111-8111-111111111111',vaultId='22222222-2222-4222-8222-222222222222'),
                version=dict(generation='33333333-3333-4333-8333-333333333333',epoch=1,revision=1)))
            validate_ready(ready,'before',state,'cloud');validate_before(ready,held,before)
            bad=copy.deepcopy(before);del bad['candidateFiles']['retained-selection.bin']
            with self.assertRaises(AssertionError):validate_before(ready,held,bad)
            bad=copy.deepcopy(ready);bad['oldWrapperRequiresAuthentication']=True
            with self.assertRaises(AssertionError):validate_ready(bad,'before',state,'cloud')
            bad=copy.deepcopy(ready);bad['cloud']['head']['enabled']=False
            with self.assertRaises(AssertionError):validate_ready(bad,'before',state,'cloud')

    def fixture(self,cut='before',state='legacy'):
        candidate='44444444-4444-4444-8444-444444444444'
        rows={'key-envelope.json':'a'*64,'vault-state/state.bin':'b'*64}
        ready=dict(phase='recovery-'+cut,stage='ready',recoverySource='backup',pid=100,uid=10123,
            home=f'/data/user/0/{PACKAGE}/no_backup',evidence=f'/data/user/0/{PACKAGE}/files/test-evidence',
            selectorBeforeBase64=base64.b64encode(DAMAGED_SELECTOR if state=='damaged' else (HEADER+'legacy\n').encode()).decode(),
            selectorBeforeExists=True,selectorState=state,oldWrapperRequiresAuthentication=state=='legacy',candidateName=candidate,tokenId=candidate,groupId=candidate,oldFiles=rows)
        if state=='missing':
            ready.update(selectorBeforeBase64='',selectorBeforeExists=False,generationsEstablished=True,
                priorGeneration=dict(directory='55555555-5555-4555-8555-555555555555',files=rows))
        held=dict(phase=ready['phase'],stage='held',pid=200,uid=ready['uid'])
        before=dict(phase=ready['phase'],stage='before-activation',pid=ready['pid'],uid=ready['uid'],
            selectorBase64=ready['selectorBeforeBase64'],selectorExists=ready['selectorBeforeExists'],selectorState=state,commitBlockedOnActualFileLock=True,systemPins=3,
            candidateFiles=dict(rows,**({'retained-selection.bin':'c'*64} if state!='legacy' else {})),
            stack=['com.xallor.sync.VaultReplacement.commit','com.xallor.sync.VaultLocations.'+('activateRepair' if state!='legacy' else 'activate'),'sun.nio.ch.FileChannelImpl.lock'],atUptimeMillis=1000)
        return ready,held,before

    def test_selector_rejects_truncated_or_noncanonical_paths(self):
        self.assertEqual('legacy',selector_id(HEADER+'legacy\n'))
        for text in ['legacy',HEADER+'legacy',HEADER+'../escape\n',HEADER+'legacy\nextra\n',HEADER+'A'*81+'\n']:
            with self.subTest(text=text),self.assertRaises((AssertionError,ValueError)):selector_id(text)

    def test_ready_rejects_foreign_package_path_or_untracked_ciphertext(self):
        ready,held,before=self.fixture();validate_ready(ready,'before')
        for key,value in [('home','/data/user/0/other/no_backup'),('candidateName','../escape'),('uid',2000),('oldFiles',{'key':'nohash'})]:
            bad=copy.deepcopy(ready);bad[key]=value
            with self.subTest(key=key),self.assertRaises((AssertionError,ValueError)):validate_ready(bad,'before')

    def test_same_process_lock_or_missing_production_commit_stack_is_not_boundary(self):
        ready,held,before=self.fixture();validate_before(ready,held,before)
        compiled=copy.deepcopy(before);compiled['stack'][1]='com.xallor.sync.VaultLocations.activate$sync'
        validate_before(ready,held,compiled)
        for frame in ['com.xallor.sync.VaultLocations.allocate$sync','com.xallor.sync.VaultLocations.activate$other']:
            wrong=copy.deepcopy(compiled);wrong['stack'][1]=frame
            with self.assertRaises(AssertionError):validate_before(ready,held,wrong)
        bad=copy.deepcopy(held);bad['pid']=ready['pid']
        with self.assertRaises(AssertionError):validate_before(ready,bad,before)
        for key,value in [('stack',['com.xallor.sync.VaultLocations.current']),('commitBlockedOnActualFileLock',False),('systemPins',2),('selectorBase64',base64.b64encode((HEADER+ready['candidateName']+'\n').encode()).decode())]:
            bad=copy.deepcopy(before);bad[key]=value
            with self.subTest(key=key),self.assertRaises(AssertionError):validate_before(ready,held,bad)

    def test_after_requires_committed_selector_with_still_frozen_original_main_thread(self):
        ready,held,before=self.fixture('after')
        frozen=dict(phase=ready['phase'],stage='main-frozen',pid=ready['pid'],uid=ready['uid'],mainBlocked=True,maximumBlockMillis=12000,
                    mainBlockStartedMillis=1000,mainBlockDeadlineMillis=13000,atUptimeMillis=1500)
        after=dict(phase=ready['phase'],stage='after-activation',pid=ready['pid'],uid=ready['uid'],mainBlocked=True,committed=True,recoveryStillBusy=True,
            selectorBase64=base64.b64encode((HEADER+ready['candidateName']+'\n').encode()).decode(),selectorExists=True,selectorState='legacy',atUptimeMillis=2000)
        validate_after(ready,frozen,after);validate_deadline('after',before,frozen,after,3000)
        for key,value in [('mainBlocked',False),('committed',False),('recoveryStillBusy',False),('selectorBase64',base64.b64encode((HEADER+'legacy\n').encode()).decode()),('pid',101)]:
            bad=copy.deepcopy(after);bad[key]=value
            with self.subTest(key=key),self.assertRaises(AssertionError):validate_after(ready,frozen,bad)
        with self.assertRaises(AssertionError):validate_deadline('after',before,frozen,after,10000)
        with self.assertRaises(AssertionError):validate_deadline('after',before,frozen,after,13500)
        with self.assertRaises(AssertionError):validate_deadline('before',before,None,None,21000)

    def test_delayed_frozen_marker_does_not_extend_actual_main_thread_deadline(self):
        _,_,before=self.fixture('after')
        frozen=dict(atUptimeMillis=5000,mainBlockStartedMillis=1000,mainBlockDeadlineMillis=13000)
        after=dict(atUptimeMillis=6000)
        # The old marker-relative 12s test would accept this after the real 12s ended.
        with self.assertRaises(AssertionError):validate_deadline('after',before,frozen,after,13500)
        with self.assertRaises(AssertionError):validate_deadline('after',before,frozen,after,12900)
        validate_deadline('after',before,frozen,after,12000)

    def test_damaged_state_requires_exact_poison_bytes_and_repair_entry_with_retained_record(self):
        ready,held,before=self.fixture(state='damaged');validate_ready(ready,'before','damaged');validate_before(ready,held,before)
        self.assertEqual(DAMAGED_SELECTOR,selector_bytes(ready,'selectorBefore'))
        for value in [b'corrupt-selector/../../outside',b'XALLOR-VAULT-ROOT-1\nlegacy\n',DAMAGED_SELECTOR+b'\r']:
            bad=copy.deepcopy(ready);bad['selectorBeforeBase64']=base64.b64encode(value).decode()
            with self.assertRaises(AssertionError):validate_ready(bad,'before','damaged')
        for frame in ['com.xallor.sync.VaultLocations.activate$sync','com.xallor.sync.VaultLocations.allocateRepair$sync']:
            bad=copy.deepcopy(before);bad['stack'][1]=frame
            with self.assertRaises(AssertionError):validate_before(ready,held,bad)
        bad=copy.deepcopy(before);del bad['candidateFiles']['retained-selection.bin']
        with self.assertRaises(AssertionError):validate_before(ready,held,bad)
        bad=copy.deepcopy(ready);bad['oldWrapperRequiresAuthentication']=True
        with self.assertRaises(AssertionError):validate_ready(bad,'before','damaged')

    def test_selector_base64_does_not_repair_or_drop_real_non_ascii_or_carriage_return_bytes(self):
        for value in [DAMAGED_SELECTOR,b'XALLOR-VAULT-ROOT-1\r\nlegacy\r\n']:
            row={'selectorBase64':base64.b64encode(value).decode(),'selectorExists':True}
            self.assertEqual(value,selector_bytes(row))
        for encoded in ['%%%','eA==\n']:
            with self.assertRaises((AssertionError,ValueError)):selector_bytes({'selectorBase64':encoded,'selectorExists':True})

    def test_missing_requires_established_prior_generation_and_does_not_accept_empty_existing_file(self):
        ready,held,before=self.fixture(state='missing')
        validate_ready(ready,'before','missing');validate_before(ready,held,before)
        self.assertIsNone(selector_bytes(ready,'selectorBefore'))
        for key,value in [('generationsEstablished',False),('selectorBeforeExists',True),('selectorBeforeBase64','eA=='),('oldWrapperRequiresAuthentication',True)]:
            bad=copy.deepcopy(ready);bad[key]=value
            with self.subTest(key=key),self.assertRaises(AssertionError):validate_ready(bad,'before','missing')
        bad=copy.deepcopy(ready);bad['priorGeneration']['directory']=ready['candidateName']
        with self.assertRaises(AssertionError):validate_ready(bad,'before','missing')
        self.assertEqual(b'',selector_bytes({'selectorBase64':'','selectorExists':True}))
        self.assertIsNone(selector_bytes({'selectorBase64':'','selectorExists':False}))
        with self.assertRaises(AssertionError):selector_bytes({'selectorBase64':'eA==','selectorExists':False})
        with self.assertRaises(AssertionError):selector_bytes({'selectorBase64':'','selectorExists':0})

    def test_app_process_classpath_rejects_shell_syntax_and_multiple_results(self):
        good='package:/data/app/~~abc_-=+/test-123/base.apk\n'
        self.assertEqual(good.strip()[8:],apk_path(good))
        for text in [good+good,'package:/data/app/a.apk;echo bad','package:/tmp/test.apk','package:/data/app/$(id)/base.apk']:
            with self.subTest(text=text),self.assertRaises(AssertionError):apk_path(text)


if __name__=='__main__':unittest.main()
