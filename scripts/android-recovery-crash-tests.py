"""Interrupt real UI backup recovery immediately before or after atomic selection.

Only test-APK app_process code holds the production FileChannel lock. No product
fault-injection switch. Host survives the target's intentionally killed runner.
"""
import argparse
import base64
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
from android_adb import IsolatedAdb
from android_credentials import TestCredentialLease
from android_recovery_cut import *
from android_backend_fixture import BackendFixture
from android_test_resources import OwnedHostProcess
from android_cloud_reset import cloud_state,assert_same_vault
from android_cloud_cut import validate_auth,validate_selector_recovery,validate_quiet,validate_final

ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('recovery_device_harness',ROOT/'scripts/android-concurrent-tests.py')
harness=importlib.util.module_from_spec(spec);spec.loader.exec_module(harness)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--avd',required=True);p.add_argument('--cut',required=True,choices=('before','after'))
    p.add_argument('--selector-state',choices=('legacy','damaged','missing'),default='legacy')
    p.add_argument('--recovery-source',choices=('backup','cloud'),default='backup')
    p.add_argument('--cloud-sync',choices=('enabled','disabled'),default='enabled')
    p.add_argument('--cloud-method',choices=('password','email-recovery-key'),default='password')
    p.add_argument('--gpu',choices=('host','swiftshader'),default='host')
    p.add_argument('--reset-test-data',action='store_true',required=True);p.add_argument('--output',type=Path,required=True)
    args=p.parse_args();assert re.fullmatch(r'xallor_[a-zA-Z0-9_]+',args.avd)
    assert args.recovery_source=='cloud' or args.cloud_sync=='enabled','Cloud preference requires cloud source'
    assert args.recovery_source=='cloud' or args.cloud_method=='password','Email recovery requires cloud source'
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=True);assert not any(out.iterdir())
    sdk=Path(os.environ['ANDROID_HOME']);adb=shutil.which('adb')
    emulator=sdk/'emulator'/('emulator.exe' if os.name=='nt' else 'emulator');assert adb and emulator.is_file()
    apks=[ROOT/'app/build/outputs/apk/debug/app-debug.apk',ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
    hashes={path.name:hashlib.sha256(path.read_bytes()).hexdigest() for path in apks}
    device=None;lease=None;helper=None;ready=None;held=None;failure=None;business=False;cleanup=[];fixture_cleanup=False
    started=time.monotonic();isolated=IsolatedAdb(adb,out)
    backend=BackendFixture(ROOT,out,harness.stop_owned,harness.FLAGS) if args.recovery_source=='cloud' else None
    fixture=None
    def save(name,value):
        (out/(name+'.json')).write_text(json.dumps(value,indent=2)+'\n',encoding='utf-8');return value
    try:
        with isolated:
            try:
                if backend:fixture=backend.start()
                assert args.avd in harness.command(emulator,'-list-avds').stdout.decode().splitlines()
                device=harness.Device(adb,emulator,args.avd,5554,2048,out/'android');device.start(args.gpu)
                lease=TestCredentialLease(device.text,'123456');lease.acquire()
                for apk in apks:assert 'Success' in device.text('install','-r',apk,timeout=120)
                device.text('shell','am','force-stop',PACKAGE);assert 'Success' in device.text('shell','pm','clear',PACKAGE)
                if backend:
                    device.text('shell','run-as',PACKAGE,'mkdir','-p','files/test-evidence')
                    for port in {fixture['port'],fixture['heldHeadPort'],fixture['controlPort']}:
                        device.scoped.ensure_reverse(port,port);device.reverses.append(port)
                    device.push('files/account-http-input.json',json.dumps(fixture).encode())
                classpath=resolve_apk_classpath(device.run,save)
                phase='recovery-'+args.cut;device.phase=phase
                def launch(name,klass):
                    if device.worker is not None:assert device.worker.poll() is not None
                    stream=(device.output/(name+'-instrumentation.log')).open('w',encoding='utf-8');device.logs.append(stream)
                    device.worker=subprocess.Popen([adb,'-s',device.serial,'shell','am','instrument','-w','-r',
                        '-e','recoveryCut',args.cut,'-e','selectorState',args.selector_state,'-e','cloudSync',args.cloud_sync,
                        '-e','cloudMethod',args.cloud_method,'-e','class','com.xallor.app.'+klass,
                        f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner'],stdout=stream,stderr=subprocess.STDOUT,creationflags=harness.FLAGS)
                    return stream
                launch('cut','CloudRecoveryCutTest' if backend else 'KeyRecoveryFlowTest')
                ready=device.wait('ready',timeout=240 if backend else 180)
                validate_ready(ready,args.cut,args.selector_state,args.recovery_source)
                if backend:
                    seed_ui=json.loads(device.pull('files/test-evidence/cloud-save-visible.json',device.output/'seed-save-visible.json'))
                    assert seed_ui['displayed'] is True and seed_ui['pid']==ready['pid']
                    validate_auth(ready['cloud'],args.cloud_method)
                    assert ready['cloud']['syncEnabled']==(args.cloud_sync=='enabled')
                    cloud_scope=ready['cloud']['head']['scope']
                    cloud_initial=save('cloud-before-cut',cloud_state(backend.runtime/'device-test.db',cloud_scope))
                    assert cloud_initial['version']==ready['cloud']['head']['version']
                stream=(device.output/'file-gate.log').open('w',encoding='utf-8');device.logs.append(stream)
                helper=subprocess.Popen([adb,'-s',device.serial,'shell','-T','run-as',PACKAGE,'env','CLASSPATH='+classpath,
                    '/system/bin/app_process','/system/bin','com.xallor.app.RecoveryFileGate',ready['home'],ready['evidence'],phase],
                    stdout=stream,stderr=subprocess.STDOUT,creationflags=harness.FLAGS)
                held=device.wait('held',timeout=25);assert helper.poll() is None
                before=device.wait('before-activation',timeout=30);validate_before(ready,held,before)
                def read_selector(label):
                    # Exact bytes plus device checksum. Never normalize a selector
                    # to repair possible Windows adb line-ending translation.
                    listing=device.text('shell','-T','run-as',PACKAGE,'ls','-1','-a','no_backup')
                    exists='active-vault' in listing.splitlines()
                    save(label+'-presence',dict(parentListingSucceeded=True,exists=exists,parentListingSha256=hashlib.sha256(listing.encode()).hexdigest()))
                    if not exists:return None
                    data=device.scoped.read_private(PACKAGE,'no_backup/active-vault',timeout=30)
                    (device.output/(label+'.txt')).write_bytes(data)
                    return data
                if args.cut=='before' and args.selector_state!='missing':
                    shell=device.run('shell','run-as',PACKAGE,'cat','no_backup/active-vault').stdout
                    (device.output/'selector-shell-before.bin').write_bytes(shell)
                observed=read_selector('selector-before')
                assert observed==selector_bytes(ready,'selectorBefore')
                if args.cut=='before' and observed is not None:save('selector-transport',dict(shellEqualsDeviceBytes=shell==observed,
                    shellContainsCarriageReturn=b'\r' in shell,deviceContainsCarriageReturn=b'\r' in observed,
                    shellSha256=hashlib.sha256(shell).hexdigest(),deviceSha256=hashlib.sha256(observed).hexdigest()))
                frozen=after=None
                if args.cut=='after':
                    frozen=device.wait('main-frozen',timeout=5)
                    device.push(f'files/test-evidence/{phase}-release.txt',b'release')
                    after=device.wait('after-activation',timeout=8);validate_after(ready,frozen,after)
                # Verify the same app process is live and the native boundary cannot
                # have auto-timed-out before or during this actual force-stop.
                assert device.worker.poll() is None
                assert device.text('shell','pidof',PACKAGE).strip()==str(ready['pid'])
                def uptime():return float(device.text('shell','cat','/proc/uptime').split()[0])*1000
                before_stop=uptime()
                validate_deadline(args.cut,before,frozen,after,before_stop)
                stop_started=time.monotonic()
                device.text('shell','am','force-stop',PACKAGE,timeout=10)
                assert not device.text('shell','pidof',PACKAGE,check=False).strip()
                killed_at=uptime()
                # Preserve both observations even if the strict deadline rejects
                # the run. Do not infer an earlier kill from a later PID check.
                save('force-stop-observation',dict(beforeUptimeMillis=before_stop,afterUptimeMillis=killed_at,
                    hostElapsedMillis=round((time.monotonic()-stop_started)*1000,3),pidGone=True,
                    mainDeadlineMillis=frozen['mainBlockDeadlineMillis'] if frozen else None))
                validate_deadline(args.cut,before,frozen,after,killed_at)
                assert device.worker.wait(timeout=15)==0
                log=(device.output/'cut-instrumentation.log').read_text(encoding='utf-8')
                assert 'OK (1 test)' not in log and ('Process crashed' in log or 'INSTRUMENTATION_FAILED' in log)
                selected=read_selector('selector-after-kill')
                if args.cut=='before' and args.selector_state=='missing':assert selected is None
                elif args.cut=='before' and args.selector_state=='damaged':assert selected==DAMAGED_SELECTOR
                else:assert selected is not None and selector_id(selected.decode('ascii'))==('legacy' if args.cut=='before' else ready['candidateName'])
                save('cut',dict(passed=True,cut=args.cut,selectorState=args.selector_state,killedAtUptimeMillis=killed_at,
                    selectorAfterKillBase64=base64.b64encode(selected or b'').decode('ascii'),selectorAfterKillExists=selected is not None,
                    expectedInterruptedTests=1,oldPid=ready['pid'],wrapperAndVaultVerifiedBeforeSelection=True,
                    committedBeforeUiCallback=args.cut=='after'))
                device.push(f'files/test-evidence/{phase}-release.txt',b'release')
                helper_code=helper.wait(timeout=15)
                assert helper_code in (0,137,143), 'File-gate process ended unexpectedly'
                assert device.run('shell','run-as',PACKAGE,'kill','-0',str(held['pid']),check=False).returncode!=0
                save('file-gate-exit',dict(exitCode=helper_code,devicePidGone=True,uid=held['uid'],pid=held['pid']))
                if backend:
                    assert_same_vault(cloud_initial,save('cloud-before-restart',cloud_state(backend.runtime/'device-test.db',cloud_scope)))
                    audit_before=save('audit-before-restart',backend.audit())['lastRequestSequence']
                launch('resume','CloudRecoveryCutResumeTest' if backend else 'RecoveryCutResumeTest')
                if backend:
                    inspected=device.wait('inspected',timeout=120)
                    assert inspected['method']==args.cloud_method
                    validate_selector_recovery(inspected,args.selector_state)
                    assert inspected['recoverySource']=='cloud' and inspected['syncEnabled']==(args.cloud_sync=='enabled')
                    quiet=args.cloud_sync=='disabled' or args.cut=='before'
                    if quiet:
                        deadline=time.monotonic()+33
                        while time.monotonic()<deadline:
                            assert device.worker.poll() is None and device.process.poll() is None
                            time.sleep(min(.5,max(0,deadline-time.monotonic())))
                    validate_quiet(save('audit-before-ui-change',backend.audit()),audit_before,quiet)
                    assert_same_vault(cloud_initial,save('cloud-before-ui-change',cloud_state(backend.runtime/'device-test.db',cloud_scope)))
                    device.push('files/cloud-cut-continue.txt',b'continue')
                assert device.worker.wait(timeout=180 if backend else 120)==0
                log=(device.output/'resume-instrumentation.log').read_text(encoding='utf-8')
                assert 'OK (1 test)' in log and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log
                result_name=f'{phase}-cloud-resume.json' if backend else f'{phase}-resume.json'
                resume=json.loads(device.pull('files/test-evidence/'+result_name,device.output/'resume.json'))
                if not backend:
                    assert resume['screenshotCaptured']==(args.cut=='after')
                    if args.cut=='after':device.pull(f'files/test-evidence/{phase}-resume.png',device.output/'resume.png')
                assert resume['passed'] and resume['pid']!=ready['pid'] and resume['previousPid']==ready['pid']
                if backend:
                    assert resume['method']==args.cloud_method
                    validate_selector_recovery(resume,args.selector_state)
                    assert resume['recoverySource']=='cloud' and resume['restoredSyncEnabled']==(args.cloud_sync=='enabled')
                    assert resume['accountBundleRootSessionVerified'] and resume['completeBaselineVerified'] and resume['actualCiphertextPreservedBeforeActivity']
                    assert resume['oldCiphertextPreserved'] and resume['continuedSync']==(args.cut=='after')
                    if quiet:assert resume['quietWindowMillis']>=32000
                    validate_final(cloud_initial,save('cloud-final',cloud_state(backend.runtime/'device-test.db',cloud_scope)),args.cut)
                    save('audit-final',backend.audit())
                else:
                    assert resume['selectedCandidate']==(args.cut=='after') and resume['actualKeystoreAndDocumentVerified']
                    assert resume['oldCiphertextPreserved'] and resume['stagedCiphertextPreservedBeforeLaunch']
                    assert resume['systemPins']==(2 if args.cut=='after' else 1)
                    assert resume['selectorState']==args.selector_state and resume['readableLegacyVerified']==(args.selector_state!='legacy')
                    assert resume['readablePriorVerified']==(args.selector_state=='missing')
                assert all(hashlib.sha256(apk.read_bytes()).hexdigest()==hashes[apk.name] for apk in apks)
                device.health('business-final');business=True
                save('business',dict(passed=True,cut=args.cut,selectorState=args.selector_state,recoverySource=args.recovery_source,cloudSyncEnabled=args.cloud_sync=='enabled',originalApplicationLock=args.selector_state=='legacy',applicationLock=True,completedResumeTests=1,
                    expectedInterruptedTests=1,realDocumentsUi=not bool(backend),realBackend=bool(backend),realDeviceWrapper=True,realFileLock=True,
                    noProductKillHook=True,physicalDevicesVerified=False,wholeProductAccepted=False))
            finally:
                if device and device.owned and device.process.poll() is None:
                    try:device.text('shell','am','force-stop',PACKAGE)
                    except Exception as error:cleanup.append('force-stop '+type(error).__name__)
                    if helper is not None and helper.poll() is None:
                        try:
                            device.push(f'files/test-evidence/recovery-{args.cut}-release.txt',b'release')
                            helper.wait(timeout=15)
                        except Exception as error:cleanup.append('file-gate '+type(error).__name__)
                    if not business:
                        for name in ['key-recovery-failure.json','cloud-cut-failure.json',f'recovery-{args.cut}-fixture.json',f'recovery-{args.cut}-stack-observation.json']:
                            try:
                                remote='files/test-evidence/'+name
                                if device.run('shell','run-as',PACKAGE,'test','-f',remote,check=False,timeout=5).returncode==0:
                                    device.pull(remote,device.output/name,timeout=10)
                            except Exception as error:cleanup.append('diagnostic '+type(error).__name__)
                    # Target package context removes only the exact recorded public
                    # fixture. No directory-wide MediaStore cleanup is permitted.
                    try:
                        if backend:fixture_cleanup=True
                        else:
                            log=device.text('shell','am','instrument','-w','-r','-e','recoveryCut',args.cut,'-e','selectorState',args.selector_state,'-e','class',
                                'com.xallor.app.RecoveryCutCleanupTest',f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner',timeout=45)
                            (device.output/'fixture-cleanup.log').write_text(log,encoding='utf-8')
                            assert 'OK (1 test)' in log and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log
                            result=json.loads(device.pull(f'files/test-evidence/recovery-{args.cut}-cleanup.json',device.output/'fixture-cleanup.json'))
                            fixture_cleanup=result['passed'] and result['fixtureTracked'] and result['fixtureRemoved']
                    except Exception as error:cleanup.append('fixture '+type(error).__name__)
                if lease:
                    try:lease.restore()
                    except Exception as error:cleanup.append('PIN '+type(error).__name__)
                if device:
                    device.receipt['businessPassed']=business
                    try:device.close()
                    except BaseException as error:cleanup.append('device '+type(error).__name__)
                if helper is not None:OwnedHostProcess(helper,'file-gate adb').close(cleanup,timeout=15)
                if backend:backend.close(cleanup)
    except BaseException as error:failure=type(error).__name__+': '+str(error);raise
    finally:
        receipt=dict(passed=business and not failure and not cleanup and fixture_cleanup and device is not None and device.receipt.get('passed',False),
            failure=failure,cut=args.cut,selectorState=args.selector_state,recoverySource=args.recovery_source,
            cloudMethod=args.cloud_method if backend else None,cloudSyncEnabled=args.cloud_sync=='enabled',seconds=round(time.monotonic()-started,2),apkSha256=hashes,cleanupErrors=cleanup,
            fixtureCleanupApplicable=not bool(backend),fixtureRemoved=fixture_cleanup if not backend else None,testPinRemoved=lease.removed if lease else False,
            lockScreenControlsRestored=lease.controls_restored if lease else False,
            fileGateHostStopped=helper is None or helper.poll() is not None,
            adbServerStopped=isolated.process is None or isolated.process.poll() is not None,
            backendStopped=backend is None or backend.process is None or backend.process.poll() is not None,
            wholeProductAccepted=False,physicalDevicesVerified=False)
        receipt['passed']=receipt['passed'] and receipt['testPinRemoved'] and receipt['lockScreenControlsRestored'] and receipt['fileGateHostStopped'] and receipt['adbServerStopped'] and receipt['backendStopped']
        save('receipt',receipt);print(json.dumps(receipt,indent=2),flush=True)
    assert receipt['passed'],'Business, health, fixture/PIN and process cleanup must all pass'


if __name__=='__main__':main()
