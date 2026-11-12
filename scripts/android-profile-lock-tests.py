"""Explicit live public GitHub response versus real PIN lock, encrypted storage and backend."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
from android_credentials import TestCredentialLease
from android_backend_fixture import BackendFixture
from android_profile_lock import verify_profile_lock,remove_profile_fixture

ROOT=Path(__file__).resolve().parents[1];PACKAGE='com.xallor.app.debug'
FLAGS=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0


def stop_owned(process,label,errors,escalations,timeout=10):
    if process is None:return
    for action in [None,'terminate','kill']:
        if process.poll() is not None:return
        try:
            if action:escalations.append(label+': '+action);getattr(process,action)()
            process.wait(timeout=timeout)
        except subprocess.TimeoutExpired:continue
        except Exception as e:errors.append(label+': '+type(e).__name__)
    if process.poll() is None:errors.append(label+' still running')


def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--serial',required=True)
    p.add_argument('--allow-public-github',action='store_true',required=True);p.add_argument('--reset-test-data',action='store_true',required=True)
    p.add_argument('--output',type=Path,required=True);args=p.parse_args();assert re.fullmatch('emulator-[0-9]+',args.serial)
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=True);assert not any(out.iterdir())
    adb=shutil.which('adb');assert adb
    def run(*items,timeout=60,check=True,payload=None):
        r=subprocess.run([adb,'-s',args.serial,*map(str,items)],input=payload,capture_output=True,timeout=timeout,creationflags=FLAGS)
        if check and r.returncode:raise RuntimeError('ADB operation failed')
        return r
    def text(*items,**kw):return run(*items,**kw).stdout.decode('utf-8',errors='replace')
    def push(remote,data):
        assert re.fullmatch(r'files/[a-zA-Z0-9/_.-]+',remote) and '..' not in remote.split('/')
        tmp=remote+'.upload'
        run('shell','-T',f"run-as {PACKAGE} sh -c 'base64 -d > {tmp}'",payload=base64.b64encode(data))
        assert text('shell','-T','run-as',PACKAGE,'sha256sum',tmp).split()[0]==hashlib.sha256(data).hexdigest()
        run('shell','-T','run-as',PACKAGE,'mv',tmp,remote)
    def collect(name,optional=False):
        remote='files/test-evidence/'+name
        wire=run('shell','-T','run-as',PACKAGE,'base64',remote,check=not optional)
        if wire.returncode or not wire.stdout:
            if optional:return None
            raise ValueError('Required profile proof missing')
        data=base64.b64decode(b''.join(wire.stdout.split()),validate=True)
        digest=text('shell','-T','run-as',PACKAGE,'sha256sum',remote).split()[0]
        assert re.fullmatch('[a-f0-9]{64}',digest) and hashlib.sha256(data).hexdigest()==digest
        (out/name).write_bytes(data);(out/(name+'.sha256')).write_text(digest+'\n',encoding='ascii')
        return json.loads(data)
    def release():run('shell','-T','run-as',PACKAGE,'touch','files/test-evidence/profile-gate-release.txt')
    def health(name):
        events=text('logcat','-d','-b','events');(out/name).write_text(events,encoding='utf-8')
        assert not re.search(r'\bam_(anr|crash)\s*:',events),'Android ANR/crash invalidates acceptance'
    lease=TestCredentialLease(text,'123456');backend=BackendFixture(ROOT,out,stop_owned,FLAGS)
    helper=None;helper_ready=None;stream=None;reverses=[];started=time.monotonic();input_attempted=False
    result=dict(passed=False,completedTests=0,scope='Actual public GitHub HTTPS body/production parse and writer versus real Home/PIN lock, normal fresh scan/control, real CIO/SQLite encrypted sync and cold process. Test-only observer copies the real client security configuration; no fabricated response, arbitrary endpoint, clock/key/store replacement or physical-camera/rename claim.')
    try:
        assert text('shell','getprop','ro.kernel.qemu').strip()=='1' and text('shell','id','-u').strip()=='2000'
        health('events-before.log');fixture=backend.start();lease.acquire()
        apks=[ROOT/'app/build/outputs/apk/debug/app-debug.apk',ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
        result['apkSha256']={a.name:hashlib.sha256(a.read_bytes()).hexdigest() for a in apks}
        for a in apks:assert 'Success' in text('install','-r',a,timeout=120)
        assert 'Success' in text('shell','pm','clear',PACKAGE)
        for port in {fixture['port'],fixture['heldHeadPort'],fixture['controlPort']}:
            assert isinstance(port,int) and 0<port<65536 and f'tcp:{port}' not in text('reverse','--list')
            run('reverse',f'tcp:{port}',f'tcp:{port}');reverses.append(port)
        run('shell','run-as',PACKAGE,'mkdir','-p','files/test-evidence')
        input_attempted=True;push('files/account-http-input.json',json.dumps(fixture).encode())
        paths=[]
        for pkg in [PACKAGE,PACKAGE+'.test']:
            raw=text('shell','pm','path',pkg).strip();assert re.fullmatch(r'package:/[A-Za-z0-9/_.~+=-]+[.]apk',raw);paths.append(raw.removeprefix('package:'))
        stream=(out/'file-gate.log').open('w',encoding='utf-8')
        helper=subprocess.Popen([adb,'-s',args.serial,'shell','-T','run-as',PACKAGE,'env','CLASSPATH='+':'.join(paths),
            '/system/bin/app_process','/system/bin','com.xallor.app.ProfileQueryFileGate',f'/data/user/0/{PACKAGE}/no_backup',f'/data/user/0/{PACKAGE}/files/test-evidence'],
            stdout=stream,stderr=subprocess.STDOUT,creationflags=FLAGS)
        deadline=time.monotonic()+25
        while helper_ready is None:
            assert time.monotonic()<deadline and helper.poll() is None,'Standby profile file gate missing'
            helper_ready=collect('profile-gate-ready.json',True)
            if helper_ready is None:time.sleep(.1)
        log=text('shell','am','instrument','-w','-r','-e','class','com.xallor.app.ProfileLockFlowTest','-e','allowPublicGitHub','true',PACKAGE+'.test/androidx.test.runner.AndroidJUnitRunner',timeout=480)
        (out/'instrumentation.log').write_text(log,encoding='utf-8')
        profile=collect('profile-lock.json',True)
        assert 'OK (1 test)' in log and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log,'Profile lock flow did not pass'
        verify_profile_lock(profile);health('events-after-flow.log')
        assert helper.wait(timeout=15)==0
        assert helper_ready['uid']==profile['uid'] and helper_ready['pid']!=profile['pid']
        assert run('shell','run-as',PACKAGE,'kill','-0',str(helper_ready['pid']),check=False).returncode!=0
        collect('profile-gate-held.json');collect('profile-gate-exited.json')
        run('shell','am','force-stop',PACKAGE)
        resumed=text('shell','am','instrument','-w','-r','-e','class','com.xallor.app.ProfileLockResumeTest',PACKAGE+'.test/androidx.test.runner.AndroidJUnitRunner',timeout=180)
        (out/'resume.log').write_text(resumed,encoding='utf-8')
        assert 'OK (1 test)' in resumed and 'FAILURES' not in resumed and 'INSTRUMENTATION_FAILED' not in resumed
        r=collect('profile-lock-resume.json');assert r['passed'] is True and r['previousPid']==profile['pid'] and r['pid']!=profile['pid'] and r['systemPins']==1
        health('events-after-resume.log');result.update(passed=True,completedTests=2,livePublicGitHubVerified=True,coldProcessMetadataVerified=True)
    except BaseException as e:
        result['failure']=type(e).__name__+': '+str(e)
        for name in ['profile-lock.json','profile-lock-resume.json','profile-gate-held.json']:
            try:collect(name,True)
            except Exception:pass
        raise
    finally:
        errors=[];escalations=[]
        if helper is not None and helper.poll() is None:
            try:release()
            except Exception as e:errors.append('gate release: '+type(e).__name__)
        if lease.owned:
            try:run('shell','am','force-stop',PACKAGE)
            except Exception as e:errors.append('force-stop: '+type(e).__name__)
        input_removed=not input_attempted
        if input_attempted:
            try:remove_profile_fixture(run,text);input_removed=True
            except Exception as e:errors.append('fixture input cleanup: '+type(e).__name__)
        stop_owned(helper,'file gate',errors,escalations)
        if helper_ready is not None:
            try:
                if run('shell','run-as',PACKAGE,'kill','-0',str(helper_ready['pid']),check=False).returncode==0:errors.append('file gate device PID still live')
            except Exception as e:errors.append('file gate probe: '+type(e).__name__)
        for port in reverses:
            try:run('reverse','--remove',f'tcp:{port}')
            except Exception as e:errors.append('reverse: '+type(e).__name__)
        try:lease.restore()
        except Exception as e:errors.append('PIN: '+type(e).__name__)
        backend.close(errors)
        if stream:stream.close()
        reverse_removed=False
        try:
            remaining=text('reverse','--list')
            reverse_removed=all(f'tcp:{port}' not in remaining for port in reverses)
        except Exception as e:errors.append('reverse probe: '+type(e).__name__)
        result.update(testPinRemoved=lease.removed,lockScreenControlsRestored=lease.controls_restored,reverseRemoved=reverse_removed,
            fixtureInputCleanupApplicable=input_attempted,fixtureInputRemoved=input_removed,
            backendStopped=backend.process is None or backend.process.poll() is not None,fileGateStopped=helper is None or helper.poll() is not None,
            cleanupErrors=errors,cleanupEscalations=escalations,seconds=round(time.monotonic()-started,2))
        if errors or not (lease.removed and lease.controls_restored and input_removed and result['backendStopped'] and result['fileGateStopped'] and result['reverseRemoved']):result['passed']=False
        (out/'summary.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8');print(json.dumps(result,indent=2))
    assert result['passed']


if __name__=='__main__':main()
