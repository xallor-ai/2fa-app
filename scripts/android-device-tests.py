"""Run real APK tests on an explicitly selected emulator, preserving reproducible evidence."""
import argparse
import base64
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time
from invalid_backup_proof import verify_invalid_backup_proof
from diagnostic_artifacts import permission_artifact,decode_artifact,verify_image

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "com.xallor.app.debug"
CLICK_READINESS_ARTIFACTS = {
    "local": ("physical-click-local-first-save.json", "physical-click-backup-home.json", "physical-click-backup-restore.json"),
    "copy": ("physical-click-local-first-save.json",),
}


def read_health_events(adb, serial, output, name):
    """Retry only the read-only log transport; retain every attempt and fail closed."""
    for attempt in range(1, 4):
        result = subprocess.run([adb, '-s', serial, 'logcat', '-b', 'events', '-d'],
                                capture_output=True, text=True, encoding='utf-8',
                                errors='replace', timeout=30)
        (output / f'{name}.attempt-{attempt}.stdout').write_text(result.stdout, encoding='utf-8')
        (output / f'{name}.attempt-{attempt}.stderr').write_text(result.stderr, encoding='utf-8')
        (output / f'{name}.attempt-{attempt}.status').write_text(str(result.returncode), encoding='ascii')
        # A partial failed read can already prove an unhealthy device.
        assert not re.search(r'\bam_(anr|crash)\s*:', result.stdout), 'Android ANR/crash invalidates device acceptance'
        if result.returncode == 0:
            (output / name).write_text(result.stdout, encoding='utf-8')
            return
        if attempt < 3:
            time.sleep(1)
    raise RuntimeError('ADB events log remained unreadable after 3 attempts; device health is unverified')


def verify_token_copy_proof(report):
    """Separate attached UI freshness from deleted-token App-entry denial."""
    if not isinstance(report,dict) or report.get('passed') is not True or type(report.get('copyProofVersion')) is not int or report['copyProofVersion']!=2:
        raise ValueError('Current copy boundary proof missing')
    flags=('ordinaryUiClick','staleRenderBoundary','realWallClock','liveCopyPositive','deletedCopyDenied',
           'restoredCopyPositive','deletedEntryGuardPreservedClipboard','undoAfterCopies')
    if report.get('guardBoundary')!='live-app-entry' or report.get('detachedReplayUsed') is not False or report.get('applicationLock') is not False or any(report.get(name) is not True for name in flags):
        raise ValueError('Copy App-entry proof missing or incomplete')
    start=report.get('boundaryStartMillis');end=report.get('boundaryEndMillis')
    if type(start) is not int or type(end) is not int or not 0<=start<=end<start+30000:
        raise ValueError('Copy must use an actual activation window under one period')
    old=report.get('publicOldCode');copied=report.get('publicCopiedCode')
    if not isinstance(old,str) or not isinstance(copied,str) or not re.fullmatch(r'[0-9]{6}',old) or not re.fullmatch(r'[0-9]{6}',copied) or copied==old:
        raise ValueError('Copy must replace the old public fixture code')
    # Independent RFC 4226/6238 calculation for this existing public SHA1 fixture.
    valid=set()
    for second in range(start//1000,end//1000+1):
        digest=hmac.new(b'12345678901234567890',(second//30).to_bytes(8,'big'),hashlib.sha1).digest()
        offset=digest[-1]&15
        valid.add(f'{(int.from_bytes(digest[offset:offset+4],"big")&0x7fffffff)%1000000:06d}')
    if copied not in valid:
        raise ValueError('Copied code does not match its actual public fixture activation window')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--suite", choices=("local", "manual", "copy", "backup-invalid", "about", "brand", "groups", "network", "http-close", "architecture"), default="local")
    parser.add_argument("--detail-input-mode", choices=("settled", "immediate"), default="settled")
    parser.add_argument("--app-apk", type=Path, default=ROOT / "app/build/outputs/apk/debug/app-debug.apk")
    parser.add_argument("--reset-test-data", action="store_true",
                        help="Clear only com.xallor.app.debug before installing public fixtures")
    parser.add_argument("--output", type=Path, default=ROOT / "evidence/local/android")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-") or not args.reset_test_data:
        parser.error("Use a dedicated emulator serial and --reset-test-data. Physical devices are not reset.")
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    adb = shutil.which("adb") or str(Path(sdk or "") / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb"))
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)

    def run(*command, timeout=120):
        result = subprocess.run([adb, "-s", args.serial, *command], capture_output=True,
                                text=True, encoding="utf-8", errors="replace", timeout=timeout)
        if result.returncode:
            raise RuntimeError(f"ADB {command[:2]} failed: {result.stderr[:400]}")
        return result.stdout

    def collect_fixture(name):
        # Android 11 may deny the shell UID access to Android/data. Read only our
        # debug application's public test artifacts as its own UID, never adb root.
        remote = f"files/test-evidence/{name}"
        # Some Android/Windows shell combinations still translate line endings.
        # Transport base64 text and compare the device hash, never repair PNG bytes.
        result = subprocess.run([adb, "-s", args.serial, "shell", "-T", "run-as", PACKAGE,
                                 "base64", remote], capture_output=True, timeout=30)
        (output / (name + ".stderr")).write_bytes(result.stderr)
        if result.returncode or not result.stdout:
            raise RuntimeError(f"Cannot collect debug test artifact: {name}")
        try:
            data = decode_artifact(name,result.stdout,output)
        except ValueError:
            raise RuntimeError(f"Invalid base64 test artifact: {name}") from None
        checksum = run("shell", "-T", "run-as", PACKAGE, "sha256sum", remote).split()[0]
        assert re.fullmatch(r"[a-f0-9]{64}", checksum) and checksum == hashlib.sha256(data).hexdigest(), "Artifact hash differs from device"
        verify_image(name,data,output)
        persisted=permission_artifact(name,data)
        if persisted!=data:
            (output/(name+".transformation.json")).write_text(json.dumps(dict(rawDeviceSha256=checksum,
                derivedSha256=hashlib.sha256(persisted).hexdigest(),rawContentSaved=False),indent=2)+'\n',encoding='utf-8')
        (output / name).write_bytes(persisted)
        (output / (name + ".sha256")).write_text(hashlib.sha256(persisted).hexdigest() + "\n", encoding="ascii")

    assert run("shell", "getprop", "sys.boot_completed").strip() == "1", "Emulator has not booted"
    assert run("shell", "getprop", "ro.kernel.qemu").strip() == "1", "Target is not an emulator"
    assert run("shell", "id", "-u").strip() == "2000", "Acceptance requires non-root adb"
    def health(name):
        read_health_events(adb, args.serial, output, name)
    health("events-before.log")
    apks = [args.app_apk.resolve(),
            ROOT / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"]
    hashes = {}
    for apk in apks:
        hashes[apk.name] = hashlib.sha256(apk.read_bytes()).hexdigest()
        assert "Success" in run("install", "-r", str(apk)), "APK installation failed"
    (output / "apk-hashes.json").write_text(json.dumps(hashes, indent=2) + "\n", encoding="utf-8")
    assert "Success" in run("shell", "pm", "clear", PACKAGE), "Test data reset failed"
    run("shell", "pm", "revoke", PACKAGE, "android.permission.CAMERA")
    classes = ",".join(f"com.xallor.app.{name}" for name in ("KeystoreProtectionTest", "BackupDocumentsTest", "LocalVaultFlowTest", "GroupSearchFlowTest", "QrFramesTest", "ImportFlowTest", "PersistentUndoFlowTest", "AccountKeysDeviceTest", "LegacyMigrationFlowTest", "ManualEntryFlowTest", "BackupFlowTest"))
    if args.suite == "backup-invalid": classes = "com.xallor.app.InvalidBackupFlowTest"
    if args.suite == "manual": classes = "com.xallor.app.ManualEntryFlowTest"
    if args.suite == "copy": classes = "com.xallor.app.LocalVaultFlowTest"
    if args.suite == "about": classes = "com.xallor.app.AboutAssetsTest,com.xallor.app.AboutFlowTest,com.xallor.app.LicenseNavigationTest,com.xallor.app.CommunityImageSaveTest"
    if args.suite == "brand": classes = "com.xallor.app.BrandAssetsTest,com.xallor.app.BrandFlowTest"
    if args.suite == "groups": classes = "com.xallor.app.GroupSearchFlowTest"
    if args.suite == "architecture": classes = "com.xallor.app.TokenTransferCapacityTest,com.xallor.app.AccountSyncHoldLifecycleTest"
    if args.suite == "network": classes = "com.xallor.app.AndroidNetworkPlatformTest"
    if args.suite == "http-close": classes = "com.xallor.app.HttpCloseLifecycleTest"
    started = time.monotonic()
    public_options = ["-e", "allowPublicGitHub", "true"] if args.suite=="http-close" else []
    if args.suite=="backup-invalid": public_options += ["-e", "publicInvalidBackupFixture", "fresh-reset"]
    log = run("shell", "am", "instrument", "-w", "-r", *public_options, "-e", "detailInputMode", args.detail_input_mode, "-e", "class", classes,
              f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner", timeout=600)
    (output / "instrumentation.log").write_text(log, encoding="utf-8")
    health("events-after-tests.log")
    match = re.search(r"OK \((\d+) tests?\)", log)
    expected = 3 if args.suite == "architecture" else 17 if args.suite == "local" else 7 if args.suite == "about" else 2 if args.suite == "brand" else 1
    if not match or int(match[1]) != expected or "FAILURES" in log or "INSTRUMENTATION_FAILED" in log:
        for name in CLICK_READINESS_ARTIFACTS.get(args.suite, ()):
            try: collect_fixture(name)
            except Exception as error: (output/(name+".collection-error")).write_text(type(error).__name__,encoding="utf-8")
        if args.suite=="backup-invalid":
            try: collect_fixture("invalid-backup.json")
            except Exception as error: (output/"invalid-backup.collection-error").write_text(type(error).__name__,encoding="utf-8")
        if args.suite=="http-close":
            try: collect_fixture("http-close.json")
            except Exception as error: (output/"http-close.collection-error").write_text(type(error).__name__,encoding="utf-8")
        if args.suite in ("local","copy"):
            try: collect_fixture("clipboard-observations.json")
            except Exception as error: (output/"clipboard-observations.collection-error").write_text(type(error).__name__,encoding="utf-8")
        if args.suite in ("local", "copy"):
            try: collect_fixture("qr-copy-failure.json")
            except Exception as error: (output/"qr-copy-failure.collection-error").write_text(type(error).__name__,encoding="utf-8")
        if args.suite=="local":
            for name in ("permission-missing.json","permission-missing.xml","permission-failure.json","permission-failure.xml","permission-package.txt","permission-diagnostic-error.json","backup-home-failure.json"):
                try: collect_fixture(name)
                except Exception as error: (output/(name+".collection-error")).write_text(type(error).__name__,encoding="utf-8")
        if args.suite == "network":
            try: collect_fixture("network-platform.json")
            except Exception as error: (output/"network-platform.collection-error").write_text(str(error),encoding="utf-8")
        if args.suite in ("local", "groups"):
            for name in ("detail-input-local.json", "detail-input-groups.json", "detail-input-backup.json", "detail-input-legacy.json", "group-save-failure.json", "group-save-0-semantics.txt", "group-save-1-semantics.txt", "group-save-0.png", "group-save-1.png"):
                try: collect_fixture(name)
                except Exception as error: (output/(name+".collection-error")).write_text(str(error),encoding="utf-8")
        if args.suite in ("local", "manual"):
            for name in ("manual-transition-semantics.txt", "manual-transition-failure.png", "manual-choice-failure.json", "manual-choice-semantics.txt", "manual-choice-failure.png", "manual-choice-readiness.json"):
                try: collect_fixture(name)
                except Exception as error: (output/(name+".collection-error")).write_text(str(error),encoding="utf-8")
        if args.suite == "about":
            # Public fixture screenshots only. Preserve diagnostics before stopping
            # the emulator, without treating partial assertions as acceptance.
            for name in ("license-back-semantics.txt", "about-license-detail.png", "about-license-after-back.png", "about-failure-semantics.txt", "about-failure.png", "rapid-failure-semantics.txt", "about-rapid-failure.png"):
                try:
                    collect_fixture(name)
                except Exception as error:
                    (output / (name + ".collection-error")).write_text(str(error), encoding="utf-8")
        if args.suite == "brand":
            for name in ("brand-assets-light.png", "brand-assets-dark.png", "brand-assets.json", "brand-detail.png", "brand-home.png", "brand-flow.json"):
                try: collect_fixture(name)
                except Exception as error: (output/(name+".collection-error")).write_text(str(error),encoding="utf-8")
        print(log[-4000:], flush=True)
        raise RuntimeError(f"Device tests did not pass; inspect {output / 'instrumentation.log'}")
    if args.suite == "architecture":
        summary=dict(passed=True,tests=3,failures=0,suite="architecture",apkSha256=hashes,
            seconds=round(time.monotonic()-started,2),
            scope="Real installed long-label QR failure/complete sensitive URI clipboard and two encrypted account-save failures resuming local automatic reconciliation. No backend HTTP, full sync, release or other platform acceptance.")
        (output/"summary.json").write_text(json.dumps(summary,indent=2)+'\n',encoding="utf-8")
        print(json.dumps(summary,indent=2));return
    if args.suite == "backup-invalid":
        collect_fixture("invalid-backup.json")
        assert verify_invalid_backup_proof(json.loads((output/"invalid-backup.json").read_text(encoding="utf-8"))), "Incomplete invalid backup proof"
    if args.suite == "http-close":
        collect_fixture("http-close.json")
        assert json.loads((output/"http-close.json").read_text(encoding="utf-8"))["passed"] is True
        summary=dict(passed=True,tests=1,failures=0,suite="http-close",apkSha256=hashes,seconds=round(time.monotonic()-started,2),
            scope="Actual unauthenticated public HTTPS fills the account transport pool; real Main close and client-owned release. No account protocol/TLS backend/cold/PIN claim.")
        (output/"summary.json").write_text(json.dumps(summary,indent=2)+'\n',encoding="utf-8");print(json.dumps(summary,indent=2));return
    if args.suite == "network":
        collect_fixture("network-platform.json")
        assert json.loads((output/"network-platform.json").read_text(encoding="utf-8"))["passed"]
        summary = dict(passed=True, tests=1, failures=0, suite="network", apkSha256=hashes,
            seconds=round(time.monotonic()-started,2), coldStartRestored=False,
            scope="Installed app class loader selects Android HTTP platform and matches actual NetworkSecurityPolicy for denied external HTTP and permitted debug loopback. No HTTP request, TLS handshake, backend, cold recovery or release claim.")
        (output/"summary.json").write_text(json.dumps(summary,indent=2)+'\n',encoding="utf-8")
        print(json.dumps(summary,indent=2))
        return
    for name in CLICK_READINESS_ARTIFACTS.get(args.suite, ()):
        collect_fixture(name)
    if args.suite in ("local", "manual"):
        collect_fixture("manual-choice-readiness.json")
    images = ("manual-advanced.png",) if args.suite == "manual" else ("local-vault-flow.png", "backup-export.png", "backup-restore-preview.png", "groups.png", "group-delete.png", "import-preview.png", "manual-advanced.png")
    if args.suite == "copy": images = ("local-vault-flow.png",)
    if args.suite == "about": images = ("about-page.png", "about-contact.png", "about-community.png", "about-community-saved.png", "about-privacy.png", "about-licenses.png", "about-license-detail.png", "about-rapid-license.png")
    if args.suite == "brand": images = ("brand-assets-light.png", "brand-assets-dark.png", "brand-detail.png", "brand-home.png")
    if args.suite == "groups": images = ("groups.png", "group-delete.png")
    if args.suite == "backup-invalid": images = ()
    for name in images:
        collect_fixture(name)
    if args.suite in ("local", "copy", "groups"):
        cases = ("local", "groups", "backup", "legacy") if args.suite == "local" else ("groups",) if args.suite == "groups" else ("local",)
        for case in cases:
            name = f"detail-input-{case}.json"
            collect_fixture(name)
            detail = json.loads((output/name).read_text(encoding="utf-8"))
            assert detail["inputAndClickPerformed"] and detail["inputMode"] == args.detail_input_mode
            if args.detail_input_mode == "settled":
                assert detail["imeVisibleAtClick"] and detail["stableViewportMillis"] >= 250
            assert detail["saveClicks"] == 1 and detail["forcedKeyboardDismissal"] is False
    if args.suite == "local":
        collect_fixture("account-keys.json")
        assert json.loads((output / "account-keys.json").read_text(encoding="utf-8"))["passed"] is True
    if args.suite in ("local", "copy"):
        collect_fixture("clipboard-observations.json")
        assert json.loads((output/"clipboard-observations.json").read_text(encoding="utf-8"))["contentsRecorded"] is False
        collect_fixture("token-copy.json")
        verify_token_copy_proof(json.loads((output / "token-copy.json").read_text(encoding="utf-8")))
    privacy_tests=0
    if args.suite=="local":
        privacy=run('shell','am','instrument','-w','-r','-e','class','com.xallor.app.PermissionDiagnosticPrivacyTest',
                    f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner',timeout=90)
        (output/'permission-privacy-instrumentation.log').write_text(privacy,encoding='utf-8')
        if not (re.search(r'OK \(1 test\)',privacy) and 'FAILURES' not in privacy and 'INSTRUMENTATION_FAILED' not in privacy):
            print(privacy[-4000:], flush=True)
            raise AssertionError('PermissionDiagnosticPrivacyTest failed; inspect permission-privacy-instrumentation.log')
        collect_fixture('permission-redaction.json');collect_fixture('permission-redaction.xml')
        assert json.loads((output/'permission-redaction.json').read_text(encoding='utf-8'))['passed']
        privacy_tests=1
    if args.suite == "about":
        collect_fixture("about-flow.json")
        assert json.loads((output / "about-flow.json").read_text(encoding="utf-8"))["passed"] is True
        collect_fixture("community-save.json")
        assert json.loads((output / "community-save.json").read_text(encoding="utf-8"))["passed"] is True
        collect_fixture("legal-notices.json")
        assert json.loads((output / "legal-notices.json").read_text(encoding="utf-8"))["passed"] is True
        collect_fixture("license-rapid-navigation.json")
        assert json.loads((output / "license-rapid-navigation.json").read_text(encoding="utf-8"))["passed"] is True

    if args.suite == "brand":
        for name in ("brand-assets.json", "brand-flow.json"):
            collect_fixture(name)
            assert json.loads((output / name).read_text())["passed"] is True

    # Force-stop really terminates the app process; Activity.recreate alone is weaker evidence.
    # Instrumentation may terminate its target process on normal exit. Start the
    # ordinary Activity first so the following force-stop actually kills a live app.
    if args.suite=="backup-invalid":
        run("shell", "am", "start", "-W", "-n", f"{PACKAGE}/com.xallor.app.MainActivity")
    original_pid=run("shell", "pidof", PACKAGE).strip() if args.suite=="backup-invalid" else None
    run("shell", "am", "force-stop", PACKAGE)
    run("shell", "am", "start", "-W", "-n", f"{PACKAGE}/com.xallor.app.MainActivity")
    restored = False
    for attempt in range(5):
        remote_xml = "/data/local/tmp/xallor-restart.xml"
        run("shell", "rm", "-f", remote_xml)
        dumped = run("shell", "uiautomator", "dump", remote_xml, timeout=30)
        (output / f"cold-start-dump-{attempt}.log").write_text(dumped, encoding="utf-8")
        if remote_xml not in dumped:
            time.sleep(1)
            continue
        xml = run("shell", "cat", remote_xml)
        labels = ("advanced-user", "Example") if args.suite == "manual" else ("backup-alias", "Work")
        if args.suite == "backup-invalid": labels = ("existing-backup-user", "incoming-backup-user")
        if args.suite == "copy": labels = ("edited-user", "GitHub")
        if args.suite == "brand": labels = ("brand-user", "GitLab")
        if args.suite == "groups": labels = ("work.alias", "other-user")
        if args.suite == "about":
            # Windows adb text decoding can expose Compose Chinese nodes as
            # replacement/mixed-codepage glyphs. Keep the ASCII app title and
            # require one of the observed empty-state encodings; do not dump or
            # normalize the entire hierarchy.
            labels = ("Xallor",)
            about_empty_state = ("暂无令牌", "δ����", "��������", "����", "未����")
        if all(label in xml for label in labels) and (args.suite != "about" or any(label in xml for label in about_empty_state)):
            (output / "cold-start-ui.xml").write_text(xml, encoding="utf-8")
            restored = True
            break
        time.sleep(1)
    health("events-after-cold-start.log")
    resume_tests = 0
    if args.suite in ("manual", "brand"):
        resumed = run("shell", "am", "instrument", "-w", "-r", "-e", "class",
                      "com.xallor.app.BrandResumeTest" if args.suite == "brand" else "com.xallor.app.ManualEntryResumeTest",
                      f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner", timeout=120)
        (output / "cold-start-parameters.log").write_text(resumed, encoding="utf-8")
        assert re.search(r"OK \(1 test\)", resumed) and "FAILURES" not in resumed and "INSTRUMENTATION_FAILED" not in resumed, "Cold-process parameter verification failed"
        health("events-after-parameter-reopen.log")
        resume_tests = 1
        if args.suite == "brand":
            collect_fixture("brand-resume.json")
            assert json.loads((output/"brand-resume.json").read_text())["passed"] is True
    assert restored, "Expected UI was not restored after force-stop and cold start; inspect cold-start-dump logs"
    summary = {"tests": int(match[1]) + resume_tests + privacy_tests, "primaryFlowTests": int(match[1]), "diagnosticPrivacyTests":privacy_tests,"failures": 0, "coldStartRestored": restored,
               "coldProcessParameterTests": resume_tests,
               "passed": True, "suite": args.suite, "detailInputMode": args.detail_input_mode,
               "api": run("shell", "getprop", "ro.build.version.sdk").strip(),
               "device": args.serial, "apkSha256": hashes, "seconds": round(time.monotonic() - started, 2),
               "scope": "Real local APK/Keystore/groups/search/SAF backup/clipboard, durable deletion/Activity recreation/expiry. Account crypto interoperability on ART. Raster QR fixture migration commit and emulator camera permissions/frames. Application lock OFF. No official Google export, physical camera, backend, login UI or biometric claim."}
    if args.suite == "backup-invalid":
        reopened_pid=run("shell", "pidof", PACKAGE).strip()
        assert original_pid and original_pid.isascii() and original_pid.isdigit() and reopened_pid.isascii() and reopened_pid.isdigit() and original_pid!=reopened_pid, "Expected distinct real app process"
        summary.update(firstPid=original_pid,reopenedPid=reopened_pid)
        summary["scope"]="One Android real Downloads/SAF: tampered tag, truncation, unknown envelope and authenticated unknown document rejected with unchanged ciphertext/canonical public vault; password cleared and return works. Valid control merges with existing entry, then force-stop/cold UI from distinct PID. App lock OFF, no backend, physical/other providers/disk-full/power-loss claim."
    if args.suite == "manual":
        summary["scope"] = "One Android: actual manual advanced form, validation/reset/collapse, encrypted save, Activity recreation, force-stop cold restoration and separate-process RFC OTP/URI/parameter assertions. Application lock OFF. No other local suite, backend, real camera, system-authentication or two-device claim."
    if args.suite == "copy":
        summary["scope"] = "One Android: actual add/edit/code/URI/PNG clipboard/delete/undo and cold restoration. Attached stale-render UI action exercised across a real wall-clock boundary with Compose frames paused; live-positive/deleted-denied/restored-positive App codeForCopy entry checks preserve the clipboard probe. Detached Foundation actions are not replayed. Application lock OFF. Not backend, system authentication, physical device or full local regression."
    if args.suite == "about":
        summary["scope"] = "One API 30 AOSP Android: actual about/privacy/license UI, case-insensitive component search, full license body and back navigation, support email clipboard, absent email handler, pending store/community and recreation/cold start. Actual bundled license catalog and every body hash verified. A separate rapid actual-touch case confirms search focus while initial IME is hidden, stable hidden detail and single-Back navigation. Two Android bitmap boundary tests. Two real MediaStore tests: public fixture QR save/read/decode from production panel, injected write failure/retry and failed encoder cleanup. Email Intent is separately intercepted as a routing contract; no real composer, email delivery, store review or community join claim. Application lock OFF."
    if args.suite == "brand":
        summary["scope"] = "Actual installed 13-brand light/dark drawable rendering and bundled source licenses; native manual selection, edit/cancel/auto/letter, rename preserving override, encrypted reopen and distinct-process restoration. App lock OFF. Resource galleries are not complete theme/width/UI/TalkBack or cloud sync acceptance."
    if args.suite == "groups":
        summary["scope"] = "One Android: actual group create/rename/duplicate rejection, detail account editing, fuzzy search, group deletion preserving credentials and cold UI restore. Application lock OFF. Not backend, two-device, full visual or full local acceptance."
    (output / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
