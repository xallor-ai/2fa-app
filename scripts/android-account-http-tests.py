"""Mode-specific Android device tests against real CIO/SQLite, using dedicated public fixtures."""
from pathlib import Path
import argparse
import base64
import hashlib
import json
import os
import re
import shutil
import subprocess
import time

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'com.xallor.app.debug'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--output', type=Path, default=ROOT / 'evidence/local/android-account-http')
    mode=parser.add_mutually_exclusive_group()
    mode.add_argument('--ui', action='store_true', help='Run real Compose account flows, using a fresh dedicated debug vault')
    mode.add_argument('--sync', action='store_true', help='Run production Android encrypted snapshot transport against a real local server')
    mode.add_argument('--runner', action='store_true', help='Run production sync reconciliation on ART with two independent encrypted files and a real server')
    mode.add_argument('--auto', action='store_true', help='Run native UI automatic sync against a real local server')
    mode.add_argument('--conflicts', action='store_true', help='Run native conflict selection and explicit approval against a real local server')
    mode.add_argument('--cloud', action='store_true', help='Run native cloud-copy list/edit/delete/clear controls against a real local server')
    mode.add_argument('--cloud-recovery', action='store_true', help='Run native pending-cloud retry/abandon after controlled lost local ACKs of real server commits')
    mode.add_argument('--profile', action='store_true', help='Explicit public GitHub lookup from a synthetic QR plus real Android/backend sync and draft preservation')
    mode.add_argument('--lock-sync', action='store_true', help='Real system PIN and sync; caller must own a temporary emulator credential')
    mode.add_argument('--recovery-account', action='store_true', help='Actual key-loss backup recovery, account relogin/sync and cold restart; caller owns temporary PIN')
    mode.add_argument('--cloud-key-recovery', action='store_true', help='Actual key-loss cloud-only email/password recovery and cold restart; caller owns temporary PIN')
    mode.add_argument('--selection-recovery', action='store_true', help='Damaged/missing selector recovery through real backup/cloud UI; caller owns temporary PIN')
    parser.add_argument('--reset-test-data', action='store_true')
    args = parser.parse_args()
    secure_recovery = args.recovery_account or args.cloud_key_recovery or args.selection_recovery
    assert args.serial.startswith('emulator-'), 'Use a dedicated emulator, not a physical device'
    assert not (args.ui or args.auto or args.conflicts or args.cloud or args.cloud_recovery or args.profile or args.lock_sync or secure_recovery) or args.reset_test_data, 'UI mode requires explicit --reset-test-data for the dedicated emulator'
    adb = shutil.which('adb')
    java = Path(os.environ['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
    assert adb and java.is_file(), 'Load scripts/dev.ps1 or configure Android/JDK tools'
    output = args.output.resolve(); output.mkdir(parents=True, exist_ok=True)
    runtime = output / f'runtime-{time.time_ns()}'
    runtime.mkdir()

    internal_files = args.ui or args.cloud or args.profile or args.lock_sync or secure_recovery
    fixture_root = 'files' if internal_files else f'/sdcard/Android/data/{PACKAGE}/files'

    def run(*command, timeout=120):
        # Account UI, cloud-copy and profile fixtures use internal app files: neither shell nor run-as can reliably
        # access Android/data on API 30. Other suites retain their existing transport.
        if internal_files and command[0] in ('push', 'pull'):
            direction, source, destination = command
            remote_path = str(destination if direction == 'push' else source)
            assert remote_path.startswith('files/') and '..' not in remote_path.split('/')
            assert re.fullmatch(r'[A-Za-z0-9/_.-]+', remote_path)
            if direction == 'push':
                data = Path(source).read_bytes()
                result = subprocess.run([adb, '-s', args.serial, 'shell', '-T',
                    f"run-as {PACKAGE} sh -c 'base64 -d > {remote_path}'"],
                    input=base64.b64encode(data), capture_output=True, timeout=timeout)
                assert result.returncode == 0, 'Debug fixture transfer failed'
            else:
                encoded = run('shell', '-T', 'run-as', PACKAGE, 'base64', remote_path, timeout=timeout)
                data = base64.b64decode(''.join(encoded.split()), validate=True)
            digest = run('shell', '-T', 'run-as', PACKAGE, 'sha256sum', remote_path).split()[0]
            assert re.fullmatch('[0-9a-f]{64}', digest) and hashlib.sha256(data).hexdigest() == digest, 'Fixture hash differs from device'
            if direction == 'pull':
                target = Path(destination)
                if target.suffix == '.png': assert data.startswith(b'\x89PNG\r\n\x1a\n'), 'Invalid PNG'
                target.write_bytes(data)
                target.with_name(target.name + '.sha256').write_text(digest + '\n', encoding='ascii')
            return ''
        result = subprocess.run([adb, '-s', args.serial, *command], capture_output=True,
                                text=True, encoding='utf-8', errors='replace', timeout=timeout)
        if result.returncode:
            raise RuntimeError(f'ADB {command[:2]} failed: {result.stderr[:400]}')
        return result.stdout

    assert run('shell', 'getprop', 'sys.boot_completed').strip() == '1'
    assert run('shell', 'getprop', 'ro.kernel.qemu').strip() == '1'
    if args.profile or args.lock_sync or secure_recovery:
        assert run('shell', 'id', '-u').strip() == '2000', 'Profile acceptance requires non-root adb'
        events=run('logcat', '-b', 'events', '-d')
        (output/'events-before.log').write_text(events,encoding='utf-8')
        assert not re.search(r'\bam_(anr|crash)\s*:',events), 'Unhealthy Android boot before profile tests'
    apks = [ROOT / 'app/build/outputs/apk/debug/app-debug.apk',
            ROOT / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
    hashes = {apk.name: hashlib.sha256(apk.read_bytes()).hexdigest() for apk in apks}
    (output/'artifacts.json').write_text(json.dumps(hashes,indent=2)+'\n',encoding='utf-8')
    for apk in apks:
        assert 'Success' in run('install', '-r', str(apk)), 'APK installation failed'
    if args.ui or args.auto or args.conflicts or args.cloud or args.cloud_recovery or args.profile or args.lock_sync or secure_recovery:
        assert 'Success' in run('shell', 'pm', 'clear', PACKAGE), 'Dedicated debug data reset failed'
    classpath = (ROOT / 'server/build/device-harness-classpath.txt').read_text(encoding='utf-8')
    port = None
    created_reverse = []
    remote = f'{fixture_root}/account-http-input.json'
    started = time.monotonic()
    with (output / 'server.log').open('w', encoding='utf-8') as log:
        process = subprocess.Popen([str(java), '-Xmx256m', '-cp', classpath,
                                    'com.xallor.server.AndroidAccountHarnessKt', str(runtime)],
                                   stdout=log, stderr=subprocess.STDOUT,
                                   creationflags=subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0)
        try:
            deadline = time.monotonic() + 60
            while time.monotonic() < deadline:
                if process.poll() is not None:
                    raise RuntimeError('Host harness stopped; inspect server.log')
                if (runtime / 'input.json').exists() and 'harness ready' in (output / 'server.log').read_text(encoding='utf-8'):
                    break
                time.sleep(.2)
            else:
                raise RuntimeError('Host harness readiness timeout')
            fixture = json.loads((runtime / 'input.json').read_text(encoding='utf-8'))
            port = fixture['port']
            assert isinstance(port, int) and 0 < port < 65536
            for forwarded in [port, fixture['controlPort']] + ([fixture['heldHeadPort']] if args.lock_sync or args.cloud_key_recovery else []):
                assert isinstance(forwarded, int) and 0 < forwarded < 65536
                assert f'tcp:{forwarded}' not in run('reverse', '--list'), 'Do not replace an existing reverse mapping'
                run('reverse', f'tcp:{forwarded}', f'tcp:{forwarded}'); created_reverse.append(forwarded)
            if internal_files: run('shell', 'run-as', PACKAGE, 'mkdir', '-p', fixture_root)
            else: run('shell', 'mkdir', '-p', fixture_root)
            run('push', str(runtime / 'input.json'), remote)
            test_class = ('com.xallor.app.SelectionRecoveryFlowTest' if args.selection_recovery else
                         'com.xallor.app.CloudKeyRecoveryFlowTest' if args.cloud_key_recovery else
                         'com.xallor.app.KeyRecoveryFlowTest' if args.recovery_account else
                         'com.xallor.app.LockedSyncFlowTest' if args.lock_sync else
                         'com.xallor.app.ProfileFlowTest' if args.profile else
                         'com.xallor.app.CloudRecoveryFlowTest' if args.cloud_recovery else
                         'com.xallor.app.CloudCopyFlowTest' if args.cloud else
                         'com.xallor.app.ConflictUiFlowTest' if args.conflicts else
                         'com.xallor.app.AccountUiFlowTest' if args.ui else
                         'com.xallor.app.AccountAutoSyncFlowTest,com.xallor.app.AutoSyncCancellationTest' if args.auto else
                         'com.xallor.app.SyncRunnerDeviceTest' if args.runner else
                         'com.xallor.app.SyncHttpDeviceTest' if args.sync else 'com.xallor.app.AccountHttpDeviceTest')
            result = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                         test_class, '-e', 'allowPublicGitHub', 'true' if args.profile else 'false',
                         '-e', 'recoveryAccount', 'true' if args.recovery_account else 'false',
                         f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=900 if args.cloud_key_recovery or args.selection_recovery else (420 if args.lock_sync or args.recovery_account else 240))
            (output / 'instrumentation.log').write_text(result, encoding='utf-8')
            if (args.cloud_key_recovery or args.selection_recovery) and not re.search(r'OK \(1 test\)', result):
                try:
                    failed_name = 'selection-recovery-failure.json' if args.selection_recovery else 'cloud-key-recovery-failure.json'
                    run('pull', f'{fixture_root}/test-evidence/{failed_name}', str(output/failed_name))
                except Exception as error:
                    (output/'cloud-key-recovery-collection-error.txt').write_text(type(error).__name__, encoding='utf-8')
            if args.recovery_account and not re.search(r'OK \(1 test\)', result):
                try:
                    run('pull', f'{fixture_root}/test-evidence/key-recovery-failure.json', str(output/'key-recovery-failure.json'))
                except Exception as error:
                    (output/'key-recovery-collection-error.txt').write_text(type(error).__name__, encoding='utf-8')
            if args.lock_sync and not re.search(r'OK \(1 test\)', result):
                try:
                    run('pull', f'{fixture_root}/test-evidence/locked-sync-failure.json', str(output/'locked-sync-failure.json'))
                except Exception as error:
                    (output/'locked-sync-collection-error.txt').write_text(type(error).__name__,encoding='utf-8')
            if args.profile and not re.search(r'OK \(1 test\)', result):
                try:
                    run('pull', f'{fixture_root}/test-evidence/profile-field-failure.json', str(output/'profile-field-failure.json'))
                except Exception as error:
                    (output/'profile-diagnostic-collection-error.txt').write_text(type(error).__name__, encoding='utf-8')
            if args.ui and not re.search(r'OK \(1 test\)', result):
                try:
                    run('pull', f'{fixture_root}/test-evidence/account-ui-failure.json', str(output/'ui-failure.json'))
                except RuntimeError:
                    pass  # The failing assertion may precede any diagnostic file; preserve the original result.
            expected_result = r'OK \(4 tests\)' if args.auto else r'OK \(1 test\)'
            assert re.search(expected_result, result) and 'FAILURES' not in result and 'INSTRUMENTATION_FAILED' not in result
            result_name = 'cloud-copies.json' if args.cloud else ('account-ui.json' if args.ui else ('auto-sync.json' if args.auto else ('sync-runner.json' if args.runner else ('sync-http.json' if args.sync else 'account-http.json'))))
            if args.conflicts: result_name = 'conflict-ui.json'
            if args.cloud_recovery: result_name = 'cloud-recovery.json'
            if args.profile: result_name = 'profile-flow.json'
            if args.lock_sync: result_name = 'locked-sync.json'
            if args.recovery_account: result_name = 'recovery-account.json'
            if args.cloud_key_recovery: result_name = 'cloud-key-recovery.json'
            if args.selection_recovery: result_name = 'selection-recovery.json'
            run('pull', f'{fixture_root}/test-evidence/{result_name}', str(output / 'device.json'))
            assert json.loads((output / 'device.json').read_text(encoding='utf-8'))['passed'] is True
            assert process.poll() is None, 'Host must remain alive through the actual device flow'
            summary = {'tests': 1, 'failures': 0, 'passed': True, 'apkSha256': hashes,
                       'device': args.serial, 'api': run('shell', 'getprop', 'ro.build.version.sdk').strip(),
                       'seconds': round(time.monotonic() - started, 2),
                       'scope': 'Production Android OkHttp/ART crypto -> real local CIO/SQLite. SMTP prepares a temporary test account. Password login, recovery decrypt, password change/revocation, nickname, refresh/logout, pre-cancel. No Compose login UI, secure session persistence, cloud sync, external email/TLS or physical-device claim.'}
            if args.cloud_key_recovery or args.selection_recovery:
                first = json.loads((output/'device.json').read_text())
                if args.selection_recovery:
                    assert first['damagedSelectorBackup'] and first['missingSelectorCloud'] and first['retainedSelectorVerified']
                    assert first['systemPolicyForcedOn'] and first['systemPins'] >= 7
                else:
                    assert first['emailRecovery'] and first['passwordRecovery'] and first['heldRealResponseCancelled'] and first['systemPins'] >= 9
                run('shell', 'am', 'force-stop', PACKAGE)
                resumed = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                    'com.xallor.app.CloudKeyRecoveryResumeTest', '-e', 'recoveryEvidence', result_name,
                    f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=240)
                (output/'resume.log').write_text(resumed, encoding='utf-8')
                if not re.search(r'OK \(1 test\)', resumed):
                    try:
                        run('pull', f'{fixture_root}/test-evidence/cloud-key-recovery-resume-failure.json', str(output/'resume-failure.json'))
                    except Exception as error:
                        (output/'resume-collection-error.txt').write_text(type(error).__name__, encoding='utf-8')
                assert re.search(r'OK \(1 test\)', resumed) and 'FAILURES' not in resumed and 'INSTRUMENTATION_FAILED' not in resumed
                run('pull', f'{fixture_root}/test-evidence/cloud-key-recovery-resume.json', str(output/'resume.json'))
                resume = json.loads((output/'resume.json').read_text())
                assert resume['passed'] and resume['differentProcess'] and resume['systemPin'] and resume['continuedSync'] and resume['duplicateSeedRejected']
                events = run('logcat', '-b', 'events', '-d'); (output/'events-after.log').write_text(events, encoding='utf-8')
                assert not re.search(r'\bam_(anr|crash)\s*:', events)
                assert process.poll() is None
                summary.update(tests=2, seconds=round(time.monotonic()-started, 2), coldProcessAccountRestored=True,
                    scope='One Android with actual Keystore alias loss, native cloud-only email/recovery-key and password recovery, real system PIN creation/verification/reopen. Wrong input, cancel, Home and Activity recreation; account material and full baseline in new directory, sync-off retained then enabled. Actual CIO/SQLite/SMTP fixture, independent peer decryption and local upload; host force-stop and different PID continues sync. Old encrypted files retained. No physical biometric, two-Android, release, public TLS or external email delivery claim.')
                if args.selection_recovery:
                    summary['scope'] = 'One Android with a real unlocked legacy vault and app-lock preference OFF. Corrupt selector refuses legacy fallback, forces system protection and restores independent encrypted backup through real SAF/PIN; cancelled PIN retains exact corrupt selector. Missing established selector restores from real CIO/SQLite cloud through native password UI/PIN. Retained selector records, old encrypted files, account reopen and continued upload verified. Host force-stop then new PID/PIN rejects duplicate seed and uploads a new seed. No mid-restore process kill, power loss, symlink UI repair, physical biometrics, release or two-Android claim.'
            if args.recovery_account:
                run('pull', f'{fixture_root}/test-evidence/key-recovery.json', str(output/'key-recovery.json'))
                recovery = json.loads((output/'key-recovery.json').read_text())
                assert recovery['passed'] and recovery['systemPins'] >= 5
                run('shell', 'am', 'force-stop', PACKAGE)
                resumed = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                    'com.xallor.app.RecoveryAccountResumeTest', f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=240)
                (output/'resume.log').write_text(resumed, encoding='utf-8')
                assert re.search(r'OK \(1 test\)', resumed) and 'FAILURES' not in resumed and 'INSTRUMENTATION_FAILED' not in resumed
                run('pull', f'{fixture_root}/test-evidence/recovery-account-resume.json', str(output/'resume.json'))
                resume = json.loads((output/'resume.json').read_text())
                assert resume['passed'] and resume['differentProcess'] and resume['systemPin'] and resume['newTokenUploaded']
                events=run('logcat','-b','events','-d');(output/'events-after.log').write_text(events,encoding='utf-8')
                assert not re.search(r'\bam_(anr|crash)\s*:',events)
                assert process.poll() is None
                summary.update(tests=2, seconds=round(time.monotonic()-started,2), coldProcessAccountRestored=True,
                    scope='One Android with actual system PIN, original native password login/upload, actual Keystore alias loss and real SAF backup recovery. New vault starts logged out, native relogin automatically merges cloud/local tokens; encrypted account and cloud mutation records verified under new directory, old files unchanged. Cloud edit with sync off then reenable downloads edit. Host force-stop, different PID authenticates and uploads another token to real CIO/SQLite. Independent HTTP peer decrypts actual snapshots. No cloud-only recovery, physical invalidation/biometrics, two Androids, external SMTP/TLS or release claim.')
            if args.lock_sync:
                summary['scope']='One Android, actual system PIN and native add/password login/automatic sync to real CIO/SQLite. Test-only loopback proxy holds one real head response, Home closes session, late release plus real peer edit leaves ciphertext unchanged and no new sync request across 32 seconds; cancelled PIN keeps session closed, successful PIN restores identity and automatically merges/uploads. Peer runs inside instrumentation, not a second Android. No physical biometric, process death, public TLS or actual mail delivery claim.'
                events=run('logcat','-b','events','-d');(output/'events-after.log').write_text(events,encoding='utf-8')
                assert not re.search(r'\bam_(anr|crash)\s*:',events)
            if args.profile:
                events=run('logcat', '-b', 'events', '-d')
                (output/'events-after.log').write_text(events,encoding='utf-8')
                assert not re.search(r'\bam_(anr|crash)\s*:',events), 'Android ANR/crash invalidates profile acceptance'
                summary['scope']='One installed Android: actual UI login, synthetic QR raster decode at analyzer boundary, production live public GitHub octocat lookup and encrypted automatic sync to real CIO/SQLite. Controlled peer cloud metadata change verifies draft/alias/search/URI behavior. No physical camera, real GitHub rename, app-lock-on, two-device or no-extension device claim.'
                run('pull', f'{fixture_root}/test-evidence/profile-flow.png',str(output/'profile-flow.png'))
            if args.conflicts:
                summary['scope'] = 'Actual Compose conflict and duplicate choices -> Keystore/encrypted journal -> production scheduler and real CIO/SQLite. Saved choices survive Activity recreation; no upload before explicit approval; remote revision invalidates approval; keep-both and one-survivor converge. One Android, HTTP peer inside instrumentation; no two-device, process-death or system-lock combination claim.'
                run('pull', f'{fixture_root}/test-evidence/conflict-choices.png', str(output/'conflict-choices.png'))
            if args.cloud:
                summary['scope'] = 'Actual Compose cloud-copy list/edit/delete/clear with sync disabled -> encrypted staged mutation -> production HTTP/CIO/SQLite. Cloud icon choice survives closing/reloading the real remote list. Compare both local token IDs, issuers, account names and icon IDs after each action; enabling sync after clear requires reset and preserves local data through Activity recreation. Old session rejected, actual password reauthentication alone does not recreate; explicit confirmation restores two local tokens to cloud. One Android, no two-device, process-death, unknown-ACK UI recovery or physical-device claim.'
                run('pull', f'{fixture_root}/test-evidence/cloud-copies.png', str(output/'cloud-copies.png'))
                run('pull', f'{fixture_root}/test-evidence/sync-reset.png', str(output/'sync-reset.png'))
            if args.cloud_recovery:
                summary['scope'] = 'Controlled lost-local-ACK boundary after real HTTP writes and clears: seed production encrypted pending record, commit on real CIO/SQLite, deliberately omit local acknowledgment. Actual Compose retry reuses operation and server receipt without another revision; Activity recreation preserves pending; a fresh login retries an unsent original request with sync OFF; logout hides pending metadata and same-account login recovers it; stale clear is rejected and explicitly abandoned without undoing server commit. One Android; no network-disconnect, process-death, two-device or system-lock combination claim.'
                summary['controlledBoundaryTests'] = 1
                run('pull', f'{fixture_root}/test-evidence/cloud-pending.png', str(output/'cloud-pending.png'))
            if args.sync:
                summary['scope'] = 'Installed Android production client and ART crypto to real CIO/SQLite: encrypted snapshot over 16 KiB, CAS, duplicate retry, clear generation/family rejection, reauthentication and explicit recreation. No auto-sync scheduling, merge UI, two-device or public TLS claim.'
            if args.runner:
                summary['scope'] = 'Installed production SyncRunner/AccountSyncRemote on ART with two independent encrypted journals and real CIO/SQLite: unknown-ACK queue reopen/replay, second-session authorization, merge/download convergence, persisted keep-both conflict selection/reopen/explicit approval and zero new request while disabled. ONE Android device, file reopen in same process; no Compose scheduling/conflict UI, Keystore or two-device E2E claim.'
            if args.auto:
                summary['tests'] = 4
                summary['lifecycleBoundaryTests'] = 3
                summary['scope'] = 'Actual Compose add/login/sync toggle/logout -> production account scheduler/Keystore/encrypted journal -> real CIO/SQLite. Automatic upload, no sync HTTP requests beyond a poll interval while off (server counter), automatic remote edit refresh in home. One Android device; peer is a production HTTP client in instrumentation. No two-Android-device, app-lock-on or process-death claim.'
                summary['scope'] += ' Three separate lifecycle boundary tests: delayed response cancellation on sync-off/close, and synthetic local access expiry followed by real refresh and account action.'
            if args.ui:
                run('shell', 'am', 'force-stop', PACKAGE)
                resumed = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                              'com.xallor.app.AccountResumeFlowTest,com.xallor.app.AccountControllerLifecycleTest',
                              f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=180)
                (output / 'lifecycle.log').write_text(resumed, encoding='utf-8')
                assert re.search(r'OK \(3 tests\)', resumed) and 'FAILURES' not in resumed and 'INSTRUMENTATION_FAILED' not in resumed
                run('pull', f'{fixture_root}/test-evidence/account-resume.json', str(output/'resume.json'))
                assert json.loads((output/'resume.json').read_text(encoding='utf-8'))['differentProcess'] is True
                summary['tests'] = 4
                summary['seconds'] = round(time.monotonic() - started, 2)
                summary['coldProcessAccountRestored'] = True
                summary['lifecycleBoundaryTests'] = 2
                summary['scope'] = 'Actual Compose password login, registration, SMTP code login, recovery unlock, encrypted account persistence, nickname, sync preference and logout to real CIO/SQLite. Application lock OFF. No cloud sync, physical biometrics or external email claim.'
                summary['scope'] += ' New-process account/root recovery verified. Separate lifecycle tests delay a transport response and corrupt a dedicated encrypted account file; these boundary tests are not business E2E.'
                for image in ('account-login.png','account-details.png'):
                    run('pull', f'{fixture_root}/test-evidence/{image}', str(output/image))
        finally:
            try:
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        process.kill(); process.wait(timeout=10)
            finally:
                try:
                    for forwarded in created_reverse:
                        run('reverse', '--remove', f'tcp:{forwarded}')
                finally:
                    try:
                        if internal_files: run('shell', 'run-as', PACKAGE, 'rm', '-f', remote)
                        else: run('shell', 'rm', '-f', remote)
                    finally:
                        (runtime / 'input.json').unlink(missing_ok=True)
                        if secure_recovery:
                            remaining = run('reverse', '--list')
                            cleanup = dict(harnessStopped=process.poll() is not None,
                                reverseRemoved=all(f'tcp:{forwarded}' not in remaining for forwarded in created_reverse))
                            (output/'backend-cleanup.json').write_text(json.dumps(cleanup, indent=2)+'\n', encoding='utf-8')
                            assert all(cleanup.values())
    summary['harnessStopped'] = process.poll() is not None
    remaining=run('reverse', '--list')
    summary['reverseRemoved'] = all(f'tcp:{forwarded}' not in remaining for forwarded in created_reverse)
    assert summary['harnessStopped'] and summary['reverseRemoved']
    (output / 'summary.json').write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
