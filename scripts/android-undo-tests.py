"""Actual cross-process UI undo, using a separate persistent instrumentation driver."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'com.xallor.app.debug'
DRIVER = 'com.xallor.device.tests'


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--serial', required=True)
    parser.add_argument('--reset-test-data', action='store_true')
    parser.add_argument('--output', type=Path, default=ROOT / 'evidence/local/android-undo-restart')
    args = parser.parse_args()
    if not args.serial.startswith('emulator-') or not args.reset_test_data:
        parser.error('Dedicated emulator and explicit --reset-test-data required')
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT', '')
    adb = shutil.which('adb') or str(Path(sdk) / 'platform-tools' / ('adb.exe' if os.name == 'nt' else 'adb'))
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)

    def run(*command, timeout=120):
        result = subprocess.run([adb, '-s', args.serial, *command], capture_output=True, text=True,
                                encoding='utf-8', errors='replace', timeout=timeout)
        if result.returncode:
            raise RuntimeError(f'ADB {command[:2]} failed: {result.stderr[:400]}')
        return result.stdout

    assert run('shell', 'getprop', 'ro.kernel.qemu').strip() == '1'
    assert run('shell', 'getprop', 'sys.boot_completed').strip() == '1'
    apks = [ROOT / 'app/build/outputs/apk/debug/app-debug.apk',
            ROOT / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk',
            ROOT / 'device-tests/build/outputs/apk/debug/device-tests-debug.apk']
    summary = {'passed': False, 'device': args.serial, 'api': run('shell', 'getprop', 'ro.build.version.sdk').strip(),
               'apkSha256': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in apks},
               'scope': 'Setup public token, persistent self-instrumented driver deletes/force-stops/reopens/taps actual Undo within the production window, separate app instrumentation verifies original ID in encrypted file. Lock OFF; no clock or duration override.'}
    started = time.monotonic()
    try:
        for apk in apks:
            assert 'Success' in run('install', '-r', str(apk))
        for package in (PACKAGE, DRIVER):
            assert 'Success' in run('shell', 'pm', 'clear', package)
        phases = [
            ('prepare', f'{PACKAGE}.test', 'com.xallor.app.UndoRestartPrepareTest'),
            ('driver', DRIVER, 'com.xallor.device.tests.UndoProcessTest'),
            ('verify', f'{PACKAGE}.test', 'com.xallor.app.UndoRestartVerifyTest'),
        ]
        for phase, runner, test_class in phases:
            log = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', test_class,
                      f'{runner}/androidx.test.runner.AndroidJUnitRunner', timeout=180)
            (output / f'{phase}.log').write_text(log, encoding='utf-8')
            if not re.search(r'OK \(1 test\)', log) or 'FAILURES' in log or 'INSTRUMENTATION_FAILED' in log:
                raise RuntimeError(f'Undo {phase} failed; inspect {output}')
        summary.update(passed=True, tests=3, failures=0)
    finally:
        for name in ('driver.json', 'restored-ui.xml', 'failure-ui.xml'):
            try:
                run('pull', f'/sdcard/Android/data/{DRIVER}/files/test-evidence/{name}', str(output / name))
            except RuntimeError:
                pass  # Preserve the original failure if driver setup never reached evidence capture.
        summary['seconds'] = round(time.monotonic() - started, 2)
        (output / 'summary.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
        print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
