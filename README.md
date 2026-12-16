# Xallor

Android 16 前台认证修复与新 R8 设备回归见[专项记录](docs/android-api36-entry-auth.md)。各候选结果单独记账，代码治理已闭合，完整发布验收保留独立边界。

现有实现治理已完成（2026-11-19）；[维护升级记录](docs/dependency-target-upgrade-2026-11-18.md)记录本轮依赖、target37、测试框架和设备边界，[闭合审查](docs/reviews/2026-11-18-resource-governance-closure.md)记录前一轮独立验证，[当前状态](docs/current-state.md)是唯一当前入口。新Web/macOS/小程序按用户决定延后（实现未启动）；鸿蒙已有只读适配验证版（[clients/harmony](clients/harmony/README.md)，DevEco 工程可构建，设备运行未验证，iOS 不在范围内）；跨平台仓库定位与准备见[跨平台架构原则](docs/architecture/cross-platform-architecture.md)。历史交付包不会随当前源码自动更新。

Android 优先的独立验证器项目。原生应用、本地加密保险库和真实账号/加密同步后端已实现主体功能，本轮提供有边界的内测候选。真机、生物识别、物理相机、TalkBack、公网SMTP、远端CI和正式发布仍是外部验收项；它们不会被模拟器结果替代。当前R8与debug结果均按APK/driver哈希分别记账，不应当作正式发布包或已完成全平台交付。

## 工程实施入口

11-19维护收口：[升级记录](docs/dependency-target-upgrade-2026-11-18.md)、[lint历史与当前处置](docs/lint-review-2026-11-18.md)和[当前架构总览](docs/architecture.md)反映维护后的源码；原交付包继续冻结，不自动更新。

- [工程架构](docs/architecture.md)
- [鸿蒙（HarmonyOS）适配验证版](clients/harmony/README.md)：用 DevEco Studio 打开 `clients/harmony`；ArkTS 可移植核心对照 Golden Vectors，只读云端保险库；构建、测试、自检与未验证边界。
- [当前状态与下一里程碑](docs/current-state.md)：区分实现、历史验证及未完成验收。
- [独立源码与R8复验](docs/independent-source-build.md)：新目录实际重编译、361项核心/两种App单测、长路径修复及当前release本地设备边界。
- [依赖版本与文件完整性](docs/dependency-integrity.md)：双变体严格锁、SHA256/POM校验、既有运行依赖复核及真实拒绝探针。
- [源码交付与独立目录构建](docs/source-handoff.md)：带逐文件哈希的源码包及复现边界。
- [发布构建与验证](docs/release-validation.md)：R8、实际 APK 门禁、临时测试签名和独立 UID 设备驱动；[当前证据](evidence/release-build-2026-11-03/README.md)区分构建、功能与性能范围。
- [配置 R8 账号验证入口](docs/release-account-cli.md)：真实生产分发/SMTP、默认 TLS 信任环境、独立 UID UI 驱动及自有资源收尾；基础注册切片与可选恢复矩阵，本机实跑与远端 CI 分开记账。
- [R8独立云解密与空安装恢复](docs/release-account-recovery.md)：生产JVM重启、旧/新独立会话核实际密文，以及密码/邮箱加密码或恢复密钥三种真实UI恢复；仅API30/AppLock OFF/defaultSync ON的限定矩阵。
- [R8同包证书与真实响应控制](docs/release-account-tls.md)：实际产品wrong-SAN/未知issuer拒绝、同安装正常重试；精确标记的生产响应暂停/原字节释放为host集成，App取消/晚身份另验。
- [R8晚回复取消与身份隔离](docs/release-account-cancel.md)：Back、切入B账号、同步OFF退出及应用锁Home/真实PIN的限定专项；保留同新驱动完整回归的系统冷启动超时失败，不以专项通过覆盖。
- [完整验收矩阵](docs/acceptance.md)：包含未实现与外部待验证项。
- [本地回归诊断](docs/local-regression-diagnosis.md)：历史冻结包的剪贴板对照与权限窗口诊断；当前API37本地结果以升级记录和对应证据目录为准。
- [上传在途强杀](docs/android-sync-process-death.md)：真实提交后、回执前结束Android进程，新进程重发和实际持久化验证。
- [恢复切换强杀](docs/android-recovery-process-death.md)：应用锁开启、真实独立备份恢复前后两个切换边界及标准路径回归。
- [损坏选择修复强杀](docs/android-selector-recovery-cut.md)：旧库可解密时仍拒绝回退，实际修复前/后中断与完整字节保留。
- [缺失选择修复强杀](docs/android-missing-selector-cut.md)：已有代际却丢失记录时拒绝猜测回退，三种状态六项中断矩阵与标准回归。
- [云账号恢复强杀](docs/android-cloud-recovery-cut.md)：令牌/账号/完整基线的切换、同步偏好及真实请求入口静默验证。
- [Android 设备测试](docs/android-testing.md)：本地/系统认证/真实后端用例与执行边界；[API 30 回归证据](evidence/android-api30-2026-11-02/README.md)记录 15 项本地测试及独立的 2 项高级参数恢复测试。
- [应用锁与系统认证](docs/android-authentication.md)：实现边界、PIN 设备用例与独立测试脚本。
- [已登录账号的应用锁与同步](docs/android-lock-sync.md)：真实PIN、暂缓实际后端响应、锁定后零同步/密文不变及解锁自动合并的设备验收。
- [设备密钥失效恢复](docs/android-key-recovery.md)：独立备份入口、新Keystore包装和原子目录切换；当前debug通过API30无锁屏/恢复专项及恢复后真实账号登录、合并、云端编辑和冷进程继续上传。完整本地回归属于前一候选；仅使用云端材料直接恢复失效库、release等另行验收。
- [云端直接恢复](docs/cloud-recovery-reader.md)：独立于旧设备密钥的密码/邮箱恢复密钥读取、完整同步预览及[新库原子提交](docs/cloud-recovery-commit.md)。Android入口已接通，当前Debug通过API30真实后端、系统PIN两路径及新进程继续同步2项设备测试；release、更多系统和真机另行验收。
- [分组与搜索](docs/groups-and-search.md)：名称规则、删除保留令牌、搜索排名及设备验证。
- [扫码与 Google 迁入](docs/android-import.md)：相机、批次暂存/预览/提交，以及官方导出与真机待验边界。
- [删除与持久化撤销](docs/deletion-and-undo.md)：加密删除记录、10 秒窗口、跨进程恢复和备份隔离。
- [应用锁下的撤销到期](docs/android-locked-undo.md)：真实原期限、存活令牌旧回调、取消认证、窗口内真实解锁撤销及新进程保留删除。
- [删除在途与应用锁](docs/android-delete-inflight-lock.md)：真实索引文件锁、已提交而UI尚未继续的锁定，以及冷进程结果。
- [删除暂存与提交后的强杀](docs/android-delete-commit-cut.md)：新对象/临时索引、即时见证、实际结束进程、Activity前指纹及正常写入/GC。
- [取码与复制周期边界](docs/token-copy.md)：按点击时刻重新计算、拒绝已删除条目和真实剪贴板验证。
- [文本剪贴板寿命](docs/text-clipboard-lifetime.md)：保留原截止、前台补清理、跨进程边界、QR发布线程及平台限制。
- [关于应用、联系与社区](docs/about-app.md)：真实版本、邮箱复制/邮件路由、商店和社区配置、公开社区二维码保存；[设备证据](evidence/about-app-2026-11-02/README.md)逐次记录验收范围。
- [隐私与许可页面](docs/legal-pages.md)：描述当前数据行为，离线查看实际运行依赖许可；[第三方清单](third-party/README.md)包含原始声明、构建门禁和对应源码。
- [账号密钥协议](docs/account-key-protocol.md)：密码认证与解密用途隔离、独立恢复钥、跨实现测试向量。
- [账号后端与运维](docs/server-account.md)：真实 HTTP/SQLite/SMTP、登录会话、密钥包原子更新、分发包与备份恢复命令。
- [Android 账号网络接入](docs/account-client.md)：共享生产客户端、严格响应校验、取消与身份绑定，以及模拟器对真实后端的测试入口。
- [原生账号与加密会话](docs/android-account.md)：注册、密码/邮箱码登录、恢复解锁、改密码、昵称、退出与进程重启恢复。
- [加密快照同步协议](docs/sync-protocol.md)：真实 HTTP/SQLite 快照、版本竞争、幂等、清云与备份恢复代次。
- [客户端同步合并](docs/sync-merge.md)：三方合并、删除与分组历史、显式冲突选择、同步快照/AEAD。
- [同步持久队列](docs/sync-journal.md)：原子提交记录、未知结果请求恢复、晚到回执/关闭/代次保护。
- [同步执行器](docs/sync-runner.md)：有界网络协调、原请求恢复、CAS 自动重合并及真实服务验证；原生冲突选择已接入。
- [Android 自动同步](docs/android-auto-sync.md)：账号与存储绑定、串行刷新、关闭取消、自动上传与远端更新。
- [原生布局矩阵](docs/android-layout.md)：真实 Android 宽度/字号/主题、长账号与 8 位令牌、导航语义和可达性。
- [大保险库性能](docs/android-performance.md)：1000 条真实加密令牌的页面加载、搜索、滚动和刷新采样，明确 debug 模拟器与 release 真机的区别。
- [清云与旧会话](docs/android-cloud-reset.md)：真实双Android验证代次拒绝、重新登录不隐式重建、明确恢复和冲突合并。
- [两端同时在线](docs/android-concurrent.md)：真实双AVD/HTTP/SQLite的同条目编辑、离线编辑对删除、明确冲突选择及加密重读；系统锁/更多系统另验。
- [双 Android 恢复](docs/android-two-device.md)：两个独立 AVD、密码/恢复密钥换机、邮箱解密门槛、冷启动修改和删除收敛。
- [资料在途锁定与网络关闭](docs/android-profile-lock.md)：真实公开TLS、旧写回拒绝、关闭资源回收及可移除离线变体的当前候选证据。
- [可选平台资料扩展](docs/profile-extension.md)：独立 hook、GitHub 适配器、加密资料/本地 TTL 与 Android 接线；已有指定版本的在线和移除扩展离线设备证据，新依赖回归按验收矩阵另列。
- [原生冲突页面](docs/android-conflicts.md)：两侧预览、分步保存、重复项选择、明确确认及过期保护。
- [Android 云端副本](docs/android-cloud-copies.md)：云端卡片管理、未确认请求重试/放弃、重新认证与明确恢复同步。
- [持久化冲突处理](docs/merge-review.md)：来源和分步选择加密保存、稳定计划 ID、明确确认、旧选择拒绝与原子上传排队。
- [Android 保险库迁移](docs/android-vault-migration.md)：原生读写已接入事务存储，旧密文保留校验和中断恢复。
- [核心格式与输入限额](docs/formats.md)
- [实施记录](docs/progress.md)

当前模块：`core/model`、`core/otp`、`core/import`、`core/crypto`、`core/vault`、`core/backup`、`core/account`、`core/account-client`、`core/sync`、`protocol`、`server`（Kotlin/JVM）和 `app`（原生 Compose）。原生账号、自动同步、冲突处理和云端副本均已接通；本轮API30/API37的本地、同步、布局、系统锁、恢复强杀和R8受保护流程按哈希分别验证。高版本之外的真机/生物识别/物理相机、官方Google导出和正式发布仍待外部验收。HTML原型继续作为视觉参考，详见[验收矩阵](docs/acceptance.md)。

使用 JDK 17 和 Python 3.11+ 执行（根 `check` 包含编译测试签名检查，防止JUnit静默漏执行；可用 `-PpythonExecutable=绝对路径` 指定Python）：

```powershell
./gradlew.bat -PcoreOnly check jacocoTestReport
python scripts/test-summary.py
```

Windows 可选的隔离工具安装（只写 `.tools/`，不修改全局 PATH）：

```powershell
python scripts/bootstrap-tools.py
. ./scripts/dev.ps1
./gradlew.bat -PcoreOnly check jacocoTestReport
```

JUnit XML 位于各模块 `build/test-results/test/`，JaCoCo 报告位于 `build/reports/jacoco/test/`。GitHub Actions 已配置核心/服务端 Windows/Linux 检查、服务分发打包和 Android 构建、lint、API 30/35/37 模拟器测试；本地通过不等于远端 CI 已执行。工具归档和密钥不提交版本控制。当前依赖及target37迁移见[升级记录](docs/dependency-target-upgrade-2026-11-18.md)。

后端分发包使用 `./gradlew.bat -PcoreOnly :server:distZip` 构建，输出 `server/build/distributions/server-0.1.0-dev.zip`。配置真实 SMTP 和独立服务端秘密后可在本机运行，详见[启动、协议及恢复说明](docs/server-account.md)。服务端测试中的生产进程从安装分发目录加载 JAR，实际执行注册、重启和备份恢复；不代表 Android 全链路已验收。

Android 构建与设备验证（SDK 配置及验收边界见[设备测试说明](docs/android-testing.md)）：

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :device-tests:assembleDebug :app:lintDebug
python scripts/android-device-tests.py --serial emulator-5554 --reset-test-data
python scripts/android-auth-tests.py --serial emulator-5554 --reset-test-data
python scripts/android-undo-tests.py --serial emulator-5554 --reset-test-data
# 编译真实账号测试服务，再验证 Android 网络/加密至本机后端：
./gradlew.bat :server:deviceHarnessClasspath
./gradlew.bat --stop
python scripts/android-account-http-tests.py --serial emulator-5554
python scripts/android-account-http-tests.py --serial emulator-5554 --ui --reset-test-data --output evidence/local/android-account-ui
python scripts/android-account-http-tests.py --serial emulator-5554 --sync --output evidence/local/android-sync-http
python scripts/android-account-http-tests.py --serial emulator-5554 --runner --output evidence/local/android-sync-runner
python scripts/android-account-http-tests.py --serial emulator-5554 --auto --reset-test-data --output evidence/local/android-auto-sync
python scripts/android-account-http-tests.py --serial emulator-5554 --conflicts --reset-test-data --output evidence/local/android-conflicts
python scripts/android-account-http-tests.py --serial emulator-5554 --cloud --reset-test-data --output evidence/local/android-cloud-copies
python scripts/android-account-http-tests.py --serial emulator-5554 --cloud-recovery --reset-test-data --output evidence/local/android-cloud-recovery
```

测试脚本明确清空所选模拟器的 `com.xallor.app.debug` 测试数据，拒绝物理设备序列号。APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，设备证据位于 `evidence/local/android/`。

系统认证脚本另外检查模拟器属性，只在没有现有凭据时设置公开测试 PIN，并在 finally 移除自己设置的 PIN。使用专用 AVD，各设备脚本串行执行。系统认证报告保存到 `evidence/local/android-auth/`，不等同于物理生物识别验收。

## 项目入口

- [当前产品与 UI 规范](outputs/当前产品与UI规范.md)：开发优先阅读，历史规划按此收敛。

- [交互原型](outputs/ui-prototype.html)
- [开发规划书](outputs/开发规划书.md)
- [平台资料更新扩展规划](outputs/平台资料更新扩展规划.md)：独立 hook、GitHub ID 补全与后台名称更新；模块与 Android 接线已实现，真实改名、物理扫码、系统锁等完整组合仍待验收。
- [UI 开发交接](outputs/UI开发交接.md)：后续版本覆盖对应旧规则。
- [交付说明与验证记录](outputs/交付说明与验证记录.md)
- [图标来源](outputs/图标来源.md)
- [二维码组件来源](outputs/二维码组件来源.md)

## 本地预览

在项目根目录执行：

```powershell
python -m http.server 8766 --bind 127.0.0.1 --directory outputs
```

打开 http://127.0.0.1:8766/ui-prototype.html 。

HTML 原型只使用演示数据，请勿输入真实密钥。URI / 二维码复制接入浏览器剪贴板；原型不承载 Android 认证、持久化存储、真实 OTP 或文件备份。原生实现进展见上方工程入口。原型内可选登录、默认同步开关和换机恢复仍为内存演示，未接入认证或云服务。

## 目录

- `outputs/`：原型代码、开发文档、第三方许可证及各版本界面截图。早期截图保留设计历史，当前页面以 `ui-prototype.html` 为准。
- `work/`：本机保留的历史迭代脚本、原始图标资源和原型旧版本；不进Git或源码包。历史修改脚本不是构建步骤，不应对当前原型重复批量运行。
- `work/migration-manifest.json`：本次迁移的 84 个原始文件及 SHA-256 校验值。
- `core/`：正式应用的 Kotlin 核心模块与测试。
- `app/`：Android Compose 应用、Keystore 平台实现及设备测试。
- `clients/harmony/`：HarmonyOS 适配验证版（DevEco 工程：`entry` HAP + `core` HAR 可移植 ArkTS 核心）。
- `device-tests/`：独立进程 UI 驱动，可在目标应用 force-stop 时继续运行；不包含产品功能。
- `protocol/`：共享账号协议 DTO 和有界密钥包格式；`protocol/vectors/` 为语言无关 Golden Vectors（OTP、XALE）。
- `server/`：Ktor/SQLite/SMTP 账号服务、独立运维命令及真实集成测试。
- `docs/`：工程架构、格式、验收与实施记录。
- `scripts/`：工具安装、会话环境、测试报告汇总。
- `evidence/`：本机历史执行记录，约5.4GB，可能含测试运行数据，默认仅提交目录说明；按[证据规则](evidence/README.md)单独整理。

2026-10-29 从原对话工作目录迁入本项目，保持原有相对路径。


## 独立备份文件校验工具

`release-backup`及包含其oracle的完整工程脚本测试需Python3.11+和独立加密依赖；它们不进入Android/后端运行包。建议建项目内venv，再以官方PyPI轮子固定摘要安装：

```powershell
python -m venv .tools/crypto-oracle
.tools/crypto-oracle/Scripts/python.exe -m pip --isolated install --disable-pip-version-check --no-cache-dir --index-url https://pypi.org/simple --only-binary=:all: --require-hashes -r scripts/requirements-crypto.txt
.tools/crypto-oracle/Scripts/python.exe -m unittest discover -s scripts/tests -p 'test_*.py'
```

POSIX使用venv的bin/python。协议/实际文件/独立UID与当前失败及验收边界见[正式构建备份验证](docs/release-backup-validation.md)；这不等于产品、硬件或公网邮箱已完整验收。
