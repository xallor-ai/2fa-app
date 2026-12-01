"""Real independent-UID clipboard reader across producer death/foreground return."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
from android_test_resources import clear_debug_application

ROOT=Path(__file__).resolve().parents[1]
PACKAGE='com.xallor.app.debug';DRIVER='com.xallor.device.tests'


def verified_driver_report(wire, digest, boundary, require_success):
    """Validate device bytes and explicit success fields, without real clipboard data."""
    if not wire:
        raise ValueError('Required driver artifact missing')
    data=base64.b64decode(b''.join(wire.split()),validate=True)
    if not re.fullmatch(r'[a-f0-9]{64}',digest) or hashlib.sha256(data).hexdigest()!=digest:
        raise ValueError('Driver artifact digest mismatch')
    if require_success:
        report=json.loads(data)
        if not isinstance(report,dict) or report.get('passed') is not True or report.get('cleanupOnlyKnownFixture') is not True or report.get('boundary')!=boundary:
            raise ValueError('Driver artifact does not confirm this successful boundary')
    return data


def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--serial',required=True)
    p.add_argument('--reset-test-data',action='store_true',required=True);p.add_argument('--output',type=Path,required=True)
    p.add_argument('--app-apk',type=Path,default=ROOT/'app/build/outputs/apk/debug/app-debug.apk');args=p.parse_args()
    assert re.fullmatch(r'emulator-\d+',args.serial)
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=True);assert not any(out.iterdir())
    adb=shutil.which('adb');assert adb
    def run(*items,timeout=60,check=True):
        r=subprocess.run([adb,'-s',args.serial,*map(str,items)],capture_output=True,timeout=timeout)
        if check:assert r.returncode==0,'ADB operation failed'
        return r.stdout
    def text(*items,**kw):return run(*items,**kw).decode('utf-8',errors='replace')
    def health(name):
        data=text('logcat','-d','-b','events');(out/name).write_text(data,encoding='utf-8')
        assert not re.search(r'\bam_(?:anr|crash)\s*:',data),'System crash/ANR invalidates acceptance'
    apks=[args.app_apk,ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk',ROOT/'device-tests/build/outputs/apk/debug/device-tests-debug.apk']
    hashes={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in apks}
    started=time.monotonic();passed=False;failure=None
    try:
        assert text('shell','getprop','ro.kernel.qemu').strip()=='1' and text('shell','id','-u').strip()=='2000'
        health('events-before.log')
        for apk in apks:assert 'Success' in text('install','-r',apk,timeout=120)
        for package in [PACKAGE,DRIVER]:clear_debug_application(adb,args.serial,package)
        for name,runner,klass,boundary in [('prepare',PACKAGE+'.test','com.xallor.app.ClipboardProcessPrepareTest',None),
                                  ('driver-death',DRIVER,'com.xallor.device.tests.ClipboardProcessTest','death'),
                                  ('driver-background',DRIVER,'com.xallor.device.tests.ClipboardProcessTest','background')]:
            options=['-e','clipboardBoundary',boundary] if boundary else []
            data=text('shell','am','instrument','-w','-r',*options,'-e','class',klass,runner+'/androidx.test.runner.AndroidJUnitRunner',timeout=180)
            (out/(name+'.log')).write_text(data,encoding='utf-8')
            assert 'OK (1 test)' in data and 'FAILURES' not in data and 'INSTRUMENTATION_FAILED' not in data,name+' failed'
        health('events-after.log');passed=True
    except BaseException as error:failure=type(error).__name__+': '+str(error);raise
    finally:
        try:
            for boundary in ['death','background']:
                remote='files/test-evidence/clipboard-process-'+boundary+'.json'
                wire=run('shell','-T','run-as',DRIVER,'base64',remote,check=False)
                if passed:assert wire,'Required driver artifact missing'
                if wire:
                    digest=text('shell','-T','run-as',DRIVER,'sha256sum',remote).split()[0]
                    data=verified_driver_report(wire,digest,boundary,passed)
                    (out/('driver-'+boundary+'.json')).write_bytes(data)
        except Exception as collection_error:
            if passed:
                passed=False;failure='Artifact collection: '+type(collection_error).__name__
            else:failure=(failure or '')+'; collection '+type(collection_error).__name__
        finally:
            result=dict(passed=passed,failure=failure,apkSha256=hashes,seconds=round(time.monotonic()-started,2),
                completedTests=3 if passed else None,scope='Public URI via real UI, independent foreground clipboard UID, actual force-stop/new PID and same-process background return. No global expiry guarantee while producer stopped.')
            (out/'summary.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8');print(json.dumps(result,indent=2),flush=True)
    assert passed


if __name__=='__main__':main()
