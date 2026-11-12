"""Actual installed pages at Android display/font/night settings; public debug fixtures only."""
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
from android_layout_proof import verify_layout_case

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'com.xallor.app.debug'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--reset-test-data', action='store_true', required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--app-apk', type=Path, default=ROOT/'app/build/outputs/apk/debug/app-debug.apk')
    parser.add_argument('--case', choices=[f'{w}-{theme}-{scale}' for w in (360,390,412) for theme in ('light','dark') for scale in ('1.0','2.0')])
    parser.add_argument('--scope', choices=('home','pages'), default='pages')
    parser.add_argument('--height',type=int,choices=(480,800),default=800,help='Portrait display height in dp at density 160')
    args = parser.parse_args()
    assert re.fullmatch(r'emulator-\d+', args.serial), 'Dedicated emulator only'
    output=args.output.resolve();output.mkdir(parents=True,exist_ok=True)
    assert not any(output.iterdir()), 'Use an empty evidence directory'
    adb=shutil.which('adb');assert adb
    flags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0
    def run(*items,timeout=60):
        result=subprocess.run([adb,'-s',args.serial,*map(str,items)],capture_output=True,text=True,
                              encoding='utf-8',errors='replace',timeout=timeout,creationflags=flags)
        if result.returncode: raise RuntimeError(f'ADB {items[:2]} failed: {result.stderr[:300]}')
        return result.stdout
    assert run('shell','getprop','ro.kernel.qemu').strip()=='1'
    assert run('shell','id','-u').strip()=='2000'
    assert run('emu','avd','name').splitlines()[0].startswith('xallor_')
    def configuration():
        return dict(size=run('shell','wm','size').strip(),density=run('shell','wm','density').strip(),
                    fontScale=run('shell','settings','get','system','font_scale').strip(),
                    night=run('shell','cmd','uimode','night').strip())
    original=configuration()
    night=original['night'].split()[-1]
    assert night in ('auto','yes','no'), 'Unsupported original night mode; no settings changed'
    apks=[args.app_apk.resolve(),ROOT/'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
    hashes={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in apks}
    (output/'apk-hashes.json').write_text(json.dumps(hashes,indent=2)+'\n',encoding='utf-8')
    results=[];started=time.monotonic();restored=False
    failure=None
    try:
        for p in apks: assert 'Success' in run('install','-r',p,timeout=120)
        run('shell','am','force-stop',PACKAGE)
        assert 'Success' in run('shell','pm','clear',PACKAGE)
        cases=[args.case] if args.case else [f'{w}-{theme}-{scale}' for w in (360,390,412) for theme in ('light','dark') for scale in ('1.0','2.0')]
        for case in cases:
            folder=output/case;folder.mkdir();width,theme,scale=case.split('-')
            print(f'Layout case {case}',flush=True)
            for p in apks: assert hashlib.sha256(p.read_bytes()).hexdigest()==hashes[p.name]
            run('shell','am','force-stop',PACKAGE)
            assert 'Success' in run('shell','pm','clear',PACKAGE), 'Each public layout case requires a fresh data reset'
            run('shell','wm','density','160');run('shell','wm','size',f'{width}x{args.height}')
            run('shell','settings','put','system','font_scale',scale)
            run('shell','cmd','uimode','night','yes' if theme=='dark' else 'no')
            (folder/'configuration.json').write_text(json.dumps(configuration(),indent=2)+'\n',encoding='utf-8')
            log=run('shell','am','instrument','-w','-r','-e','layoutCase',case,
                    '-e','layoutWidth',width,'-e','layoutHeight',str(args.height),'-e','layoutScale',scale,'-e','layoutNight',str(theme=='dark').lower(),
                    '-e','layoutScope',args.scope,'-e','publicLayoutFixture','fresh-reset','-e','class','com.xallor.app.LayoutMatrixTest',
                    f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner',timeout=240)
            (folder/'instrumentation.log').write_text(log,encoding='utf-8')
            names=run('shell','run-as',PACKAGE,'ls','files/test-evidence').splitlines()
            artifacts=[]
            for name in names:
                if not re.fullmatch(r'ui-layout-'+re.escape(case)+r'(?:-[a-z-]+)?\.(?:json|png|txt)',name): continue
                remote='files/test-evidence/'+name
                encoded=run('shell','-T','run-as',PACKAGE,'base64',remote)
                data=base64.b64decode(''.join(encoded.split()),validate=True)
                expected=run('shell','run-as',PACKAGE,'sha256sum',remote).split()[0]
                assert expected==hashlib.sha256(data).hexdigest(), 'Device artifact hash differs'
                if name.endswith('.png'): assert data.startswith(b'\x89PNG\r\n\x1a\n')
                (folder/name).write_bytes(data);(folder/(name+'.sha256')).write_text(expected+'\n',encoding='ascii')
                artifacts.append(name)
            events=run('logcat','-d','-b','events')
            (folder/'events.log').write_text(events,encoding='utf-8')
            healthy=not bool(re.search(r'\bam_(anr|crash)\s*:',events))
            report_path=folder/f'ui-layout-{case}.json'
            report=json.loads(report_path.read_text(encoding='utf-8')) if report_path.exists() else {}
            passed=verify_layout_case(log,report,artifacts,case,args.height,args.scope,healthy)
            results.append(dict(case=case,passed=passed,systemHealthPassed=healthy,artifacts=artifacts))
            print(f'{case}: {"PASS" if passed else "FAIL"}',flush=True)
            assert healthy, 'Android ANR/crash invalidates the remaining matrix'
    except BaseException as error:
        failure=f'{type(error).__name__}: {error}'
        raise
    finally:
        restore_errors=[]
        operations=[('shell','am','force-stop',PACKAGE)]
        for key in ('size','density'):
            match=re.search(r'Override '+key+r':\s*(\S+)',original[key])
            operations.append(('shell','wm',key,match[1] if match else 'reset'))
        operations.append(('shell','settings','delete','system','font_scale') if original['fontScale']=='null'
                          else ('shell','settings','put','system','font_scale',original['fontScale']))
        operations.append(('shell','cmd','uimode','night',night))
        for operation in operations:
            try: run(*operation)
            except Exception as error: restore_errors.append(str(error))
        try:
            after=configuration()
            # Android normalizes a deleted font_scale setting to its default 1.0.
            # Preserve both raw values, compare the effective scale explicitly.
            before_effective=dict(original,fontScale='1.0' if original['fontScale']=='null' else original['fontScale'])
            after_effective=dict(after,fontScale='1.0' if after['fontScale']=='null' else after['fontScale'])
            restored=after_effective==before_effective and not restore_errors
        except Exception as error:
            after={};restore_errors.append(str(error))
        record=dict(passed=bool(results) and all(x['passed'] for x in results) and restored and failure is None,
                    tests=len(results),cases=results,scope=args.scope,publicFixtureResetPerCase=True,requestedDisplayHeightDp=args.height,apkSha256=hashes,
                    originalConfiguration=original,restoredConfiguration=after,configurationRestored=restored,
                    configurationExactlyRestored=after==original,
                    seconds=round(time.monotonic()-started,2),talkBackManualVerified=False)
        if restore_errors:record['restoreErrors']=restore_errors
        if failure:record['failure']=failure
        (output/'summary.json').write_text(json.dumps(record,indent=2)+'\n',encoding='utf-8')
    assert record['passed'], 'UI matrix failed; inspect per-case reports'


if __name__=='__main__': main()
