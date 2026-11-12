"""Force-stop an actual staged/committed deletion, preserving all ciphertext before restart."""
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
import uuid
from android_credentials import TestCredentialLease
from android_delete_cut import cut_command,file_map,verify_witness,verify_cut,publish_challenge

ROOT=Path(__file__).resolve().parents[1];PACKAGE='com.xallor.app.debug'
FLAGS=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0


def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--serial',required=True)
    p.add_argument('--cut',choices=('before','after'),required=True);p.add_argument('--reset-test-data',action='store_true',required=True)
    p.add_argument('--output',type=Path,required=True);args=p.parse_args()
    assert re.fullmatch('emulator-[0-9]+',args.serial)
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=True);assert not any(out.iterdir())
    adb=shutil.which('adb');assert adb
    def run(*items,timeout=60,check=True,payload=None):
        r=subprocess.run([adb,'-s',args.serial,*map(str,items)],input=payload,capture_output=True,timeout=timeout,creationflags=FLAGS)
        if check and r.returncode:raise RuntimeError('ADB operation failed')
        return r
    def text(*items,**kw):return run(*items,**kw).stdout.decode('utf-8',errors='replace')
    def save(name,data):
        (out/(name+'.json')).write_text(json.dumps(data,indent=2)+'\n',encoding='utf-8');return data
    def collect(name,optional=False):
        path='files/test-evidence/'+name
        r=run('shell','-T','run-as',PACKAGE,'base64',path,check=not optional)
        if r.returncode or not r.stdout:
            if optional:return None
            raise ValueError('Required cut artifact missing')
        data=base64.b64decode(b''.join(r.stdout.split()),validate=True)
        assert len(data)<=262144
        digest=text('shell','-T','run-as',PACKAGE,'sha256sum',path).split()[0]
        assert re.fullmatch('[a-f0-9]{64}',digest) and hashlib.sha256(data).hexdigest()==digest
        (out/name).write_bytes(data);(out/(name+'.sha256')).write_text(digest+'\n',encoding='ascii')
        return json.loads(data)
    def health(name):
        events=text('logcat','-d','-b','events');(out/name).write_text(events,encoding='utf-8')
        assert not re.search(r'\bam_(anr|crash)\s*:',events),'Android crash/ANR invalidates acceptance'
    def stage_files():
        names=[]
        for directory in ['','objects/']:
            listing=text('shell','-T','run-as',PACKAGE,'ls','-1a','no_backup/vault-state/'+directory)
            for name in listing.splitlines():
                if name in ('.','..','objects'):continue
                relative=directory+name
                assert re.fullmatch(r'(?:state[.]bin(?:[.]lock)?|ready[.]bin(?:[.]lock)?|[.]state[.]bin-[A-Za-z0-9_.-]+[.]tmp|objects/[a-f0-9-]{36}[.]bin)',relative)
                names.append(relative)
        names=sorted(names);paths=['no_backup/vault-state/'+n for n in names]
        hashes=text('shell','-T','run-as',PACKAGE,'sha256sum',*paths).splitlines()
        sizes=text('shell','-T','run-as',PACKAGE,'stat','-c','%s',*paths).splitlines()
        assert len(hashes)==len(sizes)==len(paths)
        result={}
        for name,path,line,size in zip(names,paths,hashes,sizes):
            digest,actual=line.split(maxsplit=1);assert actual.strip()==path and re.fullmatch('[a-f0-9]{64}',digest) and size.isdigit()
            result[name]=dict(bytes=int(size),sha256=digest)
        return file_map(result)
    def stop(process,errors):
        if process is None:return
        for action in [None,'terminate','kill']:
            if process.poll() is not None:return
            try:
                if action:getattr(process,action)()
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:continue
            except Exception as e:errors.append(type(e).__name__)
        if process.poll() is None:errors.append('Owned instrumentation host still live')
    worker=None;streams=[];prefix='delete-cut-'+args.cut+'-'
    lease=TestCredentialLease(text,'123456');started=time.monotonic()
    summary=dict(passed=False,cut=args.cut,completedResumeTests=0,expectedInterruptedTests=0,
        scope='Actual production journal staging/atomic commit, controlled monitor/Main hold, fresh live stack witness, host force-stop, exact ciphertext inventory before Activity, real PIN and normal UI mutation/GC. No product fault switch, mock, power loss or physical-device claim.')
    def launch(klass,name):
        stream=(out/(name+'.log')).open('w',encoding='utf-8');streams.append(stream)
        return subprocess.Popen([adb,'-s',args.serial,'shell','am','instrument','-w','-r','-e','deletionCut',args.cut,'-e','class',
            'com.xallor.app.'+klass,PACKAGE+'.test/androidx.test.runner.AndroidJUnitRunner'],stdout=stream,stderr=subprocess.STDOUT,creationflags=FLAGS)
    def wait(stage,timeout=150):
        deadline=time.monotonic()+timeout
        while time.monotonic()<deadline:
            value=collect(prefix+stage+'.json',True)
            if value is not None:return value
            if worker.poll() is not None:raise RuntimeError('Cut instrumentation ended before required boundary')
            time.sleep(.1)
        raise TimeoutError('Cut boundary observation timeout')
    try:
        assert text('shell','getprop','ro.kernel.qemu').strip()=='1' and text('shell','id','-u').strip()=='2000'
        health('events-before.log');lease.acquire()
        apks=[ROOT/'app/build/outputs/apk/debug/app-debug.apk',ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
        summary['apkSha256']={a.name:hashlib.sha256(a.read_bytes()).hexdigest() for a in apks}
        for a in apks:assert 'Success' in text('install','-r',a,timeout=120)
        assert 'Success' in text('shell','pm','clear',PACKAGE)
        worker=launch('DeleteCommitCutTest','cut-instrumentation')
        ready=wait('ready');assert ready['cut']==args.cut
        challenge=str(uuid.uuid4());remote='files/test-evidence/'+prefix+'challenge.txt'
        publish_challenge(run,text,remote,challenge)
        witness=wait('witness',30);verify_witness(ready,witness,args.cut,challenge)
        assert worker.poll() is None
        script=cut_command(witness['pid'],witness['holdDeadline'],witness['observedAt'])
        (out/'cut-command.sh').write_text(script,encoding='utf-8')
        command=run('shell','-T','sh',payload=script.encode(),timeout=15,check=False)
        (out/'cut-command.stdout').write_bytes(command.stdout);(out/'cut-command.stderr').write_bytes(command.stderr)
        assert command.returncode==0,'Atomic host cut did not meet the live boundary'
        receipt=save('cut',json.loads(command.stdout));verify_cut(witness,receipt)
        assert worker.wait(timeout=20)==0
        log=(out/'cut-instrumentation.log').read_text(encoding='utf-8')
        assert 'OK (1 test)' not in log and ('Process crashed' in log or 'INSTRUMENTATION_FAILED' in log)
        summary['expectedInterruptedTests']=1
        frozen=save('files-after-kill',stage_files());assert frozen==witness['files']
        wrapper=text('shell','-T','run-as',PACKAGE,'sha256sum','no_backup/key-envelope.json').split()[0]
        assert wrapper==witness['keyEnvelopeSha'];health('events-after-cut.log')
        if args.cut=='after':
            # Expire only by real elapsed time, while no producer process exists.
            until=witness['undoStarted']+10100
            while True:
                elapsed=float(text('shell','cat','/proc/uptime').split()[0])*1000
                if elapsed>=until:break
                time.sleep(min(.5,(until-elapsed)/1000))
        worker=launch('DeleteCommitCutResumeTest','resume-instrumentation')
        assert worker.wait(timeout=150)==0
        log=(out/'resume-instrumentation.log').read_text(encoding='utf-8');assert 'OK (1 test)' in log and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log
        preflight=collect(prefix+'preflight.json');resumed=collect(prefix+'resume.json')
        assert preflight['passed'] is True and preflight['matchedBeforeActivity'] is True and preflight['previousPid']==witness['pid'] and preflight['pid']!=witness['pid']
        assert resumed['passed'] is True and resumed['cut']==args.cut and resumed['previousPid']==witness['pid'] and resumed['pid']==preflight['pid'] and resumed['systemPins']==1 and resumed['normalUiMutationCompleted'] is True and resumed['preActivityFilesMatched'] is True
        if args.cut=='before':assert resumed['stagedOrphansRemoved'] is True
        health('events-after-resume.log');summary.update(passed=True,completedResumeTests=1,exactFilesAfterKill=True,exactFilesBeforeActivity=True)
    except BaseException as e:
        summary['failure']=type(e).__name__+': '+str(e)
        for stage in ['ready','witness','preflight','resume']:
            try:collect(prefix+stage+'.json',True)
            except Exception:pass
        raise
    finally:
        errors=[]
        if lease.owned:
            try:text('shell','am','force-stop',PACKAGE)
            except Exception as e:errors.append('force-stop: '+type(e).__name__)
        stop(worker,errors)
        try:lease.restore()
        except Exception as e:errors.append('PIN cleanup: '+type(e).__name__)
        summary.update(testPinRemoved=lease.removed,lockScreenControlsRestored=lease.controls_restored,cleanupErrors=errors,
            instrumentationHostStopped=worker is None or worker.poll() is not None,seconds=round(time.monotonic()-started,2))
        if errors or not (lease.removed and lease.controls_restored) or not summary['instrumentationHostStopped']:summary['passed']=False
        for stream in streams:stream.close()
        (out/'summary.json').write_text(json.dumps(summary,indent=2)+'\n',encoding='utf-8');print(json.dumps(summary,indent=2))
    assert summary['passed']


if __name__=='__main__':main()
