"""Kill an Android process after real server commit and before upload acknowledgement.

Host Python survives the target instrumentation. Only public test fixtures and
the explicitly selected dedicated debug package are reset; no product kill hook.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
import urllib.request
from android_adb import IsolatedAdb
from android_cloud_reset import cloud_state,assert_same_vault
from android_sync_crash import receipt_state,validate_cut,validate_before_restart,validate_replay

ROOT=Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('concurrent_harness',ROOT/'scripts/android-concurrent-tests.py')
harness=importlib.util.module_from_spec(spec);spec.loader.exec_module(harness)
PACKAGE=harness.PACKAGE


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--avd',required=True);p.add_argument('--reset-test-data',required=True,action='store_true')
    p.add_argument('--gpu',choices=('host','swiftshader'),default='host')
    p.add_argument('--output',required=True,type=Path);args=p.parse_args()
    assert re.fullmatch('xallor_[a-zA-Z0-9_]+',args.avd)
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=True);assert not any(out.iterdir())
    runtime=out/'runtime-test';runtime.mkdir()
    sdk=Path(os.environ['ANDROID_HOME']);adb=shutil.which('adb')
    java=Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java')
    emulator=sdk/'emulator'/('emulator.exe' if os.name=='nt' else 'emulator')
    assert adb and java.is_file() and emulator.is_file()
    apks=[ROOT/'app/build/outputs/apk/debug/app-debug.apk',ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
    hashes={path.name:hashlib.sha256(path.read_bytes()).hexdigest() for path in apks}
    started=time.monotonic();backend=None;device=None;failure=None;business=False;cleanup=[];gate=None
    isolated=IsolatedAdb(adb,out)
    def save(name,value):
        (out/(name+'.json')).write_text(json.dumps(value,indent=2)+'\n',encoding='utf-8')
        return value
    try:
        with isolated,(out/'server.log').open('w',encoding='utf-8') as log:
            try:
                classpath=(ROOT/'server/build/device-harness-classpath.txt').read_text(encoding='utf-8')
                backend=subprocess.Popen([str(java),'-Xmx256m','-cp',classpath,'com.xallor.server.AndroidAccountHarnessKt',str(runtime)],
                    stdout=log,stderr=subprocess.STDOUT,creationflags=harness.FLAGS)
                deadline=time.monotonic()+90
                while time.monotonic()<deadline:
                    assert backend.poll() is None,'Backend exited during initialization'
                    if (runtime/'input.json').exists() and 'harness ready' in (out/'server.log').read_text(encoding='utf-8'):break
                    time.sleep(.25)
                else:raise TimeoutError('Backend initialization')
                fixture=json.loads((runtime/'input.json').read_text(encoding='utf-8'))
                def control(path,method='GET'):
                    req=urllib.request.Request(f'http://127.0.0.1:{fixture["controlPort"]}{path}',method=method,
                        headers={'Authorization':'Bearer '+fixture['controlToken']})
                    with urllib.request.urlopen(req,timeout=10) as response:return json.load(response)
                gate=lambda method:control('/head-gate?target=write' if method=='POST' else '/head-gate',method)
                available=harness.command(emulator,'-list-avds').stdout.decode().splitlines();assert args.avd in available
                device=harness.Device(adb,emulator,args.avd,5554,2048,out/'android');device.start(args.gpu)
                device.prepare(apks,dict(fixture,port=fixture['heldHeadPort']),'crash-seed')
                seed=device.wait('seed')
                assert device.worker.wait(timeout=45)==0
                assert 'OK (1 test)' in (device.output/'instrumentation.log').read_text(encoding='utf-8')
                device.pull('files/test-evidence/two-device-crash-seed.json',device.output/'seed-result.json')
                scope=seed['journal']['scope'];initial=save('cloud-initial',cloud_state(runtime/'device-test.db',scope))
                assert initial['version']==seed['journal']['baseline']
                def launch(phase):
                    assert device.worker.poll() is not None
                    stream=(device.output/(phase+'-instrumentation.log')).open('w',encoding='utf-8');device.logs.append(stream)
                    device.worker=subprocess.Popen([adb,'-s',device.serial,'shell','am','instrument','-w','-r',
                        '-e','phase',phase,'-e','class','com.xallor.app.TwoDeviceRecoveryTest',
                        f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner'],stdout=stream,stderr=subprocess.STDOUT,creationflags=harness.FLAGS)
                    device.phase=phase
                armed=save('gate-armed',gate('POST'));launch('crash-pending')
                pending=device.wait('pending');upload=device.wait('upload')
                deadline=time.monotonic()+6;prepared=gate('GET')
                while not prepared['prepared']:
                    assert time.monotonic()<deadline,'Upload did not reach the real response barrier'
                    assert device.worker.poll() is None;time.sleep(.1);prepared=gate('GET')
                save('gate-prepared',prepared)
                assert prepared['requestId']==armed['requestId']
                committed=save('cloud-before-kill',cloud_state(runtime/'device-test.db',scope))
                before_receipt=save('receipt-before-kill',receipt_state(runtime/'device-test.db',scope,upload['operationId']))
                validate_cut(pending,upload,prepared,committed,before_receipt)
                validate_before_restart(upload,save('audit-before-kill',control('/sync-audit')))
                # Last observation immediately before force-stop: the real response is
                # still held. A completed instrumentation is never an interrupted pass.
                assert device.worker.poll() is None
                last=save('gate-cut',gate('GET'));validate_cut(pending,upload,last,committed,before_receipt)
                assert device.text('shell','pidof',PACKAGE).strip()==str(upload['pid'])
                device.text('shell','am','force-stop',PACKAGE,timeout=10)
                assert not device.text('shell','pidof',PACKAGE,check=False).strip()
                assert device.worker.wait(timeout=20)==0
                interrupted=(device.output/'crash-pending-instrumentation.log').read_text(encoding='utf-8')
                assert 'OK (1 test)' not in interrupted
                assert 'Process crashed' in interrupted or 'INSTRUMENTATION_FAILED' in interrupted
                still_held=save('gate-after-kill',gate('GET'))
                assert still_held['prepared'] and not still_held['released'] and not still_held['completed']
                assert not still_held['timedOut'] and not still_held['downstreamWritten']
                validate_before_restart(upload,save('audit-after-kill',control('/sync-audit')))
                assert_same_vault(committed,save('cloud-after-kill',cloud_state(runtime/'device-test.db',scope)))
                gate('DELETE');deadline=time.monotonic()+10
                while True:
                    released=gate('GET')
                    if released['completed']:break
                    assert time.monotonic()<deadline;time.sleep(.1)
                save('gate-released',released)
                assert not released['timedOut'] and released['requestId']==prepared['requestId']
                # No target PID exists during this observation. All subsequent
                # target-origin traffic requires the newly launched process.
                assert not device.text('shell','pidof',PACKAGE,check=False).strip()
                before_restart=validate_before_restart(upload,save('audit-before-restart',control('/sync-audit')))
                launch('crash-resume');final=device.wait('final')
                assert device.worker.wait(timeout=45)==0
                result=(device.output/'crash-resume-instrumentation.log').read_text(encoding='utf-8')
                assert re.search(r'OK \(1 test\)',result) and 'FAILURES' not in result and 'INSTRUMENTATION_FAILED' not in result
                device.pull('files/test-evidence/two-device-crash-resume.json',device.output/'resume-result.json')
                device.pull('files/test-evidence/two-device-crash-resume.png',device.output/'resume.png')
                assert final['pid']!=pending['pid'] and final['keyEnvelopeSha256']==seed['keyEnvelopeSha256']==pending['keyEnvelopeSha256']
                assert final['fields']==pending['fields'] and final['rows']==pending['rows'] and len(final['rows'])==2
                assert final['journal']['caughtUp'] and not final['journal']['pending']
                final_cloud=save('cloud-final',cloud_state(runtime/'device-test.db',scope));assert_same_vault(committed,final_cloud)
                assert final['journal']['baseline']==final_cloud['version']
                assert save('receipt-final',receipt_state(runtime/'device-test.db',scope,upload['operationId']))==before_receipt
                replay=validate_replay(upload,save('audit-final',control('/sync-audit')),before_restart)
                assert all(hashlib.sha256(path.read_bytes()).hexdigest()==hashes[path.name] for path in apks)
                device.health('business-final');device.receipt['businessPassed']=True
                save('business',dict(passed=True,completedAndroidTests=2,expectedInterruptedAndroidTests=1,
                    killedAfterRealCommit=True,killedBeforeResponseRelease=True,originalOperationReplayed=True,
                    replayRequests=len(replay),singleRevisionAdvance=True,newAppPid=True,applicationLock=False,
                    recoveryAtomicSwitchVerified=False,physicalDevicesVerified=False,wholeProductAccepted=False))
                business=True
            finally:
                if gate:
                    try:gate('DELETE')
                    except Exception as error:cleanup.append('gate '+type(error).__name__)
                if device:
                    try:device.close()
                    except BaseException as error:cleanup.append('device '+type(error).__name__)
                if backend is not None and backend.poll() is None:
                    backend.terminate();harness.stop_owned(backend,'backend',cleanup,[])
                (runtime/'input.json').unlink(missing_ok=True)
    except BaseException as error:
        failure=type(error).__name__+': '+str(error);raise
    finally:
        receipt=dict(passed=business and not failure and not cleanup and device is not None and device.receipt.get('passed',False),
            failure=failure,seconds=round(time.monotonic()-started,2),apkSha256=hashes,cleanupErrors=cleanup,
            backendStopped=backend is None or backend.poll() is not None,
            adbServerStopped=isolated.process is None or isolated.process.poll() is not None,
            wholeProductAccepted=False,recoveryAtomicSwitchVerified=False)
        receipt['passed']=receipt['passed'] and receipt['backendStopped'] and receipt['adbServerStopped']
        save('receipt',receipt);print(json.dumps(receipt,indent=2),flush=True)
    assert receipt['passed'],'Business, health and cleanup must all pass'


if __name__=='__main__':main()
