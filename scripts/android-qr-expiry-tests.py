"""Actual separate-UID QR reads, provider process death, original expiry and startup cleanup.

Only public synthetic image fixtures. Uses a dedicated debug emulator, never user data.
"""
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

ROOT = Path(__file__).resolve().parents[1]
APP = 'com.xallor.app.debug'
DRIVER = 'com.xallor.device.tests'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--reset-test-data', action='store_true', required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    assert args.serial.startswith('emulator-') and args.reset_test_data
    adb = shutil.which('adb') or str(Path(os.environ['ANDROID_HOME']) / 'platform-tools/adb.exe')
    output = args.output.resolve(); output.mkdir(parents=True, exist_ok=True)

    def run(*parts, timeout=120):
        result = subprocess.run([adb, '-s', args.serial, *parts], capture_output=True,
                                text=True, encoding='utf-8', errors='replace', timeout=timeout)
        if result.returncode: raise RuntimeError(f'ADB {parts[:2]} failed: {result.stderr[:200]}')
        return result.stdout

    def health(name):
        events = run('logcat', '-b', 'events', '-d')
        (output / name).write_text(events, encoding='utf-8')
        assert not re.search(r'\bam_(anr|crash)\s*:', events), 'ANR/crash invalidates device acceptance'

    def collect(package, name):
        path = f'files/test-evidence/{name}'
        encoded = run('shell', '-T', 'run-as', package, 'base64', path)
        data = base64.b64decode(''.join(encoded.split()), validate=True)
        digest = run('shell', '-T', 'run-as', package, 'sha256sum', path).split()[0]
        assert re.fullmatch('[0-9a-f]{64}', digest) and hashlib.sha256(data).hexdigest() == digest
        (output / name).write_bytes(data)
        (output / (name + '.sha256')).write_text(digest + '\n', encoding='ascii')

    assert run('shell', 'getprop', 'ro.kernel.qemu').strip() == '1'
    assert run('shell', 'getprop', 'sys.boot_completed').strip() == '1'
    assert run('shell', 'id', '-u').strip() == '2000'
    health('events-before.log')
    apks = [ROOT / 'app/build/outputs/apk/debug/app-debug.apk',
            ROOT / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk',
            ROOT / 'device-tests/build/outputs/apk/debug/device-tests-debug.apk']
    summary = {'passed': False, 'tests': 0, 'apkSha256': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in apks},
               'scope': 'Real provider/read-only/malformed URI checks, separate UID grants, SIGKILL of provider, live reopen within original 30 seconds, expiry with grant retained and startup cleanup. Public fixture only. No physical device, receiver cache erasure, whole clipboard expiry or full local regression claim.'}
    (output / 'apk-hashes.json').write_text(json.dumps(summary['apkSha256'], indent=2) + '\n', encoding='utf-8')
    started = time.monotonic()
    try:
        for apk in apks: assert 'Success' in run('install', '-r', str(apk))
        for package in (APP, DRIVER): assert 'Success' in run('shell', 'pm', 'clear', package)
        for phase, runner, test, count in [
            ('provider', APP + '.test', 'com.xallor.app.QrProviderTest', 2),
            ('driver', DRIVER, 'com.xallor.device.tests.QrExpiryProcessTest', 1),
        ]:
            log = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', test,
                      runner + '/androidx.test.runner.AndroidJUnitRunner', timeout=180)
            (output / (phase + '.log')).write_text(log, encoding='utf-8')
            health('events-after-' + phase + '.log')
            assert re.search(rf'OK \({count} tests?\)', log) and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log, f'{phase} failed'
            summary['tests'] += count
        collect(APP, 'qr-expiry-seed.json')
        collect(DRIVER, 'qr-expiry-driver.json')
        driver = json.loads((output / 'qr-expiry-driver.json').read_text(encoding='utf-8'))
        assert driver['passed'] and driver['expiredReadDeniedWithGrant'] and driver['liveReadAcrossDeath']
        summary.update(passed=True, failures=0, providerProcessRestarted=True, originalDeadlineEnforced=True)
    finally:
        if not summary['passed']:
            for package, name in [(APP, 'qr-expiry-seed.json'), (DRIVER, 'qr-expiry-driver.json')]:
                try: collect(package, name)
                except Exception as error: (output / (name + '.error')).write_text(type(error).__name__, encoding='utf-8')
        summary['seconds'] = round(time.monotonic() - started, 2)
        (output / 'summary.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
        print(json.dumps(summary, indent=2))


if __name__ == '__main__': main()
