"""Characterize the installed debug APK with 1000 real encrypted entries on a dedicated emulator."""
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

ROOT=Path(__file__).resolve().parents[1]
PACKAGE='com.xallor.app.debug'

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial',required=True)
    parser.add_argument('--reset-test-data',action='store_true',required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--app-apk',type=Path,default=ROOT/'app/build/outputs/apk/debug/app-debug.apk')
    parser.add_argument('--mode',choices=('performance','read-failure'),default='performance')
    args=parser.parse_args()
    test_class='LargeVaultPerformanceTest' if args.mode=='performance' else 'VaultReadFailureTest'
    artifact_prefix='large-vault' if args.mode=='performance' else 'vault-read-failure'
    assert re.fullmatch(r'emulator-\d+',args.serial),'Dedicated emulator only'
    output=args.output.resolve();output.mkdir(parents=True,exist_ok=True)
    assert not any(output.iterdir()),'Use an empty evidence directory'
    adb=shutil.which('adb');assert adb
    flags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0
    def run(*items,timeout=60):
        result=subprocess.run([adb,'-s',args.serial,*map(str,items)],capture_output=True,text=True,
            encoding='utf-8',errors='replace',timeout=timeout,creationflags=flags)
        if result.returncode:raise RuntimeError(f'ADB {items[:2]} failed: {result.stderr[:300]}')
        return result.stdout
    assert run('shell','getprop','ro.kernel.qemu').strip()=='1'
    assert run('shell','id','-u').strip()=='2000'
    started=time.monotonic();failure=None;artifacts=[];report={};healthy=False;log=''
    apks=[args.app_apk.resolve(),ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
    hashes={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in apks}
    (output/'apk-hashes.json').write_text(json.dumps(hashes,indent=2)+'\n',encoding='utf-8')
    try:
        for p in apks:assert 'Success' in run('install','-r',p,timeout=120)
        run('shell','am','force-stop',PACKAGE)
        assert 'Success' in run('shell','pm','clear',PACKAGE)
        for name,items in {'display':('shell','dumpsys','display'),'cpu':('shell','cat','/proc/cpuinfo'),
                           'memory-before':('shell','dumpsys','meminfo'),
                           'font-scale':('shell','settings','get','system','font_scale')}.items():
            (output/(name+'.log')).write_text(run(*items),encoding='utf-8')
        log=run('shell','am','instrument','-w','-r','-e','class','com.xallor.app.'+test_class,
                f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner',timeout=360)
        (output/'instrumentation.log').write_text(log,encoding='utf-8')
    except BaseException as error:
        failure=f'{type(error).__name__}: {error}'
        raise
    finally:
        collection_errors=[]
        try:
            names=run('shell','run-as',PACKAGE,'ls','files/test-evidence').splitlines()
            for name in names:
                if not re.fullmatch(re.escape(artifact_prefix)+r'(?:-[a-z-]+)?\.(?:json|png|txt)',name):continue
                remote='files/test-evidence/'+name
                data=base64.b64decode(''.join(run('shell','-T','run-as',PACKAGE,'base64',remote).split()),validate=True)
                expected=run('shell','run-as',PACKAGE,'sha256sum',remote).split()[0]
                assert hashlib.sha256(data).hexdigest()==expected
                if name.endswith('.png'):assert data.startswith(b'\x89PNG\r\n\x1a\n')
                (output/name).write_bytes(data);(output/(name+'.sha256')).write_text(expected+'\n',encoding='ascii')
                artifacts.append(name)
        except Exception as error:collection_errors.append(str(error))
        try:
            events=run('logcat','-d','-b','events')
            (output/'events.log').write_text(events,encoding='utf-8')
            healthy=not bool(re.search(r'\bam_(anr|crash)\s*:',events))
            (output/'memory-after.log').write_text(run('shell','dumpsys','meminfo',PACKAGE),encoding='utf-8')
            (output/'gfxinfo.log').write_text(run('shell','dumpsys','gfxinfo',PACKAGE,'framestats'),encoding='utf-8')
        except Exception as error:collection_errors.append(str(error))
        report_path=output/(artifact_prefix+'.json')
        if report_path.exists():report=json.loads(report_path.read_text(encoding='utf-8'))
        passed=bool(re.search(r'OK \(1 test\)',log)) and report.get('passed') is True and healthy and not failure and not collection_errors
        summary=dict(passed=passed,mode=args.mode,tests=1 if passed else 0,systemHealthPassed=healthy,apkSha256=hashes,
                     seconds=round(time.monotonic()-started,2),artifacts=artifacts,releaseBenchmark=False,
                     failure=failure,collectionErrors=collection_errors)
        (output/'summary.json').write_text(json.dumps(summary,indent=2)+'\n',encoding='utf-8')
    assert passed,'Large-vault characterization failed; inspect logs and device report'

if __name__=='__main__':main()
