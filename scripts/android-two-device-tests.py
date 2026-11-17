"""Two independent AVDs, sequential cold boots, real installed UI and one live CIO/SQLite backend.

Requires explicit test-data reset. AVDs are never cloned or copied; only public fixture input and
non-secret expected IDs are shared. Sequential execution tests offline/cold-start convergence,
not simultaneously-online concurrency. Emulator and service processes owned here are stopped.
"""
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
from android_adb import IsolatedAdb
from android_boot import wait_for_boot
from android_test_resources import Device as ScopedDevice, OwnedEmulator

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = 'com.xallor.app.debug'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--avd-a', required=True)
    parser.add_argument('--avd-b', required=True)
    parser.add_argument('--reset-test-data', action='store_true', required=True)
    parser.add_argument('--gpu', choices=('swiftshader', 'host'), default='swiftshader')
    parser.add_argument('--memory', type=int, choices=(1536, 2048), default=2048)
    parser.add_argument('--disable-vulkan', action='store_true', help='Use GLES for emulator rendering; record this environment setting')
    parser.add_argument('--output', type=Path, default=ROOT / 'evidence/local/android-two-device')
    args = parser.parse_args()
    assert args.avd_a != args.avd_b
    assert all(re.fullmatch(r'xallor_[a-zA-Z0-9_]+', name) for name in (args.avd_a, args.avd_b)), 'Dedicated xallor_ AVDs only'
    adb = shutil.which('adb')
    sdk = Path(os.environ['ANDROID_HOME'])
    emulator = sdk / 'emulator' / ('emulator.exe' if os.name == 'nt' else 'emulator')
    java = Path(os.environ['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')
    flags = subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0
    assert adb and emulator.is_file() and java.is_file()
    output = args.output.resolve(); output.mkdir(parents=True, exist_ok=True)
    assert not any(output.iterdir()), 'Use an empty evidence directory; never mix attempts'
    isolated = IsolatedAdb(adb, output)
    failure = None
    try:
        with isolated:
            run_suite(args, adb, emulator, java, flags, output)
    except BaseException as error:
        failure = f'{type(error).__name__}: {error}'
        raise
    finally:
        summary_path = output/'summary.json'
        summary = json.loads(summary_path.read_text(encoding='utf-8')) if summary_path.exists() else {'passed': False}
        stopped = isolated.process is None or isolated.process.poll() is not None
        receipt = dict(passed=summary['passed'] and stopped and failure is None, adbServerPort=isolated.port,
                       adbServerPid=isolated.process.pid if isolated.process else None,
                       adbServerStopped=stopped)
        if failure: receipt['failure'] = failure
        (output/'run-receipt.json').write_text(json.dumps(receipt, indent=2)+'\n', encoding='utf-8')
        if summary_path.exists():
            summary.update(receipt)
            summary_path.write_text(json.dumps(summary, indent=2)+'\n', encoding='utf-8')
    assert stopped, 'Owned ADB server failed to stop'


def run_suite(args, adb, emulator, java, flags, output):

    def command(*items, timeout=120, check=True):
        result = subprocess.run([str(x) for x in items], capture_output=True, text=True,
                                encoding='utf-8', errors='replace', timeout=timeout, creationflags=flags)
        if check and result.returncode:
            raise RuntimeError(f'Command failed: {items[:3]}: {result.stderr[:250]}')
        return result.stdout

    available = command(emulator, '-list-avds').splitlines()
    assert args.avd_a in available and args.avd_b in available
    devices = command(adb, 'devices')
    assert 'emulator-5554' not in devices and 'emulator-5556' not in devices, 'Stop dedicated AVDs before this lifecycle-managed test'
    runtime = output / f'runtime-{time.time_ns()}'; runtime.mkdir()
    apks = [ROOT / 'app/build/outputs/apk/debug/app-debug.apk', ROOT / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']
    hashes = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in apks}
    (output/'apk-hashes.json').write_text(json.dumps(hashes, indent=2)+'\n', encoding='utf-8')
    classpath = (ROOT / 'server/build/device-harness-classpath.txt').read_text(encoding='utf-8')
    results = {}; identities = {}; boot_ids = {}; wrapped_keys = {}
    started = time.monotonic()
    backend = None
    with (output / 'server.log').open('w', encoding='utf-8') as server_log:
        try:
            backend = subprocess.Popen([str(java), '-Xmx256m', '-cp', classpath,
                                        'com.xallor.server.AndroidAccountHarnessKt', str(runtime)],
                                       stdout=server_log, stderr=subprocess.STDOUT, creationflags=flags)
            deadline = time.monotonic() + 90
            while time.monotonic() < deadline:
                assert backend.poll() is None, 'Backend stopped during initialization'
                if (runtime / 'input.json').exists() and 'harness ready' in (output / 'server.log').read_text(encoding='utf-8'):
                    break
                time.sleep(.25)
            else:
                raise RuntimeError('Backend initialization timed out')
            fixture = json.loads((runtime / 'input.json').read_text(encoding='utf-8'))
            plan = [('a', 'seed', True), ('b', 'recover', True), ('a', 'delete', False),
                    ('b', 'verify', False), ('b', 'password', True)]
            for device, phase, reset in plan:
                name = args.avd_a if device == 'a' else args.avd_b
                port = 5554 if device == 'a' else 5556
                serial = f'emulator-{port}'
                phase_dir = output / phase; phase_dir.mkdir(exist_ok=True)
                print(f'Starting {phase}: {name} ({serial})', flush=True)
                emulator_process = None; reverses = []; removed = False; owned_transport = False
                emulator_owner = None; scoped_device = ScopedDevice(adb, serial)
                phase_started = time.monotonic()
                phase_receipt = dict(passed=False, device=device, phase=phase, avd=name, serial=serial)
                remote = 'files/account-http-input.json'
                def run(*items, timeout=120, check=True):
                    return command(adb, '-s', serial, *items, timeout=timeout, check=check)
                def transfer(direction, source, destination):
                    remote_path = str(destination if direction == 'push' else source)
                    assert remote_path.startswith('files/') and '..' not in remote_path.split('/')
                    assert re.fullmatch(r'[A-Za-z0-9/_.-]+', remote_path)
                    if emulator_owner is not None:
                        if direction == 'push':
                            scoped_device.write_private(PACKAGE, remote_path, Path(source).read_bytes(), timeout=30)
                        else:
                            data = scoped_device.read_private(PACKAGE, remote_path, timeout=30)
                            target = Path(destination)
                            if target.suffix == '.png': assert data.startswith(b'\x89PNG\r\n\x1a\n'), 'Invalid PNG artifact'
                            target.write_bytes(data)
                            target.with_name(target.name+'.sha256').write_text(hashlib.sha256(data).hexdigest()+'\n', encoding='ascii')
                        return
                    if direction == 'push':
                        data = Path(source).read_bytes()
                        sent = subprocess.run([adb, '-s', serial, 'shell', '-T',
                            f"run-as {PACKAGE} sh -c 'base64 -d > {remote_path}'"],
                            input=base64.b64encode(data), capture_output=True, timeout=30, creationflags=flags)
                        if sent.returncode:
                            # These are explicitly public debug fixtures. Do not record the input;
                            # retain transport diagnostics instead of losing the actual failure.
                            (phase_dir/'transfer-failure.json').write_text(json.dumps(dict(
                                direction='push', returncode=sent.returncode, inputBytes=len(data),
                                stdout=sent.stdout.decode('utf-8', errors='replace')[:2000],
                                stderr=sent.stderr.decode('utf-8', errors='replace')[:2000]), indent=2)+'\n', encoding='utf-8')
                        assert sent.returncode == 0, 'Debug fixture transfer failed'
                    else:
                        encoded = run('shell', '-T', 'run-as', PACKAGE, 'base64', remote_path, timeout=30)
                        data = base64.b64decode(''.join(encoded.split()), validate=True)
                    digest = run('shell', '-T', 'run-as', PACKAGE, 'sha256sum', remote_path).split()[0]
                    assert re.fullmatch(r'[a-f0-9]{64}', digest) and hashlib.sha256(data).hexdigest() == digest, 'Device/host artifact hash differs'
                    if direction == 'pull':
                        target = Path(destination)
                        if target.suffix == '.png': assert data.startswith(b'\x89PNG\r\n\x1a\n'), 'Invalid PNG artifact'
                        target.write_bytes(data)
                        target.with_name(target.name+'.sha256').write_text(digest+'\n', encoding='ascii')
                def diagnostics():
                    # Collect before stopping the AVD; missing traces must not replace the original failure.
                    probes = {
                        'system-events.log': ('logcat', '-d', '-b', 'events', '-s', 'am_anr:I', 'am_crash:I', '*:S'),
                        'system.log': ('logcat', '-d', '-b', 'system', '-v', 'threadtime'),
                        'crash.log': ('logcat', '-d', '-b', 'crash'),
                        'exit-info.log': ('shell', 'dumpsys', 'activity', 'exit-info', PACKAGE),
                        'memory.log': ('shell', 'cat', '/proc/meminfo'),
                        'pressure.log': ('shell', 'cat', '/proc/pressure/memory', '/proc/pressure/cpu', '/proc/pressure/io'),
                        'app-anr.log': ('shell', 'dumpsys', 'dropbox', '--print', 'data_app_anr'),
                        'system-anr.log': ('shell', 'dumpsys', 'dropbox', '--print', 'system_app_anr'),
                    }
                    for filename, probe in probes.items():
                        try: (phase_dir/filename).write_text(run(*probe, timeout=30, check=False), encoding='utf-8')
                        except Exception as error: (phase_dir/(filename+'.error')).write_text(type(error).__name__, encoding='utf-8')
                with (phase_dir / 'emulator.log').open('w', encoding='utf-8') as emulator_log:
                    try:
                        emulator_owner = OwnedEmulator()
                        emulator_owner.start([str(emulator), '-avd', name, '-port', str(port),
                            '-no-window', '-no-audio', '-no-boot-anim', '-no-snapshot', '-gpu', args.gpu,
                            '-memory', str(args.memory), '-cores', '4', '-skin', '540x1200'] +
                            (['-feature', '-Vulkan'] if args.disable_vulkan else []), emulator_log, flags)
                        emulator_process = emulator_owner.process
                        with (phase_dir/'boot-observations.log').open('w', encoding='utf-8') as observations:
                            wait_for_boot(emulator_process,
                                lambda timeout: run('shell', 'getprop', 'sys.boot_completed', timeout=timeout, check=False),
                                note=lambda message: (observations.write(message+'\n'), observations.flush()))
                        assert emulator_process.poll() is None, 'Owned emulator exited during boot observation'
                        assert name in run('emu', 'avd', 'name').splitlines()
                        owned_transport = True
                        assert run('shell', 'getprop', 'ro.kernel.qemu').strip() == '1'
                        assert run('shell', 'id', '-u').strip() == '2000', 'Acceptance requires non-root adb'
                        phase_receipt.update(adbUid='2000', api=run('shell', 'getprop', 'ro.build.version.sdk').strip(),
                            buildFingerprint=run('shell', 'getprop', 'ro.build.fingerprint').strip(),
                            guestMemTotalKiB=int(re.search(r'^MemTotal:\s+(\d+)', run('shell', 'cat', '/proc/meminfo'), re.M)[1]))
                        startup_events = run('logcat', '-d', '-b', 'events', '-s', 'am_anr:I', 'am_crash:I', '*:S')
                        (phase_dir/'startup-events.log').write_text(startup_events, encoding='utf-8')
                        assert not re.search(r'\bam_(anr|crash)\s*:', startup_events), 'Android boot is unhealthy before app installation'
                        # Half the Pixel 6 framebuffer/density: same logical layout, less software GPU memory.
                        run('shell', 'wm', 'density', '210')
                        identity = run('shell', 'settings', 'get', 'secure', 'android_id').strip()
                        boot = run('shell', 'cat', '/proc/sys/kernel/random/boot_id').strip()
                        if device in identities:
                            assert identities[device] == identity
                            assert boot_ids[device] != boot, 'Expected actual fresh Android boot'
                        identities[device] = identity; boot_ids[device] = boot
                        for apk in apks:
                            assert hashlib.sha256(apk.read_bytes()).hexdigest() == hashes[apk.name], 'APK changed during the multi-device run'
                            assert 'Success' in run('install', '-r', apk)
                        run('shell', 'am', 'force-stop', PACKAGE)
                        if reset:
                            assert 'Success' in run('shell', 'pm', 'clear', PACKAGE)
                        for service_port in (fixture['port'], fixture['controlPort']):
                            assert f'tcp:{service_port}' not in run('reverse', '--list')
                            scoped_device.ensure_reverse(service_port, service_port); reverses.append(service_port)
                        payload = dict(fixture)
                        if 'seed' in results: payload['ids'] = results['seed']['ids']
                        if device in wrapped_keys: payload['previousEnvelope'] = wrapped_keys[device]
                        local_input = runtime / f'input-{phase}.json'
                        local_input.write_text(json.dumps(payload), encoding='utf-8')
                        run('shell', 'run-as', PACKAGE, 'mkdir', '-p', 'files/test-evidence')
                        transfer('push', local_input, remote)
                        result = run('shell', 'am', 'instrument', '-w', '-r', '-e', 'phase', phase, '-e', 'class',
                                     'com.xallor.app.TwoDeviceRecoveryTest',
                                     f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner', timeout=300)
                        (phase_dir / 'instrumentation.log').write_text(result, encoding='utf-8')
                        events = run('logcat', '-d', '-b', 'events', '-s', 'am_anr:I', 'am_crash:I', '*:S')
                        (phase_dir / 'system-events.log').write_text(events, encoding='utf-8')
                        if not re.search(r'OK \(1 test\)', result) or 'FAILURES' in result or 'INSTRUMENTATION_FAILED' in result:
                            for remote_name, local_name in (
                                ('two-device-failure.json', 'failure.json'),
                                ('two-device-failure-viewport.json', 'failure-viewport.json'),
                                ('two-device-failure-semantics.txt', 'failure-semantics.txt'),
                                (f'two-device-{phase}-failure.png', 'failure.png')):
                                try: transfer('pull', 'files/test-evidence/'+remote_name, phase_dir/local_name)
                                except Exception as error: (phase_dir/(local_name+'.collection-error')).write_text(type(error).__name__, encoding='utf-8')
                            raise AssertionError(f'{phase} failed; see instrumentation.log')
                        assert not re.search(r'\bam_(anr|crash)\s*:', events), f'{phase}: Android crash/ANR; see system-events.log'
                        for suffix in ('json', 'png'):
                            transfer('pull', f'files/test-evidence/two-device-{phase}.{suffix}', phase_dir/f'result.{suffix}')
                        if phase == 'recover':
                            transfer('pull', 'files/test-evidence/two-device-recover-help.png', phase_dir/'recovery-help.png')
                        record = json.loads((phase_dir / 'result.json').read_text(encoding='utf-8'))
                        assert record['passed'] and record['phase'] == phase
                        record.update(device=device, avd=name, serial=serial, androidId=identity, bootId=boot,
                                      api=run('shell', 'getprop', 'ro.build.version.sdk').strip(),
                                      displaySize=run('shell', 'wm', 'size').strip(),
                                      displayDensity=run('shell', 'wm', 'density').strip())
                        if not reset: assert record['keyEnvelopeSha256'] == wrapped_keys[device]
                        if phase == 'password': assert record['keyEnvelopeSha256'] != wrapped_keys[device]
                        wrapped_keys[device] = record['keyEnvelopeSha256']; results[phase] = record
                        assert backend.poll() is None, 'Backend must stay alive across all device phases'
                        print(f'Business assertions passed: {phase}; checking final health and cleanup', flush=True)
                    except BaseException as error:
                        phase_receipt['failure'] = f'{type(error).__name__}: {error}'
                        if owned_transport: diagnostics()
                        raise
                    finally:
                        if emulator_process is not None and emulator_process.poll() is None:
                            try:
                                if owned_transport:
                                    cleanup_errors = []
                                    try:
                                        final_events = run('logcat', '-d', '-b', 'events', timeout=30)
                                        (phase_dir/'final-events.log').write_text(final_events, encoding='utf-8')
                                        phase_receipt['systemHealthPassed'] = not bool(re.search(r'\bam_(anr|crash)\s*:', final_events))
                                    except Exception as error:
                                        cleanup_errors.append(f'Final health: {type(error).__name__}: {error}')
                                    try: scoped_device.remove_reverse()
                                    except Exception as error: cleanup_errors.append(f'Reverse removal: {type(error).__name__}: {error}')
                                    try:
                                        mappings = run('reverse', '--list', timeout=15)
                                        removed = all(f'tcp:{p}' not in mappings for p in reverses)
                                    except Exception as error:
                                        cleanup_errors.append(f'Reverse verification: {type(error).__name__}: {error}')
                                    if reverses:
                                        try: run('shell', 'run-as', PACKAGE, 'rm', '-f', remote, timeout=15)
                                        except Exception as error: cleanup_errors.append(f'Fixture removal: {type(error).__name__}: {error}')
                                    try: run('emu', 'kill', timeout=15)
                                    except Exception as error: cleanup_errors.append(f'Emulator shutdown: {type(error).__name__}: {error}')
                                    if emulator_owner is not None:
                                        phase_receipt['emulatorResourceReceipt'] = emulator_owner.close()
                                    if cleanup_errors: phase_receipt['cleanupError'] = '; '.join(cleanup_errors)
                            except Exception as error:
                                phase_receipt['cleanupError'] = f'{type(error).__name__}: {error}'
                            finally:
                                if not owned_transport and emulator_process.poll() is None: emulator_process.terminate()
                                try: emulator_process.wait(timeout=45)
                                except subprocess.TimeoutExpired:
                                    emulator_process.terminate(); emulator_process.wait(timeout=30)
                        for candidate in runtime.glob('input-*.json'): candidate.unlink(missing_ok=True)
                        phase_receipt.update(emulatorStopped=emulator_process is None or emulator_process.poll() is not None,
                            reverseRemoved=removed, seconds=round(time.monotonic()-phase_started,2))
                        phase_receipt['passed'] = (phase in results and phase_receipt.get('systemHealthPassed') is True and
                            phase_receipt['emulatorStopped'] and removed and 'failure' not in phase_receipt and 'cleanupError' not in phase_receipt)
                        if phase in results: phase_receipt = dict(results[phase], **phase_receipt)
                        (phase_dir/'receipt.json').write_text(json.dumps(phase_receipt, indent=2)+'\n', encoding='utf-8')
                assert phase_receipt['passed'], 'Phase health/cleanup must pass before another AVD starts'
                results[phase] = phase_receipt
            assert identities['a'] != identities['b'], 'Must be distinct Android installations'
            assert results['seed']['keyEnvelopeSha256'] != results['recover']['keyEnvelopeSha256']
            assert results['seed']['ids'] == results['recover']['ids']
            expected = {'Dropbox': results['seed']['ids']['Dropbox']}
            assert all(results[p]['ids'] == expected for p in ('delete', 'verify', 'password'))
        finally:
            if backend is not None and backend.poll() is None:
                backend.terminate()
                try: backend.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    backend.kill(); backend.wait(timeout=15)
            (runtime / 'input.json').unlink(missing_ok=True)
            (output/'backend-receipt.json').write_text(json.dumps(dict(backendPid=backend.pid if backend else None,
                backendStopped=backend is None or backend.poll() is not None), indent=2)+'\n', encoding='utf-8')
    summary = dict(passed=True, tests=len(results), failures=0, apkSha256=hashes, phases=results,
                   seconds=round(time.monotonic()-started, 2), backendStopped=backend.poll() is not None,
                   emulatorConfiguration=dict(gpu=args.gpu, memoryMiB=args.memory, cores=4, framebuffer='540x1200', density=210, disableVulkan=args.disable_vulkan),
                   scope='Two independent Android AVD data disks and Keystores, sequential actual cold boots, same real CIO/SQLite/SMTP backend. Actual Compose password upload, fresh email login cannot decrypt, wrong password preserves empty vault, recovery-key unlock/download, remote edit, deletion after real undo deadline, cold-start convergence, fresh password restore. No file/key cloning or peer HTTP mutation. Application lock OFF; not simultaneously-online races, abrupt in-flight kill, physical devices, external SMTP/TLS or release acceptance.')
    (output/'summary.json').write_text(json.dumps(summary, indent=2)+'\n', encoding='utf-8')
    print(json.dumps({k:v for k,v in summary.items() if k != 'phases'}, indent=2))


if __name__ == '__main__':
    main()
