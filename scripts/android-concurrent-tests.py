"""Two live independent Android apps -> one real backend; no peer HTTP mutations.

Only dedicated xallor_ AVDs and explicit debug-data reset are accepted. Test
barriers pause the actual A response or disconnect B's actual ADB transport;
all edits, conflict choices and deletion go through installed Compose screens.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import time
import urllib.request
from android_adb import IsolatedAdb
from android_test_harness import Device, command, stop_owned, PACKAGE, FLAGS
from android_backend_fixture import BackendFixture

ROOT=Path(__file__).resolve().parents[1]


def validate_prepared_gate(status,scope,version):
    assert status['prepared'] and not status['timedOut'] and status['upstreamStatus']==200
    assert status['requestId'] and 0<=status['preparedAgeMillis']<12000
    assert status['head']['scope']==scope and status['head']['version']==version


def validate_released_gate(status,prepared):
    assert status['requestId']==prepared['requestId'] and status['head']==prepared['head']
    assert status['upstreamStatus']==200 and status['completed'] and status['released']
    assert not status['timedOut'] and status['downstreamWritten'] and 0<=status['heldMillis']<12000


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
    backend_fixture=BackendFixture(ROOT,out,stop_owned,FLAGS);runtime=out/'runtime-test';release_gate=None
    try:
        with isolated:
            try:
                fixture=backend_fixture.start();backend=backend_fixture.process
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
                    b.scoped.remove_reverse()
                    b.signal('offline-edit');offline=b.wait('offline-edited');assert offline['syncStatus']=='error'
                    a.signal('delete');deleted=a.wait('deleted');assert len(deleted['rows'])==2
                    b.scoped.ensure_reverse(fixture['port'], fixture['port'])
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
                try:backend_fixture.close(cleanup_errors)
                except Exception as e:cleanup_errors.append('backend '+type(e).__name__)
    except BaseException as e:
        failure=type(e).__name__+': '+str(e);raise
    finally:
        receipt=dict(passed=business and not failure and not cleanup_errors and all(d.receipt['passed'] for d in devices),scenario=args.scenario,
            failure=failure,seconds=round(time.monotonic()-started,2),apkSha256=hashes,
            cleanupErrors=cleanup_errors,
            backendStopped=bool(backend_fixture.receipt and backend_fixture.receipt.get('stopped')),
            backendPid=backend.pid if backend else None,adbServerPid=isolated.process.pid if isolated.process else None,
            adbServerStopped=isolated.process is None or isolated.process.poll() is not None,
            physicalDevicesVerified=False,completeTwoDeviceMatrixAccepted=False)
        receipt['passed']=receipt['passed'] and receipt['backendStopped'] and receipt['adbServerStopped']
        (out/'receipt.json').write_text(json.dumps(receipt,indent=2)+'\n',encoding='utf-8')
        print(json.dumps(receipt,indent=2),flush=True)
    assert receipt['passed'],'Business, health and cleanup must all pass'


if __name__=='__main__':main()
