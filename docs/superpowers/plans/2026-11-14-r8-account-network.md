# R8 Account Network Implementation Plan

> 历史计划（2026-11-14）：该计划中的targetSdk36和API30假设不代表当前构建。当前target37与分阶段设备结果见[依赖与目标平台升级](../../dependency-target-upgrade-2026-11-18.md)；未完成的公网、真机和发布边界仍按当前验收矩阵执行。

> **For agentic workers:** Use superpowers:executing-plans task by task. Only the already-authorized independent review chat may review in parallel; no concurrent Gradle/AVD. Steps use checkbox syntax for tracking.

**Goal:** Verify configured R8 account, encrypted sync and cancellation through ordinary UI against a real production JVM and local SMTP, preserving default product TLS policy.

**Architecture:** A new dedicated AOSP API30 AVD receives an ephemeral system CA before the product is installed. After unroot, an independent UID drives the configured release through a local TLS forwarding proxy; a host-owned bridge supplies only real SMTP messages to that driver's temporary files. TLS environment tests precede business tests and never substitute for them.

**Tech Stack:** Kotlin/Android UIAutomator/JUnit4, Python3.12 stdlib TLS and cryptography49 from `scripts/requirements-crypto.txt`, JDK17 production ServerMain/CIO/SQLite/Angus SMTP, existing Gradle strict locks and R8.

**Spec:** `docs/superpowers/specs/2026-11-14-r8-account-network-design.md`.

## Global Constraints

2026-11-16取消专项：同9e/ff0、新7a0驱动，基础+四种App动作5业务/4环境限定过；有B不同seed数据/OTP先于release、真实系统PIN Home及syncOFF localedit/logout保留，两个云cipher/version不变和0PUT，全清理/SDK过。247工程246pass/1权限skip，CI只static。新driver完整扩展回归在邮箱恢复cold am start -W系统timeout拒绝，根因未证明，targeted不覆盖该失败，不继承旧driver完整回归。准确路由、写失败/回调边界见`docs/release-account-cancel.md`。

2026-11-15证书/响应增量：同9e产品/ff0服务端，新4c54驱动最终8业务+4环境通过，包含两个产品证书负例及同安装freshPID正常重试。独立观测窗口中bad SAN握手1/alert0、unknown issuer alert1，HTTP均0；正常各7。精确marker的host生产响应暂停/原字节释放/云解密通过，不能当App取消/晚身份证明。236工程235pass/1权限skip，全清理/SDK后验过。原alert-only错误拒绝与未绑定marker版本分开保留；见`docs/release-account-tls.md`。

2026-11-15恢复增量：同9e5产品/ff0服务端，新c4a20驱动实际4业务（注册/密码空安装/邮箱+密码/邮箱+已保存恢复密钥）51.168/34.974/51.293/28.341秒通过，4默认TLS环境控制另计。真实SMTP3、独立Python解密实际云上传、JVM26180→32848后原/新会话同密文版本，以及各恢复后再次独立核云内容通过。全清理/SDK后验过，224工程项223pass/1权限skip。仅API30/AppLock OFF/defaultSync ON/公开单令牌无分组；其余完整Task2–4继续，见`docs/release-account-recovery.md`。

2026-11-15正式CLI增量：`android-release-account-tests.py`已接生产fixture/SMTP桥/默认TLS环境和独立UID；最后版本native-03实跑1项48.558秒、4环境控制、全部自有清理/SDK/宿主后验通过，220工程项219pass/1权限skip。新增独立CI job及actionlint静态通过，Linux/远端未执行。原型脚本不再是唯一入口；Task2完整主机集成/响应barrier与Task3其余矩阵仍开放，原任务checkbox未整项关闭。runbook为`docs/release-account-cli.md`。

此前原型检查点（历史保留）：Task1的四项默认信任环境控制已实际通过，机制改为原138CA+1临时bind视图，常规remount路径的所有拒绝保留。Task2已有真实生产分发/SMTP/TLS及case桥模块、JVM隔离/材料清理回归，宿主挑战重启验证通过，当时正式编排CLI仍缺。Task3同一业务切片两次通过28.984/38.334秒。当前状态以上方CLI增量和runbook为准；其余unchecked仍表示完整范围未关闭。

- UI contract: `outputs/当前产品与UI规范.md` v0.38; no account deletion in first release.
- minSdk30, targetSdk36, compileSdk37; normal production HTTPS/default trust/hostname checks remain.
- No public domain/SMTP tests or deployment/store publication. Only owned emulator/server/processes and generated `.test` identities.
- Root is permitted only for the new trust environment bootstrap, before product installation; acceptance adb UID must be2000 and product non-debuggable.
- No product-private file reads, debug hooks, CA embedded in release, trusting all certificates, relaxed health/timeouts or event clearing.
- Source, each actual APK/driver, runtime and evidence are separately hashed; historical tests stay with their original artifacts.

## Task 1: Default-trust environment with real TLS controls

**Files:** Create `scripts/android_release_tls.py`, `scripts/tests/test_android_release_tls.py`, `device-tests/src/main/java/com/xallor/device/tests/TlsEnvironmentTest.kt`; modify `device-tests/src/main/AndroidManifest.xml` to add INTERNET only to the driver.

**Interfaces:** `system_ca_path(subject_hash: str) -> str` accepts exactly8 lowercase hex characters and returns `/system/etc/security/cacerts/<hash>.0`. `create_certificates(directory: Path) -> CertificateSet` creates one trusted root, a valid IP-SAN127.0.0.1 leaf, a wrong-SAN leaf and an unrelated-root leaf; all private keys stay in the owned runtime directory. `TlsFixture` binds only127.0.0.1 and exposes `port`, `set_certificate(mode)`, `counts()` and `close()`; modes are `valid`, `wrong-san`, `untrusted`.

- [x] Write and run semantic tests before implementation:

```python
def test_target_cannot_escape_the_system_ca_directory(self):
    for value in ('../x', 'abcd.0', 'ABCDEF12', '', '123456789'):
        with self.assertRaises(ValueError): system_ca_path(value)
    self.assertEqual('/system/etc/security/cacerts/1234abcd.0', system_ca_path('1234abcd'))
```

Also use real Python TLS sockets to require a valid trusted chain/SAN success and wrong-SAN/untrusted-root failures. The proxy backend is a separately bound local HTTP endpoint; certificate failures must not increment its forwarded request count.

Run `python -B -m unittest discover -s scripts/tests -p test_android_release_tls.py -v`, retain red then green. Generate certificates with cryptography; SHA256 signatures, BasicConstraints CA/leaf correct, IPAddress SAN for127.0.0.1, validity limited to the acceptance period. Derive Android's old subject-name filename using a verified OpenSSL-compatible hash, and verify the actual Android trust result rather than accepting the filename alone.

- [x] Create dedicated `xallor_tls_api30_bind` from the complete default x86_64 image. Record image/engine/config hashes. Following rejected writable-system/remount attempts, use the verified ordinary read-only boot with `-no-snapshot -no-window -gpu swiftshader -memory 2048 -cores 4`; no other emulator/build may run.
- [x] Install only the independent driver and first demonstrate the generated unknown CA is rejected. Force-stop the driver between trust/certificate changes. Record only error class/status and certificate SHA256, not key bytes.
- [x] Verify no product package is installed, root only to copy original roots plus one generated root to a newly owned directory, chmod0644/chcon and bind the temporary CA view. Refuse an existing filename. Record every bootstrap change. Unroot, wait for the same device and assert `id -u == 2000`. No remount/verity retry.
- [x] Through adb reverse owned mappings, run `TlsEnvironmentTest` using normal `HttpsURLConnection`: valid trust succeeds; wrong SAN and unrelated issuer fail. Require current system health and cleanup. Hash original SDK system images again after shutdown; reject any base-image drift. Preserve failures and stop business progression if the environment cannot prove all controls. Final formal CLI native-03 adds observed-tree and visible-host/OS-listener exit checks.

The preflight proof schema includes `bootstrapRootUsed`, `acceptanceAdbUid`, productInstalledDuringBootstrap=false, chain/hostname results, independent backend forwarded counts, image hashes and resource cleanup. It must explicitly label itself environment-only.

## Task 2: Production service, SMTP and bounded control bridge

**Files:** Extend `scripts/android_release_tls.py`; implement bridge as `scripts/release_code_bridge.py` and `scripts/tests/test_release_code_bridge.py`, production ownership as `release_account_fixture.py`, independent reader as `release_account_oracle.py`; CLI is `scripts/android-release-account-tests.py`. Reuse installed distribution `server/build/install/server` or the frozenff0e ZIP with exact SHA rather than AndroidAccountHarness.

**Interfaces:** `AccountFixture.start(runtime: Path) -> FixtureEndpoints` returns TLS18443 mapping metadata, bound backend/SMTP ports and a host-only control capability. `deliver_driver_message(case_id: str, sequence: int, email: str, purpose: str, code: str)` writes a single-use message only under the driver's own `files/account-bridge/` through run-as driver. `close()` independently attempts mapping removal, process termination, listener closure and transient-material deletion; one failure must not skip the rest.

- [x] First test duplicate sequence, wrong case/email/purpose, late delivery, oversized message and malformed path rejection. The bridge accepts only an existing pending request; no arbitrary paths. Tests cover actual driver-owned file replacement, strict ADB path/size boundaries, response hold identity/marker, and cancel/management stage replay.
- [x] Fork the production entry with generated32-byte secret, owned SQLite database, bind127.0.0.1 and explicit fixture-only `XALLOR_SMTP_STARTTLS=false`, `XALLOR_ALLOW_LOCAL_SMTP=true`, SMTP host127.0.0.1. The receiver implements real SMTP/MIME and provides the actual recipient/code/purpose. Do not claim SMTP TLS or public delivery.
- [x] Forward TLS requests faithfully to this production HTTP service. Preserve real status/body semantics and size bounds. Support holding an actual received server response behind a host-owned barrier; do not replace auth/sync replies with fake success JSON. Log only safe method/route identifiers, counts and body digests, never credentials or full query/body. Final host control binds the independent request marker, strips it before production, compares upstream/client status/body length/SHA, and independently decrypts the actual UI-uploaded cloud payload.
- [x] Native driver requests a code through UI, then writes a pending bridge descriptor with case/sequence/email/purpose. Host retrieves the matching real SMTP message and sends it to the driver's private one-time slot. Native consumes exactly once and clears the slot. Cleanup clears all driver bridge files even after assertion failure; runtime and private keys are excluded from evidence exports. Actual registration/login sequences1→2→3 passed in recovery-01.
- [x] Exercise the full fixture in host integration tests: real production registration and stored-session restart; actual SMTP flow and TLS forwarding; forwarded bytes/status unchanged. These tests validate the fixture and do not count as Android release UI success. Host enrollment final creates two real SMTP-registered, distinct-seed scopes/clouds and retains their old sessions/cipher/version across production JVM restart; marker hold separately verifies exact original body/status before independent cloud decryption.

## Task 3: Configured R8 UI and sync matrix

**Files:** Create `device-tests/src/main/java/com/xallor/device/tests/ReleaseAccountDriver.kt`, `ReleaseAccountUiTest.kt`, `ReleaseAccountSyncTest.kt`, `ReleaseAccountCancelTest.kt`; extend the explicit release account host runner. Product source changes only if a real defect is reproduced, with its own red/green evidence.

- [x] Build a new candidate, preserving e07 and its original scope. The configured 9e5 fixture-origin release and current independent drivers are hash-bound; local release/lock/backup regressions and all account-network runs record their own APK/driver/server SHA. The expanded new-driver recovery run remains a rejected timeout case; this checkbox does not claim the complete matrix.

```powershell
. ./scripts/dev.ps1
./gradlew.bat --dependency-verification strict --no-daemon --no-parallel --max-workers=1 '-Dorg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=512m' '-Pkotlin.compiler.execution.strategy=in-process' '-PaccountOrigin=https://127.0.0.1:18443' :app:testReleaseUnitTest :app:assembleRelease :app:lintRelease :device-tests:assembleDebug
python scripts/prepare-release-test.py --output evidence/local/r8-account-signing
```

Audit the actual signed APK manifest/permissions, release runtime legal texts and unchanged signature payload; record BuildConfig source/input origin and artifact SHA. This is a fixture-origin candidate, not a public production endpoint configuration.

- [x] Drive ordinary UI: initial settings→登录/注册→创建账号, fill邮箱/验证码/密码 from the real bridge, keep account sync default ON, save the visible recovery material through the normal copy UI. Create a public manual TOTP and group, observe cloud-copy list and an independent authenticated client reading/decrypting the committed payload. Assert actual OTP/issuer/account/group metadata; never read the product sandbox. Accepted in management-12 grouped stage with two real tokens/Release group and independent cloud shape checks.
- [x] Exit/login using password; force-stop only the product and require a different PID with actual persisted account/OTP UI. Restart the real production JVM with the same database/secret and repeat authenticated read. Explicitly turn sync OFF, change local data and prove no upload; cloud copies remain and the separate clearing control is still required. Accepted across management-12 offline/reset-login/local-cold stages, plus recovery/cancellation matrices; expanded full-driver regression timeout remains open.
- [x] Exercise code login with a wrong code negative, a real new delivered code, and the required cloud-data password/recovery-key unlock. Wrong unlock/cancel must not show cloud tokens; correct saved key may restore. Email identity alone must not be reported as successful decryption. Verified API30 fresh owned installs, AppLock OFF/defaultSync ON: both email unlock methods reject wrong materials and Back-to-home stays empty; correct password/key restores actual OTP and survives a different PID.
- [x] Through UI edit/delete cloud entries and clear cloud with real reauthentication. Verify generation/epoch behavior through a separate authenticated client, and that old grant/in-flight operations cannot resurrect cleared copies. management-12 accepted UI edit revision6, delete tombstone revision7, clear generation/epoch/revision reset, old read/prepared write/old authorization/current-CAS/fresh implicit authorization rejection.
- [x] Hold a real response, leave/Home/logout/change account, then release it: require no old sensitive surface or cross-identity writes. App lock stays per-operation and the existing wrong/cancel/PID checks are retained. Use actual Android PIN UI when required; no shell credential bypass. Verified targeted API30 GET account/keys (Back, B commit before release, Home lock ON with real Settings/PIN) and GET sync/snapshot (syncOFF local alias edit/Back/logout, local preservation); A/B clouds remain unchanged,0PUT. Switch/logout cancellation closes old socket, not proof of accepted/decoded stale callbacks. Other operation/queued-callback/OS/lock combinations and the rejected new-driver full regression remain open.
- [x] Force a fresh product PID/connection before certificate-mode negative tests. Unknown issuer and trusted wrong SAN must fail from the same APK while proxy HTTP-forward count stays unchanged. Restore valid certificate and verify a legitimate retry succeeds. No app trust/cleartext switch is allowed. Actual API30 9e product/4c54 driver: zero-forward negatives, real TLS peer observations, same-install/fresh-PID valid retries and independent cloud OTP/cold persistence passed. ClientHello alone is not a certificate/exception proof; the controlled full before/after matrix is required, and unknown issuer still requires an explicit certificate alert.

Each group writes a redacted proof with exact product/driver hashes, case ID, native JUnit, backend independent checks and all cleanup results. A failed group stays failed; no automatic retry or timeout extension.

## Task 4: Workflow and evidence governance

**Files:** Modify `.github/workflows/verify.yml`, `docs/release-validation.md`, `docs/acceptance.md`, `docs/current-state.md`, `docs/progress.md`; add the targeted runbook `docs/release-account-validation.md`.

- [x] Add an explicit local TLS release-account job only after its native setup has worked. Preserve strict dependency verification, legal/manifest gates and system health rejection. Do not label static actionlint as executed remote CI. All four optional verification flags are configured; local syntax validation only, Linux/remote execution remains unverified.
- [x] Run the relevant Python tests and actual configured R8 matrix, then the unchanged local/lock/backup regressions appropriate to that new APK. 9e/f89d full-03 completes 12 business native + 4 environment controls and all cleanup; the same app/driver local release, lock and backup runs are separately bound below. Python258/257pass/1host-permission skip. Earlier e07 results are not inherited.
- [x] Independent read-only review checks trust/bootstrap scope, absence of product hooks, real service/SMTP usage, identity cancellation assertions, code/material log hygiene and exact evidence. Prior trust/cancellation reviews and the full-03 final saved-evidence review retain explicit limits: unmarked App gates and cancelled sockets are not decoded late-callback proof; review is not security certification.
- [x] Export source with source-package manifest, APK and server artifacts, redacted validation archive, checksum manifest and precise limitations. Actual frozen bundle is deliverables/2026-11-16-r8-full, source commit ccd6c7deec6bf63c4bda9808e8b0afec189860ed, 838 files/source ZIP SHA256 59fce74e0030c85475c3274d99493fe0b7d1a96f1185b4b51f217c3ceee554d7. All source entries match package manifest and source bytes; no independent rebuild of this archive. Public deployment, physical biometrics/camera, higher-OS/APEX trust and remote CI remain explicitly unverified; whole Goal is not complete based on this plan alone.
2026-11-16候选包回归增量：9e5产品/f89d驱动在AOSP30 SwiftShader的release 35.23s、release-lock 52.97s、release-backup 99.09s均通过，均独立绑定APK/driver/证据；其余完整回归矩阵和新驱动扩展回归timeout仍开放。

2026-11-16后续接受：full-03在干净xallor_tls_full_api30完成同f89d显式完整扩展矩阵，26次启动均Status:ok，未使用timeout后观察分支；旧7a0 timeout失败保留、不倒推根因。full-01前置拒绝和full-02 TEMP/JDK失败亦保留。以上勾选仅关闭本计划的限定交付检查，不扩展为全部系统/并发/锁组合或完整Goal。见docs/release-account-full.md；冻结包之后仅更新本计划记录，不把该记录冒充包内源码。
