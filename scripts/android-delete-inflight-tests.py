"""Real journal in-flight deletion versus app lock, on an already owned dedicated emulator."""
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
from android_delete_boundary import verify_held,verify_result

ROOT=Path(__file__).resolve().parents[1]
PACKAGE='com.xallor.app.debug'
FLAGS=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0


def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--serial',required=True)
    p.add_argument('--reset-test-data',action='store_true',required=True)
    p.add_argument('--case',choices=('before-lock','after-lock'),required=True)
    p.add_argument('--output',type=Path,required=True);args=p.parse_args()
    assert re.fullmatch('emulator-[0-9]+',args.serial)
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=True);assert not any(out.iterdir())
    adb=shutil.which('adb');assert adb
    def run(*items,timeout=60,check=True):
        r=subprocess.run([adb,'-s',args.serial,*map(str,items)],capture_output=True,timeout=timeout,creationflags=FLAGS)
        if check and r.returncode:raise RuntimeError('ADB operation failed')
        return r
    def text(*items,**kw):return run(*items,**kw).stdout.decode('utf-8',errors='replace')
    def collect(name,optional=False):
        remote='files/test-evidence/'+name
        wire=run('shell','-T','run-as',PACKAGE,'base64',remote,check=not optional)
        if wire.returncode or not wire.stdout:
            if optional:return None
            raise ValueError('Required device evidence missing')
        data=base64.b64decode(b''.join(wire.stdout.split()),validate=True)
        digest=text('shell','-T','run-as',PACKAGE,'sha256sum',remote).split()[0]
        assert hashlib.sha256(data).hexdigest()==digest
        (out/name).write_bytes(data);(out/(name+'.sha256')).write_text(digest+'\n',encoding='ascii')
        return json.loads(data)
    def signal(name):
        remote='files/test-evidence/'+name
        # All names are fixed case/phase constants; no clipboard or external data enters the shell.
        assert re.fullmatch('[a-z-]+[.]txt',name)
        run('shell','-T','run-as',PACKAGE,'touch',remote)
        run('shell','-T','run-as',PACKAGE,'cat',remote)
    def health(name):
        events=text('logcat','-d','-b','events');(out/name).write_text(events,encoding='utf-8')
        assert not re.search(r'\bam_(anr|crash)\s*:',events),'Android crash/ANR invalidates acceptance'
    def stop(process,label,errors):
        if process is None:return
        for action in [None,'terminate','kill']:
            if process.poll() is not None:return
            try:
                if action:getattr(process,action)()
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:continue
            except Exception as e:errors.append(label+': '+type(e).__name__)
        if process.poll() is None:errors.append(label+' still running')
    worker=None;helper=None;held=None;streams=[];ready=None
    lease=TestCredentialLease(text,'123456');started=time.monotonic()
    result=dict(passed=False,case=args.case,tests=0,scope='Real UI deletion, actual journal file-lock or bounded Main ordering, real encrypted journal read, actual locking and new-process PIN reload. Controlled timing is not a naturally observed race or process kill during commit.')
    prefix='delete-'+args.case+'-'
    def launch(klass,name):
        stream=(out/(name+'.log')).open('w',encoding='utf-8');streams.append(stream)
        return subprocess.Popen([adb,'-s',args.serial,'shell','am','instrument','-w','-r','-e','deletionCase',args.case,'-e','class',
            'com.xallor.app.'+klass,PACKAGE+'.test/androidx.test.runner.AndroidJUnitRunner'],stdout=stream,stderr=subprocess.STDOUT,creationflags=FLAGS)
    def wait(name,timeout=180):
        end=time.monotonic()+timeout
        while time.monotonic()<end:
            report=collect(prefix+name+'.json',True)
            if report is not None:return report
            if worker.poll() is not None:raise RuntimeError('Instrumentation ended before required stage')
            time.sleep(.2)
        raise TimeoutError('Required deletion stage timed out')
    try:
        assert text('shell','getprop','ro.kernel.qemu').strip()=='1' and text('shell','id','-u').strip()=='2000'
        health('events-before.log');lease.acquire()
        apks=[ROOT/'app/build/outputs/apk/debug/app-debug.apk',ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
        result['apkSha256']={a.name:hashlib.sha256(a.read_bytes()).hexdigest() for a in apks}
        for apk in apks:assert 'Success' in text('install','-r',apk,timeout=120)
        assert 'Success' in text('shell','pm','clear',PACKAGE)
        worker=launch('DeleteInflightFlowTest','flow')
        ready=wait('ready');assert ready['case']==args.case and type(ready['pid']) is int and type(ready['uid']) is int
        assert re.fullmatch(r'/data/(?:user/0|data)/com[.]xallor[.]app[.]debug/no_backup',ready['home'])
        assert ready['evidence']==ready['home'].rsplit('/',1)[0]+'/files/test-evidence'
        if args.case=='before-lock':
            paths=[]
            for pkg in [PACKAGE,PACKAGE+'.test']:
                raw=text('shell','pm','path',pkg).strip();assert re.fullmatch(r'package:/[A-Za-z0-9/_.~+=-]+[.]apk',raw)
                paths.append(raw.removeprefix('package:'))
            stream=(out/'file-gate.log').open('w',encoding='utf-8');streams.append(stream)
            helper=subprocess.Popen([adb,'-s',args.serial,'shell','-T','run-as',PACKAGE,'env','CLASSPATH='+':'.join(paths),
                '/system/bin/app_process','/system/bin','com.xallor.app.DeletionFileGate',ready['home'],ready['evidence']],
                stdout=stream,stderr=subprocess.STDOUT,creationflags=FLAGS)
            held=wait('held',25);verify_held(ready,held);assert helper.poll() is None
            locked=wait('locked',40);assert locked['pid']==ready['pid'] and locked['generationAfter']>0
            assert helper.poll() is None
            signal('delete-before-lock-release.txt')
            assert helper.wait(timeout=15)==0
            assert run('shell','run-as',PACKAGE,'kill','-0',str(held['pid']),check=False).returncode!=0
        else:signal('delete-after-lock-start.txt')
        assert worker.wait(timeout=180)==0
        log=(out/'flow.log').read_text(encoding='utf-8');assert 'OK (1 test)' in log and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log
        report=collect(prefix+'result.json');verify_result(report,args.case);health('events-after-flow.log')
        assert report['pid']==ready['pid']
        text('shell','am','force-stop',PACKAGE)
        worker=launch('DeleteInflightResumeTest','resume')
        assert worker.wait(timeout=120)==0
        log=(out/'resume.log').read_text(encoding='utf-8');assert 'OK (1 test)' in log and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log
        resumed=collect(prefix+'resume.json');assert resumed['passed'] is True and resumed['case']==args.case and resumed['previousPid']==ready['pid'] and resumed['pid']!=ready['pid'] and resumed['systemPins']==1
        health('events-after-resume.log');result.update(passed=True,tests=2,differentProcessVerified=True)
    except BaseException as e:
        result['failure']=type(e).__name__+': '+str(e)
        for name in ['ready','held','locked','result','resume']:
            try:collect(prefix+name+'.json',True)
            except Exception:pass
        raise
    finally:
        errors=[]
        if helper is not None and helper.poll() is None:
            try:signal('delete-before-lock-release.txt')
            except Exception as e:errors.append('release: '+type(e).__name__)
        if lease.owned:
            try:text('shell','am','force-stop',PACKAGE)
            except Exception as e:errors.append('force-stop: '+type(e).__name__)
        stop(worker,'instrumentation',errors);stop(helper,'file gate',errors)
        if held is not None:
            try:
                if run('shell','run-as',PACKAGE,'kill','-0',str(held['pid']),check=False).returncode==0:errors.append('file gate device PID still live')
            except Exception as e:errors.append('file gate probe: '+type(e).__name__)
        try:lease.restore()
        except Exception as e:errors.append('PIN cleanup: '+type(e).__name__)
        result.update(testPinRemoved=lease.removed,lockScreenControlsRestored=lease.controls_restored,cleanupErrors=errors,seconds=round(time.monotonic()-started,2))
        if errors or not (lease.removed and lease.controls_restored):result['passed']=False
        for stream in streams:stream.close()
        (out/'summary.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8');print(json.dumps(result,indent=2))
    assert result['passed']


if __name__=='__main__':main()
