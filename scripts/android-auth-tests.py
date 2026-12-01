"""Real system-credential flow on a dedicated emulator; owns and removes its temporary PIN."""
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
from android_credentials import TestCredentialLease, UiCredentialLease
from pin_setup_proof import verify_pin_setup

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com.xallor.app.debug"
TEST_PIN = "123456"  # Public fixture, never a user credential.


def verify_locked_undo_window(report):
    """Reject unmeasured/expired App-entry execution being credited to application lock."""
    if not isinstance(report,dict) or report.get('passed') is not True or report.get('phase')!='complete' or type(report.get('windowProofVersion')) is not int or report['windowProofVersion']!=2:
        raise ValueError('Locked undo proof missing or incomplete')
    _verify_app_entry_boundary(report, ('liveCopyPositive','lockedCopyDenied','lockedUndoDenied','expiredNoopCompleted'))
    names=('systemPins','originalStartedElapsed','lockedCallbacksStartedElapsed','lockedCallbacksEndedElapsed','observedAfterDeadlineElapsed')
    if any(type(report.get(name)) is not int or report[name]<0 for name in names):
        raise ValueError('Locked undo proof requires nonnegative integer measurements')
    start=report['originalStartedElapsed'];before=report['lockedCallbacksStartedElapsed'];after=report['lockedCallbacksEndedElapsed']
    if report['systemPins']<2 or not (start<=before<=after<start+10000<=report['observedAfterDeadlineElapsed']):
        raise ValueError('Locked undo execution/observation did not bracket the original deadline')


def verify_undo_return_window(report):
    """Two actual PIN returns: a valid UI undo, then natural original-window expiry."""
    if not isinstance(report,dict) or report.get('passed') is not True or report.get('phase')!='complete' or type(report.get('windowProofVersion')) is not int or report['windowProofVersion']!=2:
        raise ValueError('Returned undo proof missing or incomplete')
    _verify_app_entry_boundary(report, ('liveUndoPositive','naturalExpiryObserved','expiredNoopCompleted'))
    names=('systemPins','startedA','lockedA','returnedA','clickBefore','clickAfter','restoredAt','startedB','lockedB','returnedB','undoGoneB','naturalFinalB','expiredCallBefore','expiredCallAfter','finalObserved')
    if any(type(report.get(name)) is not int or report[name]<0 for name in names):
        raise ValueError('Returned undo proof requires nonnegative integer measurements')
    r=report
    if r['systemPins']<3 or not (r['startedA']<=r['lockedA']<=r['returnedA']<=r['clickBefore']<=r['clickAfter']<r['startedA']+10000):
        raise ValueError('UI undo did not occur within its original window')
    if not (r['clickAfter']<=r['restoredAt']<=r['startedB']<=r['lockedB']<=r['returnedB']<r['startedB']+10000<=r['undoGoneB']<=r['naturalFinalB']<=r['expiredCallBefore']<=r['expiredCallAfter']<=r['finalObserved']) or r['startedB']<=r['startedA']:
        raise ValueError('Second PIN return/expiry did not retain its original ordering')
    if r['naturalFinalB']>r['startedB']+12500:
        raise ValueError('Natural Undo UI expiry exceeded its observation budget')


def _verify_app_entry_boundary(report, flags):
    if report.get('guardBoundary')!='live-app-entry' or report.get('detachedReplayUsed') is not False or any(report.get(name) is not True for name in flags):
        raise ValueError('Actual App entry boundary proof missing or incomplete')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--reset-test-data", action="store_true")
    parser.add_argument("--setup-pin", action="store_true", help="Create PIN through real Settings UI during recovery, return and restore")
    parser.add_argument("--recovery", action="store_true", help="Real device-key loss, backup recovery and independent-process unlock")
    parser.add_argument("--undo", action="store_true", help="Real PIN, locked undo expiry/App-entry rejection and new-process final deletion")
    parser.add_argument("--undo-window", action="store_true", help="Real PIN return and valid UI Undo within original ten seconds, followed by original expiry")
    parser.add_argument("--output", type=Path, default=ROOT / "evidence/local/android-auth")
    args = parser.parse_args()
    assert sum((args.recovery,args.undo,args.undo_window,args.setup_pin))<=1, 'Choose one credential scenario'
    if not args.serial.startswith("emulator-") or not args.reset_test_data:
        parser.error("Use a dedicated emulator and --reset-test-data; physical devices are refused.")
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    adb = shutil.which("adb") or str(Path(sdk or "") / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb"))
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    assert not any(output.iterdir()), 'Use an empty evidence directory'

    def run(*command, timeout=120):
        result = subprocess.run([adb, "-s", args.serial, *command], capture_output=True,
                                text=True, encoding="utf-8", errors="replace", timeout=timeout)
        if result.returncode:
            raise RuntimeError(f"ADB {command[:2]} failed: {result.stderr[:400]}")
        return result.stdout

    if run("shell", "getprop", "ro.kernel.qemu").strip() != "1":
        raise RuntimeError("Target is not an emulator")
    if run("shell", "getprop", "sys.boot_completed").strip() != "1":
        raise RuntimeError("Emulator has not booted")
    if run("shell", "id", "-u").strip() != '2000':
        raise RuntimeError('Acceptance requires non-root adb')

    def health(name):
        events = run('logcat', '-b', 'events', '-d')
        (output/name).write_text(events, encoding='utf-8')
        assert not re.search(r'\bam_(anr|crash)\s*:', events), 'Android ANR/crash invalidates acceptance'

    def collect(name):
        # Explicit public fixture names only; private app data is never inventoried.
        remote = 'files/test-evidence/' + name
        data = base64.b64decode(''.join(run('shell', '-T', 'run-as', PACKAGE, 'base64', remote).split()), validate=True)
        digest = run('shell', '-T', 'run-as', PACKAGE, 'sha256sum', remote).split()[0]
        assert re.fullmatch(r'[a-f0-9]{64}', digest) and hashlib.sha256(data).hexdigest() == digest
        (output/name).write_bytes(data)
        (output/(name+'.sha256')).write_text(digest+'\n', encoding='ascii')

    lease = UiCredentialLease(run, TEST_PIN) if args.setup_pin else TestCredentialLease(run, TEST_PIN)
    fixture_reset = False
    started = time.monotonic()
    summary = {"device": args.serial, "passed": False, "testPinRemoved": False, 'lockScreenControlsRestored': False,
               "scope": "Real system PIN and auth-per-use AndroidKeyStore, Home/prompt cancellation, camera permission preserves partial import but Home clears it, export reauthentication and SAF return. Public partial migration fixture injected after scan entry. No physical biometric, official camera scan or backend claim."}
    if args.recovery:
        summary['scope'] = 'No-credential prerequisite on real Keyguard with an encrypted old-vault fixture and missing wrapper: blocks UI and late confirmation before allocation, independently rejects wrapper creation, opens actual security settings and clears preview on return. Then actual AndroidKeyStore alias loss, independent public BackupService encrypted fixture through real DocumentsUI, wrong password, Home preview clearing, cancelled new-key authentication, new protected vault selection and new Activity. Host force-stop then a different-process system PIN unlock. Old ciphertext retained. No live credential enrollment during recovery, physical key invalidation, backup export UI, cloud/account recovery, power loss or all lifecycle combinations claim.'
    if args.undo:
        summary['scope'] = 'Real PIN and production deletion, Home locks/closes the pending snapshot; actual App copy/undo entry points while locked cannot restore or resolve a code after a live positive control. Detached Foundation actions are not replayed. Original real ten seconds expire while away; cancelled authentication preserves ciphertext; completed expired undo is a no-restoration operation. Unlock and host force-stop/new PID keep the deletion final. Read-only test reflection observes the actual loaded document, not an independent crypto oracle. No within-window unlock, process kill during write, cloud or physical-device claim.'
    if args.undo_window:
        summary['scope'] = 'Real UI/PIN return within the production ten-second undo window, exact public credential/identity restoration; second PIN return keeps the original timestamp, natural UI expiry and cleanup observed before a completed expired App undo no-op; true new-process protected deletion persistence. Detached Foundation actions are not replayed. Read-only reflection observes loaded production state. No duration override, business retry, write-in-flight kill, cloud, physical-device or independent crypto-oracle claim.'
    try:
        health('events-before.log')
        if args.setup_pin:
            lease.prepare_ui()
            summary["originalLockScreenDisabled"] = lease.original_disabled
            summary["scope"] = "Actual no-credential recovery prerequisite, Settings UI creates public PIN, same Activity returns and rechecks Keyguard, real SAF and auth-per-use replacement, complete encrypted read and different-process PIN/full-data reread. No backend, cloud, biometric, physical device or full T10 claim."
        elif not args.recovery:
            lease.acquire()
            summary['originalLockScreenDisabled'] = lease.original_disabled
        summary["api"] = run("shell", "getprop", "ro.build.version.sdk").strip()
        apks = [ROOT / "app/build/outputs/apk/debug/app-debug.apk",
                ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"]
        summary["apkSha256"] = {apk.name: hashlib.sha256(apk.read_bytes()).hexdigest() for apk in apks}
        for apk in apks:
            if "Success" not in run("install", "-r", str(apk)):
                raise RuntimeError("APK installation failed")
        if "Success" not in run("shell", "pm", "clear", PACKAGE):
            raise RuntimeError("Test data reset failed")
        fixture_reset = True
        run("shell", "pm", "revoke", PACKAGE, "android.permission.CAMERA")
        if args.recovery:
            prerequisite = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                'com.xallor.app.KeyRecoveryPrerequisiteTest', f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=180)
            (output/'prerequisite.log').write_text(prerequisite, encoding='utf-8')
            health('events-after-prerequisite.log')
            assert re.search(r'OK \(1 test\)', prerequisite) and 'FAILURES' not in prerequisite and 'INSTRUMENTATION_FAILED' not in prerequisite
            collect('key-recovery-prerequisite.json')
            preflight = json.loads((output/'key-recovery-prerequisite.json').read_text())
            assert preflight['passed'] and not preflight['systemSecure'] and preflight['noGenerationAllocated']
            assert preflight['lateConfirmBlocked'] and preflight['wrapperIndependentlyRejected']
            run('shell', 'am', 'force-stop', PACKAGE)
            lease.acquire()
            summary['originalLockScreenDisabled'] = lease.original_disabled
            assert 'Success' in run('shell', 'pm', 'clear', PACKAGE)
        setup_options = ["-e", "setupPinReturn", "true", "-e", "publicPinSetupFixture", "fresh-reset"] if args.setup_pin else []
        log = run("shell", "am", "instrument", "-w", "-r", *setup_options, "-e", "class",
                  "com.xallor.app.KeyRecoveryPrerequisiteTest" if args.setup_pin else "com.xallor.app.LockedUndoWindowFlowTest" if args.undo_window else "com.xallor.app.LockedUndoFlowTest" if args.undo else "com.xallor.app.KeyRecoveryFlowTest" if args.recovery else "com.xallor.app.SystemCredentialFlowTest",
                  f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner", timeout=420)
        (output / "instrumentation.log").write_text(log, encoding="utf-8")
        health('events-after-tests.log')
        match = re.search(r"OK \((\d+) tests?\)", log)
        if not match or int(match[1]) != 1 or "FAILURES" in log or "INSTRUMENTATION_FAILED" in log:
            print(log[-4000:], flush=True)
            raise RuntimeError(f"System credential test failed; inspect {output / 'instrumentation.log'}")
        if args.setup_pin:
            collect('key-recovery-pin-setup.json')
            evidence = json.loads((output/'key-recovery-pin-setup.json').read_text(encoding='utf-8'))
            run('shell', 'am', 'force-stop', PACKAGE)
            resumed = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                'com.xallor.app.KeyRecoveryPinSetupResumeTest', f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=180)
            (output/'resume.log').write_text(resumed, encoding='utf-8')
            assert re.search(r'OK \(1 test\)', resumed) and 'FAILURES' not in resumed and 'INSTRUMENTATION_FAILED' not in resumed
            collect('key-recovery-pin-setup-resume.json')
            resumed_evidence = json.loads((output/'key-recovery-pin-setup-resume.json').read_text(encoding='utf-8'))
            verify_pin_setup(evidence, resumed_evidence)
            health('events-after-resume.log')
            summary.update(passed=True, tests=2, failures=0, differentProcessRecovery=True, settingsUiPinCreation=True)
        elif args.undo or args.undo_window:
            stem='locked-undo-window' if args.undo_window else 'locked-undo'
            collect(stem+'.json')
            evidence = json.loads((output/(stem+'.json')).read_text(encoding='utf-8'))
            (verify_undo_return_window if args.undo_window else verify_locked_undo_window)(evidence)
            run('shell', 'am', 'force-stop', PACKAGE)
            resumed = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                'com.xallor.app.LockedUndoWindowResumeTest' if args.undo_window else 'com.xallor.app.LockedUndoResumeTest', f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=180)
            (output/'resume.log').write_text(resumed,encoding='utf-8')
            assert re.search(r'OK \(1 test\)',resumed) and 'FAILURES' not in resumed and 'INSTRUMENTATION_FAILED' not in resumed
            collect(stem+'-resume.json')
            resumed_evidence=json.loads((output/(stem+'-resume.json')).read_text(encoding='utf-8'))
            assert resumed_evidence['passed'] is True and resumed_evidence['systemPins']==1 and resumed_evidence['pid']!=resumed_evidence['previousPid']
            health('events-after-resume.log')
            summary.update(passed=True,tests=2,failures=0,differentProcessRecovery=True,originalWindowExpired=True)
        elif args.recovery:
            collect('key-recovery.json')
            evidence = json.loads((output/'key-recovery.json').read_text())
            assert evidence['passed'] and evidence['systemPins'] >= 5
            run('shell', 'am', 'force-stop', PACKAGE)
            resumed = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                'com.xallor.app.KeyRecoveryResumeTest', f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=180)
            (output/'resume.log').write_text(resumed, encoding='utf-8')
            assert re.search(r'OK \(1 test\)', resumed) and 'FAILURES' not in resumed and 'INSTRUMENTATION_FAILED' not in resumed
            collect('key-recovery-resume.json')
            resumed_evidence = json.loads((output/'key-recovery-resume.json').read_text())
            assert resumed_evidence['passed'] and resumed_evidence['differentProcess'] and resumed_evidence['systemPin']
            health('events-after-resume.log')
            summary.update(passed=True, tests=3, failures=0, differentProcessRecovery=True, missingScreenLockPreflight=True)
        else:
            collect('credential-flow.json')
            evidence = json.loads((output/'credential-flow.json').read_text())
            assert evidence['passed'] and evidence['successfulSystemAuthentications'] >= 7
            assert evidence['checkpoints'] == ['createdProtectedVault', 'cancelPreservesCiphertext',
                'leaveDuringPrompt', 'permissionPreservesPendingImport', 'homeClearsPendingImport',
                'cancelExport', 'returnFromDocumentsRequiresAuthentication', 'disabledLockRewrappedSameVault']
            summary.update(passed=True, tests=1, failures=0)
    except BaseException as error:
        summary['failure'] = type(error).__name__
        diagnostics = ('credential-flow.json', 'credential-failure.xml', 'credential-window.xml',
                       'credential-activity.txt', 'after-pin-window.xml', 'after-credential.xml') if fixture_reset else ()
        if args.setup_pin: diagnostics = ("key-recovery-pin-setup.json", "key-recovery-pin-setup-resume.json", "key-recovery-pin-setup-window.xml") if fixture_reset else ()
        if args.recovery: diagnostics = ('key-recovery-prerequisite.json', 'key-recovery-failure.json', 'key-recovery.json', 'key-recovery-resume.json') if fixture_reset else ()
        if args.undo: diagnostics = ('locked-undo.json','locked-undo-resume.json') if fixture_reset else ()
        if args.undo_window: diagnostics = ('locked-undo-window.json','locked-undo-window-resume.json') if fixture_reset else ()
        for name in diagnostics:
            try:
                collect(name)
            except Exception as collection_error:
                (output/(name+'.collection-error')).write_text(type(collection_error).__name__, encoding='utf-8')
        raise
    finally:
        errors = []
        if lease.owned or args.setup_pin and lease.armed:
            try:
                run('shell', 'am', 'force-stop', PACKAGE)
            except Exception as error:
                errors.append('force-stop: '+type(error).__name__)
        # A force-stop failure must not prevent removal of the PIN this runner owns.
        try:
            lease.restore()
        except Exception as error:
            errors.append('credential cleanup: '+type(error).__name__)
        summary['testPinRemoved'] = lease.removed
        summary['lockScreenControlsRestored'] = lease.controls_restored
        summary['cleanupErrors'] = errors
        if errors or not (lease.removed and lease.controls_restored):
            summary['passed'] = False
        summary["seconds"] = round(time.monotonic() - started, 2)
        (output / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps(summary, ensure_ascii=False, indent=2))
    assert summary['passed'], 'Credential cleanup did not pass; inspect summary.json'


if __name__ == "__main__":
    main()
