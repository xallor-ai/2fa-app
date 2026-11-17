"""Two live independent Android apps -> one real backend; no peer HTTP mutations.

Only dedicated xallor_ AVDs and explicit debug-data reset are accepted. Test
barriers pause the actual A response or disconnect B's actual ADB transport;
all edits, conflict choices and deletion go through installed Compose screens.
"""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import time
import urllib.request
from android_adb import IsolatedAdb
from android_boot import wait_for_boot
from android_test_resources import Device as ScopedDevice, OwnedEmulator

ROOT=Path(__file__).resolve().parents[1]
PACKAGE='com.xallor.app.debug'
FLAGS=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0


def command(*items,timeout=60,check=True,input=None):
    r=subprocess.run(list(map(str,items)),input=input,capture_output=True,timeout=timeout,creationflags=FLAGS)
    if check and r.returncode:
        raise RuntimeError(f'Command {str(items[0])} {items[1:3]} failed ({r.returncode})')
    return r


def stop_owned(process,label,errors,escalations,timeout=15):
    """Only operate on a Popen handle created by this harness; always bounded."""
    if process is None:return
    for action in (None,'terminate','kill'):
        if process.poll() is not None:return
        try:
            if action:
                escalations.append(label+': '+action);getattr(process,action)()
            process.wait(timeout=timeout)
            if process.poll() is not None:return
        except subprocess.TimeoutExpired:continue
        except Exception as e:errors.append(label+': '+type(e).__name__)
    if process.poll() is None:errors.append(label+': still running after kill/wait')


def validate_prepared_gate(status,scope,version):
    assert status['prepared'] and not status['timedOut'] and status['upstreamStatus']==200
    assert status['requestId'] and 0<=status['preparedAgeMillis']<12000
    assert status['head']['scope']==scope and status['head']['version']==version


def validate_released_gate(status,prepared):
    assert status['requestId']==prepared['requestId'] and status['head']==prepared['head']
    assert status['upstreamStatus']==200 and status['completed'] and status['released']
    assert not status['timedOut'] and status['downstreamWritten'] and 0<=status['heldMillis']<12000


class Device:
    def __init__(self,adb,emulator,name,port,memory,output):
        self.adb,self.emulator,self.name,self.port,self.memory=adb,emulator,name,port,memory
        self.serial=f'emulator-{port}';self.output=output;output.mkdir()
        self.process=None;self.worker=None;self.logs=[];self.owned=False;self.reverses=[]
        self.emulator_owner=None
        self.scoped=ScopedDevice(adb,self.serial)
        self.receipt=dict(passed=False,avd=name,serial=self.serial,requestedMemoryMiB=memory,cores=4)

    def run(self,*args,**kw):return command(self.adb,'-s',self.serial,*args,**kw)
    def text(self,*args,**kw):return self.run(*args,**kw).stdout.decode('utf-8',errors='replace')

    def start(self,gpu):
        with socket.socket() as s:s.bind(('127.0.0.1',self.port))
        log=(self.output/'emulator.log').open('w',encoding='utf-8');self.logs.append(log)
        command=[str(self.emulator),'-avd',self.name,'-port',str(self.port),
            '-no-window','-no-audio','-no-boot-anim','-no-snapshot','-gpu',gpu,
            '-memory',str(self.memory),'-cores','4','-skin','540x1200']
        self.emulator_owner=OwnedEmulator()
        self.emulator_owner.start(command,log,FLAGS)
        self.process=self.emulator_owner.process
        with (self.output/'boot.log').open('w',encoding='utf-8') as boot:
            wait_for_boot(self.process,lambda timeout:self.text('shell','getprop','sys.boot_completed',timeout=timeout,check=False),
                          note=lambda x:(boot.write(x+'\n'),boot.flush()))
        assert self.process.poll() is None
        assert self.name in self.text('emu','avd','name').splitlines()
        self.owned=True
        assert self.text('shell','getprop','ro.kernel.qemu').strip()=='1'
        assert self.text('shell','id','-u').strip()=='2000'
        self.health('startup')
        self.text('shell','wm','density','210')
        self.receipt.update(api=self.text('shell','getprop','ro.build.version.sdk').strip(),
            androidId=self.text('shell','settings','get','secure','android_id').strip(),
            bootId=self.text('shell','cat','/proc/sys/kernel/random/boot_id').strip(),
            guestMemTotalKiB=int(re.search(r'^MemTotal:\s+(\d+)',self.text('shell','cat','/proc/meminfo'),re.M)[1]))

    def health(self,label):
        events=self.text('logcat','-d','-b','events')
        (self.output/f'{label}-events.log').write_text(events,encoding='utf-8')
        assert not re.search(r'\bam_(?:anr|crash)\s*:',events),'Android crash/ANR is not accepted'

    def push(self,remote,data):
        assert re.fullmatch(r'files/[A-Za-z0-9/_.-]+',remote) and '..' not in remote.split('/')
        if self.emulator_owner is not None:
            self.scoped.write_private(PACKAGE,remote,data,timeout=30)
            return
        self.run('shell','-T',f"run-as {PACKAGE} sh -c 'base64 -d > {remote}'",input=base64.b64encode(data),timeout=30)
        assert self.text('shell','-T','run-as',PACKAGE,'sha256sum',remote).split()[0]==hashlib.sha256(data).hexdigest()

    def pull(self,remote,target,timeout=60):
        if self.emulator_owner is not None:
            data=self.scoped.read_private(PACKAGE,remote,timeout=timeout)
            if target.suffix=='.png':assert data.startswith(b'\x89PNG\r\n\x1a\n')
            digest=hashlib.sha256(data).hexdigest()
            target.write_bytes(data);target.with_name(target.name+'.sha256').write_text(digest+'\n',encoding='ascii')
            return data
        data=base64.b64decode(b''.join(self.run('shell','-T','run-as',PACKAGE,'base64',remote,timeout=timeout).stdout.split()),validate=True)
        digest=self.text('shell','-T','run-as',PACKAGE,'sha256sum',remote,timeout=timeout).split()[0]
        assert digest==hashlib.sha256(data).hexdigest()
        if target.suffix=='.png':assert data.startswith(b'\x89PNG\r\n\x1a\n')
        target.write_bytes(data);target.with_name(target.name+'.sha256').write_text(digest+'\n',encoding='ascii')
        return data

    def prepare(self,apks,fixture,phase):
        for p in apks:assert 'Success' in self.text('install','-r',p,timeout=120)
        self.text('shell','am','force-stop',PACKAGE)
        assert 'Success' in self.text('shell','pm','clear',PACKAGE)
        self.text('shell','run-as',PACKAGE,'mkdir','-p','files/test-evidence')
        for port in {fixture['port'],fixture['controlPort']}:
            assert f'tcp:{port}' not in self.text('reverse','--list')
            self.scoped.ensure_reverse(port,port);self.reverses.append(port)
        self.push('files/account-http-input.json',json.dumps(fixture).encode())
        log=(self.output/'instrumentation.log').open('w',encoding='utf-8');self.logs.append(log)
        self.worker=subprocess.Popen([self.adb,'-s',self.serial,'shell','am','instrument','-w','-r',
            '-e','phase',phase,'-e','class','com.xallor.app.TwoDeviceRecoveryTest',
            f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner'],stdout=log,stderr=subprocess.STDOUT,creationflags=FLAGS)
        self.phase=phase

    def signal(self,name):self.push('files/online-command.txt',name.encode('ascii'))

    def wait(self,stage,timeout=100):
        remote=f'files/test-evidence/{self.phase}-{stage}.json';deadline=time.monotonic()+timeout
        while time.monotonic()<deadline:
            assert self.process.poll() is None,'Owned emulator exited'
            try:
                probe_timeout=min(10,max(.1,deadline-time.monotonic()))
                if self.run('shell','run-as',PACKAGE,'test','-f',remote,check=False,timeout=probe_timeout).returncode==0:
                    result=json.loads(self.pull(remote,self.output/f'{stage}.json',timeout=probe_timeout))
                    assert time.monotonic()<=deadline,'Barrier observation exceeded total stage deadline'
                    assert result['phase']==self.phase and result['stage']==stage
                    print(f'{self.phase}: {stage}',flush=True)
                    return result
            except subprocess.TimeoutExpired:
                # Reobserve this same owned device/worker. No business command,
                # deadline extension, emulator restart or system-log reset.
                with (self.output/'barrier-observations.log').open('a',encoding='utf-8') as log:
                    log.write(stage+': read observation timed out; same handles retained\n')
                continue
            assert self.worker.poll() is None,'Instrumentation ended before expected barrier'
            time.sleep(.25)
        raise TimeoutError(f'{self.phase}: {stage}')

    def finish(self):
        assert self.worker.wait(timeout=45)==0
        log=(self.output/'instrumentation.log').read_text(encoding='utf-8')
        assert re.search(r'OK \(1 test\)',log) and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log
        for suffix in ['json','png']:
            self.pull(f'files/test-evidence/two-device-{self.phase}.{suffix}',self.output/f'result.{suffix}')
        self.health('final');self.receipt['businessPassed']=True

    def close(self):
        errors=[];escalations=[]
        try:
            if self.owned and self.process.poll() is None:
                try:self.health('cleanup');self.receipt['systemHealthPassed']=True
                except Exception as e:errors.append(type(e).__name__+': '+str(e))
                for name,args in {'crash.log':('logcat','-d','-b','crash'),
                    'memory.log':('shell','dumpsys','meminfo'),
                    'exit-info.log':('shell','dumpsys','activity','exit-info',PACKAGE)}.items():
                    try:(self.output/name).write_bytes(self.run(*args,check=False).stdout)
                    except Exception as e:errors.append('diagnostic '+type(e).__name__)
                if self.worker is not None and not self.receipt.get('businessPassed'):
                    collection=[]
                    for name in ['two-device-failure.json','two-device-failure-viewport.json','two-device-failure-semantics.txt',
                                 f'two-device-{getattr(self,"phase","unknown")}-failure.png']:
                        try:
                            remote='files/test-evidence/'+name
                            if self.run('shell','run-as',PACKAGE,'test','-f',remote,check=False,timeout=5).returncode==0:
                                self.pull(remote,self.output/name,timeout=10)
                        except Exception as e:collection.append(name+': '+type(e).__name__)
                    self.receipt['failureCollectionErrors']=collection
                for port in self.reverses:
                    try:self.scoped.remove_reverse()
                    except Exception as e:errors.append('reverse '+type(e).__name__)
                try:
                    mapping=self.text('reverse','--list')
                    assert all(f'tcp:{p}' not in mapping for p in self.reverses)
                    self.receipt['reverseRemoved']=True
                    self.text('shell','run-as',PACKAGE,'rm','-f','files/account-http-input.json','files/online-command.txt','files/cloud-reset-target.json')
                except Exception as e:errors.append('fixture cleanup '+type(e).__name__)
                try:self.text('emu','kill',timeout=15)
                except Exception as e:errors.append('shutdown '+type(e).__name__)
        except BaseException as e:errors.append('cleanup '+type(e).__name__)
        finally:
            # Failure/timeout of one owned handle must not skip the other or receipt.
            if self.emulator_owner is not None:
                try:
                    self.receipt['emulatorResourceReceipt']=self.emulator_owner.close()
                except BaseException as e:errors.append('emulator resource receipt: '+type(e).__name__)
            for process,label in ([(self.process,'emulator')] if self.emulator_owner is not None else [(self.process,'emulator')])+[(self.worker,'instrumentation')]:
                try:stop_owned(process,label,errors,escalations)
                except BaseException as e:errors.append(label+': '+type(e).__name__)
            for log in self.logs:
                try:log.close()
                except Exception as e:errors.append('log '+type(e).__name__)
        self.receipt.update(emulatorStopped=self.process is None or self.process.poll() is not None,
                            instrumentationStopped=self.worker is None or self.worker.poll() is not None,
                            cleanupErrors=errors,cleanupEscalations=escalations,
                            emulatorPid=self.process.pid if self.process else None,instrumentationHostPid=self.worker.pid if self.worker else None)
        self.receipt['passed']=all(self.receipt.get(k) for k in ('businessPassed','systemHealthPassed','reverseRemoved','emulatorStopped','instrumentationStopped')) and not errors
        (self.output/'receipt.json').write_text(json.dumps(self.receipt,indent=2)+'\n',encoding='utf-8')


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--avd-a',required=True);p.add_argument('--avd-b',required=True)
    p.add_argument('--reset-test-data',action='store_true',required=True)
    p.add_argument('--memory',type=int,choices=(1024,1536,2048),default=1536)
    p.add_argument('--gpu',choices=('host','swiftshader'),default='swiftshader')
    p.add_argument('--scenario',choices=('edit-delete','cloud-reset'),default='edit-delete')
    p.add_argument('--output',required=True,type=Path);args=p.parse_args()
    assert args.avd_a!=args.avd_b and all(re.fullmatch('xallor_[a-zA-Z0-9_]+',n) for n in [args.avd_a,args.avd_b])
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=True);assert not any(out.iterdir())
    adb=shutil.which('adb');sdk=Path(os.environ['ANDROID_HOME']);java=Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java')
    emulator=sdk/'emulator'/('emulator.exe' if os.name=='nt' else 'emulator');assert adb and emulator.is_file() and java.is_file()
    apks=[ROOT/'app/build/outputs/apk/debug/app-debug.apk',ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
    hashes={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in apks}
    (out/'apk-hashes.json').write_text(json.dumps(hashes,indent=2)+'\n',encoding='utf-8')
    started=time.monotonic();backend=None;devices=[];failure=None;business=False;cleanup_errors=[];isolated=IsolatedAdb(adb,out)
    runtime=out/'runtime-test';runtime.mkdir();release_gate=None
    try:
        with isolated, (out/'server.log').open('w',encoding='utf-8') as serverlog:
            try:
                classpath=(ROOT/'server/build/device-harness-classpath.txt').read_text(encoding='utf-8')
                backend=subprocess.Popen([str(java),'-Xmx256m','-cp',classpath,'com.xallor.server.AndroidAccountHarnessKt',str(runtime)],stdout=serverlog,stderr=subprocess.STDOUT,creationflags=FLAGS)
                deadline=time.monotonic()+90
                while time.monotonic()<deadline:
                    assert backend.poll() is None
                    if (runtime/'input.json').exists() and 'harness ready' in (out/'server.log').read_text(encoding='utf-8'):break
                    time.sleep(.25)
                else:raise TimeoutError('Backend initialization')
                fixture=json.loads((runtime/'input.json').read_text(encoding='utf-8'))
                def gate(method):
                    req=urllib.request.Request(f'http://127.0.0.1:{fixture["controlPort"]}/head-gate',method=method,
                        headers={'Authorization':'Bearer '+fixture['controlToken']})
                    with urllib.request.urlopen(req,timeout=10) as response:return json.load(response)
                release_gate=lambda:gate('DELETE')
                available=command(emulator,'-list-avds').stdout.decode().splitlines()
                assert args.avd_a in available and args.avd_b in available
                for name,port,label in [(args.avd_a,5554,'a'),(args.avd_b,5556,'b')]:
                    device=Device(adb,emulator,name,port,args.memory,out/label);devices.append(device);device.start(args.gpu)
                a,b=devices
                assert a.receipt['androidId']!=b.receipt['androidId'] and all(d.process.poll() is None for d in devices)
                both_live=time.monotonic()
                prefix='reset' if args.scenario=='cloud-reset' else 'online'
                a.prepare(apks,dict(fixture,port=fixture['heldHeadPort']),prefix+'-a')
                b.prepare(apks,dict(fixture,port=fixture['heldHeadPort']) if prefix=='reset' else fixture,prefix+'-b')
                seed=a.wait('seed');b.signal('start');ready=b.wait('ready')
                assert seed['rows']==ready['rows'] and seed['keyEnvelopeSha256']!=ready['keyEnvelopeSha256']
                assert seed['fields']==ready['fields'] and seed['journal']['scope']==ready['journal']['scope']
                if args.scenario=="cloud-reset":
                    from android_cloud_reset import run_cloud_reset
                    final_a,final_b,proof=run_cloud_reset(a,b,fixture,runtime,out,seed)
                else:
                    with ThreadPoolExecutor(max_workers=2) as pool:list(pool.map(lambda d:d.signal('draft'),devices))
                    draft_a=a.wait('draft');draft_b=b.wait('draft')
                    assert draft_a['journal']['scope']==draft_b['journal']['scope']
                    assert draft_a['journal']['baseline']==draft_b['journal']['baseline']
                    armed=gate('POST');deadline=time.monotonic()+45;prepared=gate('GET')
                    while not prepared['prepared']:
                        assert time.monotonic()<deadline;time.sleep(.2)
                        prepared=gate('GET')
                    assert prepared['requestId']==armed['requestId']
                    validate_prepared_gate(prepared,draft_a['journal']['scope'],draft_a['journal']['baseline'])
                    (out/'gate-prepared.json').write_text(json.dumps(prepared,indent=2)+'\n',encoding='utf-8')
                    held=time.monotonic()
                    with ThreadPoolExecutor(max_workers=2) as pool:list(pool.map(lambda d:d.signal('edit'),devices))
                    edited_a=a.wait('edited',timeout=15);edited_b=b.wait('edited',timeout=15)
                    assert edited_b['syncStatus']=='current'
                    assert edited_b['journal']['caughtUp'] and not edited_b['journal']['pending']
                    committed=edited_b['journal']['baseline'];old=prepared['head']['version']
                    assert edited_b['journal']['scope']==prepared['head']['scope']
                    assert committed['generation']==old['generation'] and committed['epoch']==old['epoch'] and committed['revision']>old['revision']
                    held_seconds=time.monotonic()-held
                    assert held_seconds<12,'Held-response scenario exceeded the production read deadline budget'
                    delivered=gate('DELETE');deadline=time.monotonic()+8
                    while not delivered['completed']:
                        assert time.monotonic()<deadline;time.sleep(.1);delivered=gate('GET')
                    validate_released_gate(delivered,prepared)
                    (out/'gate-released.json').write_text(json.dumps(delivered,indent=2)+'\n',encoding='utf-8')
                    a.signal('resolve');b.signal('merged')
                    merged_a=a.wait('merged');merged_b=b.wait('merged')
                    assert merged_a['rows']==merged_b['rows'] and len(merged_a['rows'])==3
                    b.text('reverse','--remove',f'tcp:{fixture["port"]}')
                    b.signal('offline-edit');offline=b.wait('offline-edited');assert offline['syncStatus']=='error'
                    a.signal('delete');deleted=a.wait('deleted');assert len(deleted['rows'])==2
                    b.text('reverse',f'tcp:{fixture["port"]}',f'tcp:{fixture["port"]}')
                    b.signal('reconnect');final_b=b.wait('final');a.signal('finish');final_a=a.wait('final')
                    assert final_a['rows']==final_b['rows'] and len(final_a['rows'])==3
                    assert final_a['fields']==final_b['fields']
                    untouched=next(k for k,v in seed['rows'].items() if v=='keep-local')
                    assert seed['fields'][untouched]==final_a['fields'][untouched]==final_b['fields'][untouched]
                    proof=dict(heldResponseSeconds=delivered["heldMillis"]/1000,hostObservedHeldSeconds=round(held_seconds,2),
                        successfulHeadResponseWritten=True,committedBRevision=committed["revision"],conflictingOnlineEdits=True,
                        explicitBothChoice=True,offlineTransportFailure=True,deleteVersusOfflineEdit=True,
                        originalTombstoneReadOnBothDevices=True,peerHttpMutation=False)
                for d,old,final in [(a,seed,final_a),(b,ready,final_b)]:
                    assert old['pid']==final['pid'] and old['keyEnvelopeSha256']==final['keyEnvelopeSha256']
                    d.finish()
                assert backend.poll() is None and all(d.process.poll() is None for d in devices)
                assert all(hashlib.sha256(p.read_bytes()).hexdigest()==hashes[p.name] for p in apks)
                (out/'business.json').write_text(json.dumps(dict(passed=True,androidDevices=2,applicationLock=False,
                    scenario=args.scenario,simultaneousLiveSeconds=round(time.monotonic()-both_live,2),**proof,
                    physicalDevicesVerified=False,releaseAccepted=False),indent=2)+'\n',encoding='utf-8')
                business=True
            finally:
                if release_gate:
                    try:release_gate()
                    except Exception as e:cleanup_errors.append('gate release: '+type(e).__name__)
                for d in reversed(devices):
                    try:d.close()
                    except BaseException as e:cleanup_errors.append(d.name+': '+type(e).__name__+': '+str(e))
                if backend is not None and backend.poll() is None:
                    backend.terminate();stop_owned(backend,'backend',cleanup_errors,[])
                (runtime/'input.json').unlink(missing_ok=True)
    except BaseException as e:
        failure=type(e).__name__+': '+str(e);raise
    finally:
        receipt=dict(passed=business and not failure and not cleanup_errors and all(d.receipt['passed'] for d in devices),scenario=args.scenario,
            failure=failure,seconds=round(time.monotonic()-started,2),apkSha256=hashes,
            cleanupErrors=cleanup_errors,
            backendStopped=backend is None or backend.poll() is not None,
            backendPid=backend.pid if backend else None,adbServerPid=isolated.process.pid if isolated.process else None,
            adbServerStopped=isolated.process is None or isolated.process.poll() is not None,
            physicalDevicesVerified=False,completeTwoDeviceMatrixAccepted=False)
        receipt['passed']=receipt['passed'] and receipt['backendStopped'] and receipt['adbServerStopped']
        (out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n',encoding='utf-8')
        print(json.dumps(receipt,indent=2),flush=True)
    assert receipt['passed'],'Business, health and cleanup must all pass'


if __name__=='__main__':main()
