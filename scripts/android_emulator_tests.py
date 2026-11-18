"""Cold-boot one dedicated AVD for an explicit Android acceptance suite.

Requires already-built APKs. Account/profile modes also need server deviceHarnessClasspath;
its child harness owns temporary server/reverse mappings. Owns only its emulator and
never clears system events. Local/manual/copy/about modes do not start a backend.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
from android_adb import IsolatedAdb
from android_boot import wait_for_boot
from android_offline import OfflineNetwork
from android_clipboard import ClipboardSharing
from android_ime import ImeVisibilityLease
from android_test_resources import OwnedEmulator
from android_account_audit import exit_observation

ROOT = Path(__file__).resolve().parents[1]

def await_host_clear(timeout=35, interval=.2, observe=None,
                     clock=time.monotonic, sleep=time.sleep):
    """Wait briefly for an owned emulator's graceful process teardown.

    Observation only: this helper never signals a process. A transient launcher
    or qemu wrapper during its bounded shutdown window is not enough to fail a
    run; a remaining process after the deadline still fails acceptance.
    """
    if observe is None:
        observe=exit_observation
    if timeout < 0 or interval < 0:
        raise ValueError('Invalid host observation bounds')
    deadline=clock()+timeout
    latest=observe()
    while latest.get('passed') is not True and clock() < deadline:
        remaining=deadline-clock()
        sleep(min(interval,max(0,remaining)))
        latest=observe()
    return latest


def main(default_suite='local'):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--avd', required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--reset-test-data', action='store_true', required=True)
    parser.add_argument('--offline', action='store_true', help='Disable radios for the complete local suite, check no default network, then restore controls')
    parser.add_argument('--show-ime-with-hardware-keyboard',action='store_true',help='Temporarily enable on-screen IME even if the guest reports a hardware keyboard, then restore the original setting')
    parser.add_argument('--suite', choices=('local', 'manual', 'copy', 'backup-invalid', 'about', 'profile', 'profile-lock', 'http-close', 'qr-expiry', 'clipboard-process', 'locked-undo', 'locked-undo-window', 'delete-inflight', 'delete-cut', 'ime', 'ime-flow', 'account-ui', 'auto-sync', 'brand', 'cloud-ui', 'groups', 'layout', 'large-vault', 'read-failure', 'network', 'architecture', 'release', 'release-lock', 'release-backup', 'auth', 'lock-sync', 'key-recovery', 'key-recovery-pin-setup', 'recovery-account', 'cloud-key-recovery', 'selection-recovery'), default=default_suite)
    parser.add_argument('--allow-public-github',action='store_true',help='Explicit opt-in to public unauthenticated GitHub HTTPS for profile-lock')
    parser.add_argument('--deletion-case',choices=('before-lock','after-lock'),default='before-lock')
    parser.add_argument('--deletion-cut',choices=('before','after'),default='before')
    parser.add_argument('--layout-case', help='One explicit width-theme-scale layout case; omitted runs the full matrix')
    parser.add_argument('--layout-scope', choices=('home','pages'), default='pages')
    parser.add_argument('--layout-height',type=int,choices=(480,800),default=800)
    parser.add_argument('--app-apk', type=Path, help='Explicit APK for regression comparison; required test-signed release for the release suite')
    parser.add_argument('--detail-input-mode', choices=('settled', 'immediate'), default='settled',
                        help='Detail-edit tests: wait for actual IME or preserve original immediate actions')
    parser.add_argument('--gpu', choices=('swiftshader', 'host'), default='swiftshader')
    parser.add_argument('--memory', type=int, choices=(1024, 1536, 2048), default=2048)
    parser.add_argument('--cores', type=int, choices=(1, 2, 4), default=4)
    parser.add_argument('--visible', action='store_true', help='Show the emulator for controlled GUI-versus-headless diagnostics')
    parser.add_argument('--clipboard-sharing', choices=('preserve','isolate'), default='preserve', help='Windows visible-emulator comparison; isolate restores the existing host Qt preference')
    args = parser.parse_args()
    assert args.suite not in ('profile-lock','http-close') or args.allow_public_github,'Live public suites require --allow-public-github'
    assert not args.offline or args.suite == 'local', 'Radio isolation only supports the local suite'
    assert args.suite not in ('release','release-lock','release-backup') or args.app_apk, 'Release suite requires an explicit locally test-signed APK'
    assert args.clipboard_sharing!='isolate' or args.visible,'Clipboard isolation is only for explicit visible-emulator diagnostics'
    assert re.fullmatch(r'xallor_[a-zA-Z0-9_]+', args.avd), 'Dedicated xallor_ AVD only'
    adb = shutil.which('adb')
    emulator = Path(os.environ['ANDROID_HOME'])/'emulator'/('emulator.exe' if os.name == 'nt' else 'emulator')
    flags = subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0
    assert adb and emulator.is_file()
    output = args.output.resolve(); output.mkdir(parents=True, exist_ok=True)
    assert not any(output.iterdir()), 'Use an empty evidence directory'
    server = IsolatedAdb(adb, output)
    try:
        with ClipboardSharing(output/'clipboard-sharing.json',args.clipboard_sharing=='isolate'):
            with server:
                run_suite(args, adb, emulator, output, flags)
    finally:
        path = output/'receipt.json'
        receipt = json.loads(path.read_text()) if path.exists() else {'passed': False, 'failure': 'Before emulator run; inspect adb-server.log'}
        receipt.update(adbServerPort=server.port,
            adbServerPid=server.process.pid if server.process else None,
            adbServerStopped=server.process is None or server.process.poll() is not None)
        sharing_path=output/'clipboard-sharing.json'
        if sharing_path.exists():
            receipt['clipboardSharing']=json.loads(sharing_path.read_text(encoding='utf-8'))
            if not receipt['clipboardSharing']['restored']:receipt['passed']=False
        if not receipt['adbServerStopped']:
            receipt['passed'] = False
            receipt.setdefault('failure', 'Owned ADB server did not stop')
        path.write_text(json.dumps(receipt, indent=2)+'\n', encoding='utf-8')
        print(json.dumps(receipt, indent=2), flush=True)


def run_suite(args, adb, emulator, output, flags):

    def command(*items, timeout=30, check=True):
        result = subprocess.run([str(x) for x in items], capture_output=True, text=True,
                                encoding='utf-8', errors='replace', timeout=timeout, creationflags=flags)
        if check and result.returncode: raise RuntimeError(f'Command failed: {items[:3]}')
        return result.stdout

    assert args.avd in command(emulator, '-list-avds').splitlines()
    assert 'emulator-5554' not in command(adb, 'devices'), 'Port is already occupied'
    serial = 'emulator-5554'
    def device(*items, **kwargs): return command(adb, '-s', serial, *items, **kwargs)
    started = time.monotonic()
    process = None
    owner = None
    tree = None
    offline = None
    ime = None
    receipt = {'passed': False, 'avd': args.avd, 'gpu': args.gpu, 'memoryMiB': args.memory, 'cores': args.cores, 'suite': args.suite,'windowVisible':args.visible,
               'physicalCameraVerified': False, 'realGitHubRenameVerified': False}
    try:
        receipt['hostBefore'] = exit_observation()
        if not receipt['hostBefore']['passed']:
            raise RuntimeError('Emulator host is not isolated')
        with (output/'emulator.log').open('w', encoding='utf-8') as log:
            owner = OwnedEmulator()
            try:
                tree = owner.start([str(emulator), '-avd', args.avd, '-port', '5554',
                    *([] if args.visible else ['-no-window']), '-no-audio', '-no-boot-anim', '-no-snapshot', '-gpu', args.gpu,
                    '-memory', str(args.memory), '-cores', str(args.cores), '-skin', '540x1200'], log, flags)
            except BaseException:
                process = owner.process
                raise
            process = owner.process
            with (output/'boot-observations.log').open('w', encoding='utf-8') as observations:
                wait_for_boot(tree,
                    lambda timeout: device('shell', 'getprop', 'sys.boot_completed', timeout=timeout, check=False),
                    note=lambda message: (observations.write(message+'\n'), observations.flush()))
            assert args.avd in device('emu', 'avd', 'name').splitlines()
            assert device('shell', 'id', '-u').strip()=='2000', 'Requires non-root adb'
            receipt['api'] = device('shell', 'getprop', 'ro.build.version.sdk').strip()
            receipt['buildFingerprint'] = device('shell', 'getprop', 'ro.build.fingerprint').strip()
            receipt['adbUid'] = device('shell', 'id', '-u').strip()
            memory = device('shell', 'cat', '/proc/meminfo')
            receipt['guestMemTotalKiB'] = int(re.search(r'^MemTotal:\s+(\d+)', memory, re.M)[1])
            events = device('logcat', '-b', 'events', '-d')
            (output/'startup-events.log').write_text(events, encoding='utf-8')
            assert not re.search(r'\bam_(anr|crash)\s*:', events), 'Unhealthy boot before APK installation'
            device('shell', 'wm', 'density', '210')
            if args.suite in ('release','release-lock','release-backup'):
                # Before creating any test PIN, establish an awake, unsecured UI.
                # A pre-existing credential is refused rather than dismissed.
                verified=device('shell','locksettings','verify')
                assert 'Lock credential verified successfully' in verified, 'Release suite requires an empty original credential'
                device('shell','input','keyevent','KEYCODE_WAKEUP')
                device('shell','wm','dismiss-keyguard')
                receipt['unsecuredScreenPreparedBeforeCredential']=True
            if args.show_ime_with_hardware_keyboard:
                ime=ImeVisibilityLease(device,output/'ime-policy.json')
                ime.enable()
            if args.offline:
                offline = OfflineNetwork(device, output)
                offline.disable()
            child = ['scripts/android-account-http-tests.py', '--profile'] if args.suite=='profile' else ['scripts/android-device-tests.py', '--suite', args.suite]
            if args.suite == 'qr-expiry': child = ['scripts/android-qr-expiry-tests.py']
            if args.suite == 'clipboard-process': child = ['scripts/android-clipboard-process-tests.py']
            if args.suite == 'release': child = ['scripts/android-release-tests.py']
            if args.suite == 'release-lock': child = ['scripts/android-release-tests.py','--protected']
            if args.suite == 'release-backup': child = ['scripts/android-release-tests.py','--backup']
            if args.suite == 'auth': child = ['scripts/android-auth-tests.py']
            if args.suite == 'locked-undo': child = ['scripts/android-auth-tests.py', '--undo']
            if args.suite == 'locked-undo-window': child = ['scripts/android-auth-tests.py', '--undo-window']
            if args.suite == 'delete-inflight': child = ['scripts/android-delete-inflight-tests.py', '--case',args.deletion_case]
            if args.suite == 'delete-cut': child = ['scripts/android-delete-crash-tests.py', '--cut',args.deletion_cut]
            if args.suite == 'profile-lock': child = ['scripts/android-profile-lock-tests.py', '--allow-public-github']
            if args.suite == 'key-recovery-pin-setup': child = ['scripts/android-auth-tests.py', '--setup-pin']
            if args.suite == 'key-recovery': child = ['scripts/android-auth-tests.py', '--recovery']
            elif args.suite == 'recovery-account': child = ['scripts/android-lock-sync-tests.py', '--recovery-account']
            elif args.suite == 'cloud-key-recovery': child = ['scripts/android-lock-sync-tests.py', '--cloud-key-recovery']
            elif args.suite == 'selection-recovery': child = ['scripts/android-lock-sync-tests.py', '--selection-recovery']
            if args.suite == 'lock-sync': child = ['scripts/android-lock-sync-tests.py']
            if args.suite == 'cloud-ui': child = ['scripts/android-account-http-tests.py', '--cloud']
            if args.suite == 'account-ui': child = ['scripts/android-account-http-tests.py', '--ui']
            if args.suite == 'auto-sync': child = ['scripts/android-account-http-tests.py', '--auto']
            if args.suite == 'large-vault': child = ['scripts/android-large-vault-tests.py']
            if args.suite == 'read-failure': child = ['scripts/android-large-vault-tests.py', '--mode', 'read-failure']
            if args.suite == 'layout':
                child = ['scripts/android-ui-matrix.py', '--scope', args.layout_scope, '--height', str(args.layout_height)]
                if args.layout_case: child += ['--case', args.layout_case]
            if args.suite in ('ime', 'ime-flow'):
                child = ['scripts/android-sensitive-input-tests.py']
                if args.suite == 'ime-flow': child += ['--flow-only']
            if args.app_apk:
                assert args.suite not in ('profile', 'profile-lock', 'qr-expiry', 'account-ui', 'auto-sync', 'cloud-ui', 'auth', 'locked-undo', 'locked-undo-window', 'delete-inflight', 'delete-cut', 'lock-sync', 'key-recovery', 'key-recovery-pin-setup', 'recovery-account', 'cloud-key-recovery', 'selection-recovery'), 'This suite does not support explicit APK comparison'
                child += ['--app-apk', str(args.app_apk.resolve())]
            if args.detail_input_mode != 'settled':
                assert args.suite in ('local', 'copy', 'groups'), 'Immediate detail mode only applies to local/copy/groups'
                child += ['--detail-input-mode', args.detail_input_mode]
            with (output/'harness.log').open('w', encoding='utf-8') as log:
                result = subprocess.run([sys.executable, str(ROOT/child[0]), *child[1:],
                    '--serial', serial, '--reset-test-data', '--output', str(output/'flow')],
                    stdout=log, stderr=subprocess.STDOUT, creationflags=flags, cwd=ROOT)
            assert result.returncode==0, 'Device harness failed; inspect harness.log'
            if offline is not None:
                offline.check('afterTests')
                receipt['offlineCheckpointsPassed'] = True
            receipt['passed'] = json.loads((output/'flow/summary.json').read_text())['passed']
    except BaseException as error:
        receipt['failure'] = f'{type(error).__name__}: {error}'
        raise
    finally:
        if ime is not None:
            try:
                ime.restore()
                receipt['imePreferenceRestored']=ime.report.get('restored',False)
            except Exception as error:
                receipt['passed']=False;receipt['imePreferenceRestored']=False
                receipt['imeRestoreFailure']=type(error).__name__
        if offline is not None:
            try:
                offline.restore()
                receipt['networkControlsRestored'] = offline.report.get('controlsRestored', False)
            except Exception as error:
                receipt['passed'] = False
                receipt['networkControlsRestored'] = False
                receipt['networkRestoreFailure'] = f'{type(error).__name__}: {error}'
        if tree is not None and process.poll() is None:
            for filename, probe in {
                'events.log': ('logcat', '-b', 'events', '-d'),
                'system.log': ('logcat', '-b', 'system', '-d'),
                'crash.log': ('logcat', '-b', 'crash', '-d'),
                'system-anr.log': ('shell', 'dumpsys', 'dropbox', '--print', 'system_app_anr'),
                'app-anr.log': ('shell', 'dumpsys', 'dropbox', '--print', 'data_app_anr'),
                'exit-info.log': ('shell', 'dumpsys', 'activity', 'exit-info', 'com.xallor.app' if args.suite in ('release','release-lock','release-backup') else 'com.xallor.app.debug'),
                'memory.log': ('shell', 'cat', '/proc/meminfo'),
                'reverse.log': ('reverse', '--list'),
            }.items():
                try:
                    value = device(*probe, check=filename=='events.log')
                    (output/filename).write_text(value, encoding='utf-8')
                    if filename=='events.log':
                        receipt['systemHealthPassed'] = not bool(re.search(r'\bam_(anr|crash)\s*:', value))
                        if not receipt['systemHealthPassed']: receipt['passed'] = False
                except Exception as error:
                    (output/(filename+'.error')).write_text(type(error).__name__)
                    if filename=='events.log':
                        receipt['passed'] = False
                        receipt['systemHealthPassed'] = False
            try:
                device('emu', 'kill', check=False)
                try: process.wait(timeout=45)
                except subprocess.TimeoutExpired: process.terminate(); process.wait(timeout=30)
            except Exception as error:
                receipt['passed'] = False
                receipt['emulatorStopFailure'] = type(error).__name__
        if owner is not None:
            try:
                receipt['processCleanup'] = owner.close()
                receipt['emulatorStopped'] = receipt['processCleanup']['stopped']
            except Exception as error:
                receipt['emulatorStopped'] = False
                receipt['processCleanupFailure'] = type(error).__name__
        elif process is not None:
            # A failed tracker construction still owns the original Popen
            # handle, but cannot prove descendant cleanup from parent exit.
            try:
                if process.poll() is None:
                    process.terminate()
                    try: process.wait(timeout=3)
                    except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=3)
            except Exception as error:
                receipt['emulatorStopFailure'] = type(error).__name__
            receipt['emulatorStopped'] = False
        else:
            receipt['emulatorStopped'] = True
        try:
            receipt['hostAfter'] = await_host_clear()
        except Exception as error:
            receipt['hostAfter'] = {'passed': False, 'errors': [type(error).__name__]}
        if receipt['hostAfter'].get('passed') is not True:
            # Unknown peers are observation failures, never termination targets.
            receipt['emulatorStopped'] = False
        if not receipt['emulatorStopped']:
            receipt['passed'] = False
        if receipt.get('systemHealthPassed') is not True:
            receipt['passed'] = False
            receipt.setdefault('failure', 'Final Android system health was not verified')
        receipt['seconds'] = round(time.monotonic()-started, 2)
        (output/'receipt.json').write_text(json.dumps(receipt, indent=2)+'\n', encoding='utf-8')
    assert receipt['passed'], 'Final system health gate failed; inspect events.log'


if __name__=='__main__': main()
