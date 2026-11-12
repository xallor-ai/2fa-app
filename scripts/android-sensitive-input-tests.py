"""Use an actual system-bound test IME in another UID; public dedicated-emulator fields only."""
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
IME = DRIVER + '/.ProbeIme'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--reset-test-data', action='store_true', required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--app-apk', type=Path, default=ROOT / 'app/build/outputs/apk/debug/app-debug.apk')
    parser.add_argument('--flow-only', action='store_true')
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
    apks = [args.app_apk.resolve(), ROOT / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk',
            ROOT / 'device-tests/build/outputs/apk/debug/device-tests-debug.apk']
    summary = {'passed': False, 'tests': 0, 'apkSha256': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in apks},
               'scope': 'Real OS-bound separate-UID IME observes actual EditorInfo and InputConnection on public fields; production screens and protected-route components distinguished. Not malicious-IME resistance, backend login/recovery, physical IME compatibility, full local or multi-API acceptance.'}
    (output / 'apk-hashes.json').write_text(json.dumps(summary['apkSha256'], indent=2) + '\n', encoding='utf-8')
    started = time.monotonic()
    original_ime = None
    originally_enabled = False
    try:
        for apk in apks: assert 'Success' in run('install', '-r', str(apk))
        for package in (APP, DRIVER): assert 'Success' in run('shell', 'pm', 'clear', package)
        original_ime = run('shell', 'settings', 'get', 'secure', 'default_input_method').strip()
        assert re.fullmatch(r'[\w.]+/[\w.$]+', original_ime), 'Require an existing default IME to restore'
        originally_enabled = IME in run('shell', 'ime', 'list', '-s').splitlines()
        summary['originalIme'] = original_ime
        run('shell', 'ime', 'enable', IME)
        run('shell', 'ime', 'set', IME)
        assert run('shell', 'settings', 'get', 'secure', 'default_input_method').strip() == IME
        classes = ['SensitiveInputFlowTest'] if args.flow_only else ['SensitiveConnectionTest', 'SensitiveFieldComponentsTest', 'SensitiveInputFlowTest']
        count = 1 if args.flow_only else 4
        log = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', ','.join('com.xallor.app.' + c for c in classes),
                  APP + '.test/androidx.test.runner.AndroidJUnitRunner', timeout=480)
        (output / 'instrumentation.log').write_text(log, encoding='utf-8')
        health('events-after-tests.log')
        assert re.search(rf'OK \({count} tests?\)', log) and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log, 'Sensitive input tests failed'
        for name in ['sensitive-input-flow.json'] + ([] if args.flow_only else ['sensitive-components.json']):
            collect(APP, name)
            assert json.loads((output / name).read_text(encoding='utf-8'))['passed']
        collect(DRIVER, 'ime-probe.json')
        summary.update(passed=True, tests=count, failures=0)
    finally:
        if not summary['passed']:
            for package, name in [(APP, 'sensitive-input-flow.json'), (APP, 'sensitive-components.json'), (DRIVER, 'ime-probe.json')]:
                try: collect(package, name)
                except Exception as error: (output / (name + '.error')).write_text(type(error).__name__, encoding='utf-8')
        try:
            if original_ime and re.fullmatch(r'[\w.]+/[\w.$]+', original_ime):
                run('shell', 'ime', 'set', original_ime)
                if not originally_enabled: run('shell', 'ime', 'disable', IME)
                summary['originalImeRestored'] = run('shell', 'settings', 'get', 'secure', 'default_input_method').strip() == original_ime
                assert summary['originalImeRestored']
            health('events-after-ime-restore.log')
        except Exception:
            summary['passed'] = False
            raise
        finally:
            summary['seconds'] = round(time.monotonic() - started, 2)
            (output / 'summary.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
            print(json.dumps(summary, indent=2))


if __name__ == '__main__': main()
