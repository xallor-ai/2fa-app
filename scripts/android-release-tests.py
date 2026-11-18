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
from release_lock_proof import verify_release_lock_proof
from android_credentials import TestCredentialLease
from owned_device_precondition import owned_initial_credential_args
from release_backup_oracle import verify_public_backup, verify_release_backup_proof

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
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument('--protected', action='store_true', help='Enable application lock and use real emulator PIN UI')
    modes.add_argument('--backup', action='store_true', help='Real protected SAF backup/restore and independent public-file decryption')
    args = parser.parse_args()
    if args.backup:
        import cryptography
        assert cryptography.__version__ == '49.0.0', 'Install the hash-pinned independent oracle requirements'
    assert args.reset_test_data, 'Explicit dedicated-emulator test permission required'
    assert args.serial.startswith('emulator-'), 'Physical devices are refused'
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
    lease = TestCredentialLease(run, '123456') if args.protected or args.backup else None
    stem = 'release-backup' if args.backup else 'release-app-lock' if args.protected else 'release-smoke'
    report = dict(passed=False, suite='release-backup' if args.backup else 'release-lock' if args.protected else 'release', productionPrivateFilesRead=False,
                  scope='Minified release local UI/Keystore persistence, independent OTP, actual URI/PNG clipboard to a focused separate UID through automatic grants; app lock disabled, no public backend, camera or biometric claim')
    if args.protected:
        report['scope']='Minified release through a separate-UID UI driver: real application-lock enable, PIN wrong/cancel/foreground/cold behavior, migration surface cleared, cancelled disable preserves policy, independently calculated public OTP. No product-private files/hooks, backend, biometric, physical device or independent ciphertext oracle.'
    if args.backup:
        report['scope']='Minified release protected SAF export/restore through external UID, real PIN, public-file grant/read plus independent OpenSSL scrypt/AES-GCM metadata oracle; delete/cold absence, wrong password/preview cancel/duplicates and restored cold OTP. No product-private files, backend, key-loss recovery, physical or biometric claim.'
    try:
        if lease:
            lease.acquire()
            report['originalLockScreenDisabled'] = lease.original_disabled
        app_apk = args.app_apk.resolve()
        driver_apk = ROOT/'device-tests/build/outputs/apk/debug/device-tests-debug.apk'
        report['apkSha256'] = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in (app_apk, driver_apk)}
        assert 'Success' in run('install', app_apk, timeout=120)
        installed = True
        assert 'Success' in run('install', '-r', driver_apk, timeout=120)
        assert 'Success' in run('shell', 'pm', 'clear', DRIVER)
        initial_credential_args = owned_initial_credential_args(lease)
        log = run('shell', 'am', 'instrument', '-w', '-r', *initial_credential_args, '-e', 'class',
            DRIVER+('.ReleaseBackupTest' if args.backup else '.ReleaseAppLockTest' if args.protected else '.ReleaseSmokeTest'), DRIVER+'/androidx.test.runner.AndroidJUnitRunner', timeout=300)
        (output/'instrumentation.log').write_text(log, encoding='utf-8')
        for name in (stem+'.json', stem+'-ui.xml' if args.protected or args.backup else 'release-ui.xml', *(['release-export.xallor'] if args.backup else [])):
            try:
                collect(name)
            except Exception as error:
                (output/(name+'.collection-error')).write_text(str(error), encoding='utf-8')
        health('events-after.log')
        if not re.search(r'OK \(1 test\)',log):
            try: collect('ime-precondition.json')
            except Exception as error:
                (output/'ime-precondition.collection-error').write_text(type(error).__name__,encoding='utf-8')
        assert re.search(r'OK \(1 test\)', log) and 'FAILURES' not in log and 'INSTRUMENTATION_FAILED' not in log
        detail = json.loads((output/(stem+'.json')).read_text(encoding='utf-8'))
        assert (verify_release_backup_proof if args.backup else verify_release_lock_proof if args.protected else verify_release_proof)(detail), 'Incomplete release proof'
        if args.backup:
            exported=(output/'release-export.xallor').read_bytes()
            assert len(exported)==detail['exportedBytes']
            report['independentBackup']=verify_public_backup(exported)
        report.update(passed=True, tests=1, failures=0, coldStartRestored=True)
        if args.backup: report['portableBackupVerified']=True
        elif args.protected: report['protectedLifecycleVerified']=True
        else: report['independentClipboardTransferVerified']=True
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
        if lease:
            try:
                lease.restore()
            except Exception as error:
                report.update(passed=False, credentialCleanupFailure=type(error).__name__)
            report.update(testPinRemoved=lease.removed,lockScreenControlsRestored=lease.controls_restored)
            if not (lease.removed and lease.controls_restored): report['passed']=False
        report['seconds'] = round(time.monotonic()-started, 2)
        (output/'summary.json').write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
        print(json.dumps(report, indent=2))
    assert report['passed']


if __name__ == '__main__':
    main()
