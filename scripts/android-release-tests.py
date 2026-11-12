"""Exercise a locally test-signed minified release via a separate-UID UI driver."""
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
from release_proof import verify_release_proof

ROOT = Path(__file__).resolve().parents[1]
APP = 'com.xallor.app'
DRIVER = 'com.xallor.device.tests'


def main():
    if not __debug__:
        raise RuntimeError('Release proof requires Python without optimization')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--app-apk', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--reset-test-data', action='store_true')
    args = parser.parse_args()
    assert args.reset_test_data, 'Explicit dedicated-emulator test permission required'
    output = args.output.resolve(); output.mkdir(parents=True, exist_ok=True)
    assert not any(output.iterdir()), 'Use an empty output directory'
    adb = shutil.which('adb'); assert adb
    def run(*items, timeout=45, check=True):
        result = subprocess.run([adb, '-s', args.serial, *map(str, items)], capture_output=True,
            text=True, encoding='utf-8', errors='replace', timeout=timeout)
        if check and result.returncode:
            raise RuntimeError(result.stderr or result.stdout)
        return result.stdout
    def collect(name):
        remote = 'files/test-evidence/'+name
        data = base64.b64decode(''.join(run('shell', '-T', 'run-as', DRIVER, 'base64', remote).split()), validate=True)
        digest = run('shell', '-T', 'run-as', DRIVER, 'sha256sum', remote).split()[0]
        assert digest == hashlib.sha256(data).hexdigest()
        (output/name).write_bytes(data)
        (output/(name+'.sha256')).write_text(digest+'\n', encoding='ascii')
    assert run('shell', 'getprop', 'ro.kernel.qemu').strip() == '1'
    assert run('shell', 'id', '-u').strip() == '2000'
    assert run('emu', 'avd', 'name').splitlines()[0].startswith('xallor_')
    assert not run('shell', 'pm', 'path', APP, check=False).strip(), 'Refuse to replace an existing production-package installation'
    def health(name):
        log = run('logcat', '-b', 'events', '-d')
        (output/name).write_text(log, encoding='utf-8')
        assert not re.search(r'\bam_(anr|crash)\s*:', log), 'Android ANR/crash invalidates acceptance'
    health('events-before.log')
    started = time.monotonic(); installed = False
    report = dict(passed=False, suite='release', productionPrivateFilesRead=False,
                  scope='Minified release local UI/Keystore persistence, independent OTP, actual URI/PNG clipboard to a focused separate UID through automatic grants; app lock disabled, no public backend, camera or biometric claim')
    try:
        app_apk = args.app_apk.resolve()
        driver_apk = ROOT/'device-tests/build/outputs/apk/debug/device-tests-debug.apk'
        report['apkSha256'] = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in (app_apk, driver_apk)}
        assert 'Success' in run('install', app_apk, timeout=120)
        installed = True
        assert 'Success' in run('install', '-r', driver_apk, timeout=120)
        assert 'Success' in run('shell', 'pm', 'clear', DRIVER)
        log = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
            DRIVER+'.ReleaseSmokeTest', DRIVER+'/androidx.test.runner.AndroidJUnitRunner', timeout=300)
        (output/'instrumentation.log').write_text(log, encoding='utf-8')
        for name in ('release-smoke.json', 'release-ui.xml'):
            try:
                collect(name)
            except Exception as error:
                (output/(name+'.collection-error')).write_text(str(error), encoding='utf-8')
        health('events-after.log')
        assert re.search(r'OK \(1 test\)', log) and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log
        detail = json.loads((output/'release-smoke.json').read_text(encoding='utf-8'))
        assert verify_release_proof(detail), 'Incomplete release/independent clipboard proof'
        report.update(passed=True, tests=1, failures=0, coldStartRestored=True,independentClipboardTransferVerified=True)
    except Exception as error:
        report['failure'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        if installed:
            try:
                run('shell', 'am', 'force-stop', APP)
                assert 'Success' in run('uninstall', APP)
                report['testInstallationRemoved'] = True
            except Exception as error:
                report.update(passed=False, cleanupFailure=str(error))
        report['seconds'] = round(time.monotonic()-started, 2)
        (output/'summary.json').write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
        print(json.dumps(report, indent=2))
    assert report['passed']


if __name__ == '__main__':
    main()
