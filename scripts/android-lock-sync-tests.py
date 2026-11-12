"""Own a new public test PIN around the real Android/backend lock-sync flow."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from android_credentials import TestCredentialLease

ROOT = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial', required=True)
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--reset-test-data', action='store_true', required=True)
parser.add_argument('--recovery-account', action='store_true', help='Run account/sync after device-key recovery with the same owned PIN boundary')
parser.add_argument('--cloud-key-recovery', action='store_true', help='Run cloud-only key-loss recovery with the same owned PIN boundary')
parser.add_argument('--selection-recovery', action='store_true', help='Run damaged-selector backup/cloud recovery with the same owned PIN boundary')
args = parser.parse_args()
assert sum((args.recovery_account, args.cloud_key_recovery, args.selection_recovery)) <= 1
assert re.fullmatch(r'emulator-\d+',args.serial)
output = args.output.resolve();output.mkdir(parents=True,exist_ok=True)
assert not any(output.iterdir()), 'Use an empty evidence directory'
adb = shutil.which('adb');assert adb

def run(*command):
    result = subprocess.run([adb,'-s',args.serial,*command],capture_output=True,text=True,encoding='utf-8',errors='replace',timeout=30)
    if result.returncode: raise RuntimeError('ADB control failed')
    return result.stdout

assert run('shell','getprop','ro.kernel.qemu').strip()=='1'
assert run('shell','getprop','sys.boot_completed').strip()=='1'
assert run('shell','id','-u').strip()=='2000'
lease = TestCredentialLease(run,'123456')
summary = {'passed':False,'testPinRemoved':False,'lockScreenControlsRestored':False}
try:
    events=run('logcat','-b','events','-d');(output/'events-before.log').write_text(events,encoding='utf-8')
    assert not re.search(r'\bam_(anr|crash)\s*:',events)
    lease.acquire()
    with (output/'backend-flow.log').open('w',encoding='utf-8') as log:
        result=subprocess.run([sys.executable,str(ROOT/'scripts/android-account-http-tests.py'),'--selection-recovery' if args.selection_recovery else ('--cloud-key-recovery' if args.cloud_key_recovery else ('--recovery-account' if args.recovery_account else '--lock-sync')),
            '--serial',args.serial,'--reset-test-data','--output',str(output/'backend')],stdout=log,stderr=subprocess.STDOUT,
            creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0,cwd=ROOT)
    assert result.returncode==0,'Backend/device flow failed; inspect backend-flow.log'
    child=json.loads((output/'backend/summary.json').read_text())
    assert child['passed'] and child['harnessStopped'] and child['reverseRemoved']
    summary.update(child)
except BaseException as error:
    summary['failure']=type(error).__name__
    raise
finally:
    errors=[]
    if lease.owned:
        try: run('shell','am','force-stop','com.xallor.app.debug')
        except Exception as error: errors.append('force-stop: '+type(error).__name__)
    try: lease.restore()
    except Exception as error: errors.append('credential cleanup: '+type(error).__name__)
    summary.update(testPinRemoved=lease.removed,lockScreenControlsRestored=lease.controls_restored,cleanupErrors=errors)
    if errors or not (lease.removed and lease.controls_restored):summary['passed']=False
    (output/'summary.json').write_text(json.dumps(summary,indent=2)+'\n',encoding='utf-8')
    print(json.dumps(summary,indent=2))
assert summary['passed'],'Cleanup did not pass'
