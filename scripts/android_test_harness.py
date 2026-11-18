"""Reusable dedicated debug-device harness; CLI scenarios remain separate.

The owner receipt, phase barriers and diagnostics cover this harness only.
Private transfer policy stays in android_test_resources.Device.
"""
import hashlib
import json
import os
import re
import socket
import subprocess
import time
from android_boot import wait_for_boot
from android_test_resources import Device as ScopedDevice, OwnedEmulator, OwnedHostProcess

PACKAGE='com.xallor.app.debug'
FLAGS=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0


def command(*items,timeout=60,check=True,input=None):
    r=subprocess.run(list(map(str,items)),input=input,capture_output=True,timeout=timeout,creationflags=FLAGS)
    if check and r.returncode:
        raise RuntimeError(f'Command {str(items[0])} {items[1:3]} failed ({r.returncode})')
    return r


def stop_owned(process,label,errors,escalations,timeout=15):
    """Compatibility adapter shared by older runners; ownership stays bounded and explicit."""
    receipt = OwnedHostProcess(process, label).close(errors, timeout=timeout)
    if not receipt.get('stopped'):
        escalations.append(label)
    return receipt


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
        self.scoped.write_private(PACKAGE,remote,data,timeout=30)

    def pull(self,remote,target,timeout=60):
        data=self.scoped.read_private(PACKAGE,remote,timeout=timeout)
        if target.suffix=='.png':assert data.startswith(b'\x89PNG\r\n\x1a\n')
        digest=hashlib.sha256(data).hexdigest()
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
                if self.reverses:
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
            for process,label in [(self.process,'emulator'),(self.worker,'instrumentation')]:
                try:
                    if label=='emulator' and self.emulator_owner is not None:
                        continue
                    resource_receipt=stop_owned(process,label,errors,escalations)
                    if label=='emulator':self.receipt['emulatorResourceReceipt']=resource_receipt
                    else:self.receipt['instrumentationResourceReceipt']=resource_receipt
                except BaseException as e:errors.append(label+': '+type(e).__name__)
            for log in self.logs:
                try:log.close()
                except Exception as e:errors.append('log '+type(e).__name__)
        emulator_receipt=self.receipt.get('emulatorResourceReceipt') or {}
        instrumentation_receipt=self.receipt.get('instrumentationResourceReceipt') or {}
        self.receipt.update(emulatorStopped=bool(emulator_receipt.get('stopped')),
                            instrumentationStopped=bool(instrumentation_receipt.get('stopped')) if self.worker is not None else True,
                            cleanupErrors=errors,cleanupEscalations=escalations,
                            emulatorPid=self.process.pid if self.process else None,instrumentationHostPid=self.worker.pid if self.worker else None)
        self.receipt['passed']=all(self.receipt.get(k) for k in ('businessPassed','systemHealthPassed','reverseRemoved','emulatorStopped','instrumentationStopped')) and not errors
        (self.output/'receipt.json').write_text(json.dumps(self.receipt,indent=2)+'\n',encoding='utf-8')

