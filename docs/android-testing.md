# Android 构建与设备验证

当前阶段是本地功能验证，不等于完整产品发布。源码与验收清单以当前工程为准；HTML 原型中的账号、同步和恢复演示不能当作原生实现。

## 本地环境

JDK 17、Gradle Wrapper 9.3.1、AGP 9.1.1、Android SDK 37.0、build-tools 36.0.0。Windows 可运行 `python scripts/bootstrap-tools.py`、`. ./scripts/dev.ps1` 和 `./scripts/setup-android.ps1` 安装/启用项目内工具。SDK 安装使用固定版本 CLI 23 的 `android sdk install` 和斜杠包名，禁用工具遥测，并核对实际文件；历史 `sdkmanager.bat` 的退出码不能单独证明安装成功。SDK 许可按工具提示处理。工具只写 `.tools/`，不修改全局 PATH。

AVD 使用 API 35 Google APIs x86_64；Windows WHPX、Linux KVM 提供硬件加速。创建专用测试 AVD，不把真实账号导入测试包。如果命令行工具位于 SDK 外，检查 AVD 的 `image.sysdir.1` 是否相对于 Android SDK（`system-images/android-35/google_apis/x86_64/`），避免工具推导出重复的 SDK 路径。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :device-tests:assembleDebug :app:lintDebug
./gradlew.bat --stop
adb devices
python scripts/android-device-tests.py --serial emulator-5554 --reset-test-data
python scripts/android-auth-tests.py --serial emulator-5554 --reset-test-data
python scripts/android-undo-tests.py --serial emulator-5554 --reset-test-data
```

脚本只允许显式 emulator 序列号，安装本工程 debug APK 和 instrumentation APK，清空 debug 包测试数据，注入公开 RFC 密钥。它解析 instrumentation 的测试结果而不只看 adb 退出码，并在设备测试后执行 force-stop、冷启动及 UI 恢复检查。失败时直接退出，不自动重试掩盖失败。

完成构建后停止空闲 Gradle daemon，减少与模拟器争用内存。2026-11-02 曾出现测试包 `com.xallor.app.debug.test` 在系统绑定阶段启动 ANR，弹窗遮住后续系统交互；当时宿主可用内存不足 1 GB。保留失败日志/ANR 堆栈后才清理测试进程并重跑同一 APK，不将这类失败静默重试或计入成功。内存压力是当时的环境观察，不据此认定所有 ANR 的根因。

## 证据与边界

`--suite large-vault` 运行 [1000 条加密令牌专项](android-performance.md)，包括搜索结果重排、分组切换归首和自然倒计时期间保持滚动位置。独立 CI 任务 `android-large-vault` 保存功能断言与原始性能样本；不以 debug 模拟器通过替代 release 真机性能。

- `evidence/local/android/instrumentation.log`：安装应用的真实设备测试结果。
- `evidence/local/android/summary.json`：测试数量、设备 API、APK SHA-256、进程冷启动结果。
- `evidence/local/android/local-vault-flow.png`：仅测试中临时清除 `FLAG_SECURE` 后截图；正式应用保持窗口保护。
- `evidence/local/android/cold-start-ui.xml`：冷启动后公开测试账号的可见信息。
- `app/build/reports/lint-results-debug.*`：Android lint 结果。

当前本地套件为 15 条测试：4 条 Keystore、2 条 ContentResolver 文件适配、1 条本地 UI、1 条分组与搜索 UI、1 条 QR 栅格解码、1 条迁入与相机流程、1 条持久化撤销/到期清理、1 条账号密钥 Android 互操作、1 条旧保险库迁移、1 条高级手动参数表单、1 条系统文件窗口备份恢复。Keystore 测试使用真实 AndroidKeyStore 与隔离包装文件，验证数据钥重开/重包装、旧别名清理、损坏/超大包装文件及缺失密钥的文件保留。UI 测试明确关闭应用锁，覆盖本地添加、编辑、URI/二维码图片真实剪贴板、删除/撤销、密文文件、分组 CRUD/校验/删除保留参数与令牌、近似搜索/原始账号/别名、SAF 导出/恢复、密码错误与取消不改库、别名与分组和重复项跳过。它们不证明真实生物识别、双设备恢复或云端同步通过。测试数量描述脚本要求，是否通过以当次报告为准。

账号密钥用例在实际 ART 上运行 BC Argon2id/HKDF 与 Android AEAD，解开独立 Python/OpenSSL 公开向量，验证密码改包后密码和恢复码仍可恢复原根钥。记录 `account-keys.json` 的逐次 KDF 耗时、整个测试进程前后 PSS 和最大 Java 堆。PSS 不是 KDF 独占或峰值内存，模拟器不是物理设备基准；此用例不打开登录 UI、不调用后端，不能据此勾选账号/同步 E2E。

`android-undo-tests.py` 另行验证真实跨进程撤销，依次运行 3 条设备用例：首个 app instrumentation 通过 UI 建立公开条目并记录原 ID；独立 `device-tests` 进程在计时操作前启动，执行实际 UI 删除、force-stop/重开正式应用，检查目标 PID 变化并点击“撤销”；最后的 app instrumentation 核对恢复的是原 ID、删除标记及快照已清理。按钮仍经过正式代码的 10 秒单调期限校验。驱动不能修改时钟/期限或代写保险库。报告位于 `evidence/local/android-undo-restart/`，包含各阶段日志、`driver.json` 和恢复后的实际 UI 树。所有设备脚本串行执行。

这一驱动安排用于减少测试框架的启动开销：一次诊断中，第二个 JUnit/Compose 驱动就绪已距删除点击 10.46 秒，撤销入口缺失；尝试命令行驱动时，单独冷启动和 UI dump 分别约 4.6/3.9 秒，也占满窗口。此前失败均保留，不能算通过。独立驱动在删除前启动且在应用终止时持续运行，仅调低自身 UiAutomator 的空闲等待，不修改应用计时器。脚本仍会在真实期限过后或未恢复原数据时失败。独立模块采用 [Android 官方说明中的 self-instrumenting 模式](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview)，当前不是 release 性能基准测试。

迁入用例使用公开 QR 测试图经真实 ZXing 解码后进入 analyzer 同一回调，覆盖乱序/重复/混批、预览取消、部分选择、真实加密入库及 Activity 重建清理。系统权限拒绝/允许与实际模拟器相机分析帧另行验证，并检查释放后重开。脚本在测试前撤销 debug 包相机权限，截图新增 `import-preview.png`。这不等于官方 Google 导出图经物理相机扫描已通过，详见 `android-import.md`。

分组测试还保留 `groups.png` 与 `group-delete.png`；它会在自己的测试开始前重置专用 debug 保险库，使用公开测试种子，随后备份测试再次建立自己的独立数据。分组确认不影响令牌立即删除/撤销的既定交互。详见 `groups-and-search.md`。

独立系统认证套件为 1 条多步骤实际 PIN 流程，使用新的 CryptoObject 操作验证应用锁开启/返回/取消、认证中切到桌面、权限弹窗保留未完成迁入而 Home 清理迁入、导出再次认证、文件窗口返回及关闭锁。`android-auth-tests.py` 仅在无现有凭据的模拟器上建立临时 PIN 并在 finally 清除，不替换已有 PIN。报告及 APK 哈希位于 `evidence/local/android-auth/`；详见 `android-authentication.md`。各设备脚本需串行执行，不能争用同一设备。

备份 UI 测试会重置本应用的专用 debug 保险库以保持独立，使用公开测试密码，并在模拟器 Downloads 中创建 `xallor-device-test-<UUID>.xallor`。文件保留供核查，不上传真实密钥。系统窗口定位兼容 Google/AOSP 英文 DocumentsUI，API 35 Google APIs 和 API 30 AOSP 有各自运行证据；其他厂商文件应用仍需兼容验证。最终冷启动检查的是从文件恢复后的 `backup-alias` 和 `Work` 分组。

账号 UI 另由 `android-account-http-tests.py --ui --reset-test-data` 启动真实宿主 CIO/SQLite/SMTP，并运行原生注册/登录/恢复/改密流程，随后 force-stop 验证独立进程恢复账号和解密能力。共 4 条设备用例，包括 2 条明确独立的取消/损坏边界测试；后者不冒充业务 E2E。命令与安全会话实现见 [原生账号](android-account.md)。此测试入口与普通 `--serial` 网络用例分别计数，不加入当前 15 条本地套件。

当前尚需补齐：其他系统/来电/旋转/真实生物识别、锁定期间异步任务的完整设备矩阵、其他系统/真机及接收应用的完整剪贴板生命周期（图片 provider 的 API 30 进程终止到期专项已通过，见下文）、删除标记压缩与复杂双端冲突、完整 UI 宽度/字体/无障碍矩阵、Google 实际导出二维码、高版本/真机双设备恢复与完整同步组合 E2E。不得以这些单机测试代替剩余验收项。

`android-account-http-tests.py --auto --reset-test-data` 独立运行 4 条自动同步用例：实际 UI/Keystore/真实后端的自动上传、关闭超过轮询周期零请求、远端修改自动刷新和退出保留本地；另有关闭同步/控制器的延迟响应边界、真实 refresh 后串行账号操作边界。只有一台 Android，对端是正式 HTTP 客户端；边界用例单列，不算双设备或应用锁组合验收。实现与限制见 [Android 自动同步](android-auto-sync.md)。

## CI

无扩展离线回归使用独立构建，并运行完整本地套件及冷启动恢复：

```powershell
. ./scripts/dev.ps1
./gradlew.bat -PprofileExtensions=false :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
python scripts/audit-profile-artifact.py --mode disabled app/build/outputs/apk/debug/app-debug.apk
./gradlew.bat --stop
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite local --offline --reset-test-data --output evidence/local/without-profile-offline
```

`--offline` 只接受专用模拟器的完整 local 套件，不用于账号/后端联调。它记录原网络控制，启用飞行模式、关闭 Wi-Fi/移动数据，在套件前及强制停止恢复后确认无默认网络，最后恢复控制；恢复失败不计通过。保留 `offline-network.json` 和系统网络快照。ADB 走宿主连接，这不是抓包或真实蜂窝网络测试。移除扩展的设备结果与开启扩展的在线结果分别记录于 `evidence/profile-device-2026-11-03`；不能互相替代。默认构建仍开启扩展，去掉 `-PprofileExtensions=false` 后重新构建即可恢复默认产物。

`android-account-http-tests.py --conflicts --reset-test-data` 独立运行原生冲突完整流程：实际 UI 编辑两侧、保存选择、未确认不上传、Activity 重建后继续、云端变化废弃旧确认、保留双方及重复项保留一项并收敛。真实 Keystore/生产调度器/CIO/SQLite；另一端是同一 instrumentation 内的生产 HTTP 客户端，尚非双 Android E2E。另有 `:app:testDebugUnitTest` 验证展示模型，CI 单独保存该 JVM 报告。详见 [原生冲突页面](android-conflicts.md)。

`android-account-http-tests.py --runner` 独立运行 1 条 ART 同步执行器测试：正式生产客户端至真实宿主后端、两份不同设备钥的隔离加密文件、提交后回执丢失/关闭重开重试、第二会话恢复与写入、文件收敛、冲突 BOTH 选择持久化/重开/明确确认及同步关闭零请求。它不清空用户当前保险库，只创建并删除自己随机命名的测试目录。只有一台模拟器，不覆盖 UI 自动调度或跨进程/双设备恢复；测试范围与实际状态见 [同步执行器](sync-runner.md) 和实施记录。

`.github/workflows/verify.yml` 配置 Windows/Linux 核心模块检查及 Linux Android 构建/lint/API 35 本地与系统认证设备测试。CI 上传报告、APK 和设备证据；目前只记录本机运行证据，尚无远端 Actions 成功运行记录。


## API 30 与隔离测试连接

`scripts/android_emulator_tests.py` 统一管理专用 AVD、独立本地 ADB 服务、健康门禁、证据与退出；`android-profile-tests.py` 保留兼容入口。它不重启用户的默认 5037 服务。API 30 的安装、路径与证据传输说明见 [较低内存环境记录](android-low-memory.md)，实际内存仍约 2 GiB，不保证低内存主机稳定。

`--suite manual` 包含表单和独立进程参数复核 2 项。2026-11-02 的 `manual-attempt9` 在 API 30 通过，包含 force-stop 冷启动和非 root/无 ANR/crash 门禁；应用锁关闭，不代表本地 15 项、系统认证、后端或双设备全链路。CI 增加 `android-min-api` 任务；配置解析通过，远端尚未执行。

同日 `local-attempt6` 独立通过本地 15 项及 force-stop 冷启动恢复，使用 SwiftShader、2048 MiB、4 核；实际 guest 内存 2028176 KiB。全程非 root，最终系统健康与自有模拟器/ADB 退出检查通过。七张实际截图已查看；高级参数页截图有数字键盘和滚动截断，不代表完整 UI 矩阵通过。两个通过套件使用相同应用 APK、不同测试 APK，精确哈希、失败尝试与边界见 `../evidence/android-api30-2026-11-02/README.md`（外部历史证据目录）。启动观察策略另有 3 项 Python UT，单次查询超时不会重建进程或延长总期限。

后续 [取码周期修复](token-copy.md) 在 `evidence/token-copy-2026-11-02/fixed-local-final/` 再次通过 15 项本地回归及冷启动。原有本地 UI 用例增加实际验证码剪贴板、暂停渲染但保留真实时间的旧回调跨周期、删除后旧回调拒绝和撤销检查；数量仍是 15，不把内部断言另算设备测试。`--suite copy` 可独立执行这一用例与冷启动，`--app-apk` 可指定历史 debug APK；新报告 `token-copy.json` 同样做两端哈希校验。历史 APK 的受控边界失败、初次修复版的撤销定位失败和最终成功均保留。

## 关于应用与公开社区图片

`--suite about` 独立运行关于页/联系弹框和缺处理程序路径、隐私/许可搜索与全文返回、实际 APK 许可索引/全部正文哈希、图片解码边界、真实 MediaStore 保存和受控失败清理。邮件 Intent 被单独拦截检查，不证明邮件发送；社区保存使用公开测试 QR 和生产面板，不证明实际入群。当前要求 7 项测试，成功时收集 8 张截图与 `about-flow.json`、`community-save.json`、`legal-notices.json`、`license-rapid-navigation.json`，全部经过两端哈希核对。失败时单独尝试收集许可返回诊断，不将部分断言计为验收。正式应用保持窗口保护，截图仅由测试对公开数据处理。许可版本的实际结果见 `evidence/legal-pages-2026-11-02/`，历史 5/6 项通过不代表新 7 项通过。

保存功能加入前，`evidence/about-app-2026-11-02/about-final` 的基础 3 项通过（instrumentation 13.626 秒，冷启动通过）；同一 app/test APK 的 `local-final` 本地 15 项通过（279.396 秒，冷启动通过）。两次非 root/系统健康/自有模拟器和 ADB 清理通过。新增保存能力版本的实际结果另行记录，不沿用旧 APK 结果。CI 已添加 about 入口，远端未执行。

社区保存版本在 `community-save-attempt1` 实际通过全部 5 项与冷启动（32.957 秒 instrumentation），系统健康/非 root/自有模拟器及 ADB 清理通过。真实 MediaStore 写入后读回解码公开 QR，注入写入中断后的生产面板重试与待发布记录清理通过；测试删除了自己创建的图片。应用哈希为 12d86fc29b49a2d45ea5f00ae8687f70a4b6536135953cbf07f1b4901909e082；其本地 15 项未重跑，不与基础版混算。保存面板为独立测试内容，实际社区仍未配置。

许可快速点击用例 `LicenseNavigationTest`：从当前控件边界计算屏幕坐标，向 Android 注入触摸事件；第二次点击前搜索框必须已获得焦点、系统 IME 必须仍不可见，否则不计待展开边界通过。点击序列与焦点校验耗时单独记录；不将测试线程同步时间当作产品延迟门槛。详情页在收起后连续 1 秒保持无 IME，并要求单次系统返回到组件列表。测试不强制隐藏键盘、不调用业务导航回调、不以第二次返回补救。该用例是模拟器实际输入事件验证，不代表物理设备触摸/全部输入法；新增 7 项套件结果与历史 6 项分列。


## 二维码图片跨进程到期

`--suite qr-expiry` 运行 3 项：2 项实际 provider/PNG/元数据/只读及异常 URI，1 项不同 UID 授权后读取、未授权拒绝、真实 SIGKILL/重开、原始期限后仍有授权但拒绝读取、再次启动清理。驱动已经运行时才通过签名保护的 debug 夹具准备公开图片并获取权限，不在两个 instrumentation 生命周期之间传递预先授予的权限。夹具只能终止自身进程，不能修改时钟、期限或保险库；驱动必须观察 PID 变化。生产 provider 非导出，release 合并清单排除所有夹具。

2026-11-02 `evidence/qr-expiry-2026-11-02/attempt5` **3/3 通过**，flow 48.72 秒，冷启动专用 AVD 总耗时 125.39 秒，非 root/无 ANR/crash/自有进程清理通过。App JVM 27 项通过、lint 0 错误/15 警告；随后仅夹具/接收测试重建，具体哈希和检查范围见 `../evidence/qr-expiry-2026-11-02/README.md`（外部历史证据目录）。此前权限缺失、扩大导出导致未授权读取、kill 未改变 PID 的失败全部保留。此套件不能替代实际 UI 剪贴板流程、全部接收应用或真机验收，同一最终 app/test APK 的 `local-final` 本地 15/15 和 force-stop 冷启动恢复通过，instrumentation 250.592 秒、flow 270.2 秒、专用 AVD 总 371.0 秒；非 root/系统健康/自有进程清理通过，7 张公开截图与 token-copy.json 两端哈希验证。首页与恢复预览已查看，不算完整 UI 矩阵通过。


## 敏感输入的真实 IME 边界

`--suite ime` 使用独立 `device-tests` APK 中的测试输入法，由 Android 实际绑定，运行 4 项：2 项 Android InputConnection/Editable 边界、1 项恢复密钥/新密码生产组件、1 项实际页面流程。测试输入法只对专用 debug 包的公开夹具工作，报告保存配置/长度/时间，不保存文本；结束时恢复原输入法。普通搜索与服务名称为可读正对照，防止把失效连接当作保护。`--suite ime-flow --app-apk <历史 APK>` 可单独运行页面缺口对照。

2026-11-03 旧 22868 APK 在手动种子上缺少禁止学习标志，并向实际 IME 暴露全部 16 个公开测试字符，按预期失败。修复版 d5573f13d8cf72fb2e864460fd61a66d5e2a771e93e9b526dcc20b216370bd48 在 API 30 专项 4/4 通过（instrumentation 53.271 秒、flow 72.59 秒、AVD 总 162.72 秒），含 14 次实际采样、密码显隐及正常输入/退格。30 项 App JVM 通过，lint 0 错误/15 警告。

同一 app/test APK 的本地 15/15 与 force-stop 冷启动恢复通过（instrumentation 256.489 秒、flow 273.66 秒、AVD 总 418.97 秒）。两轮非 root/系统健康/自有进程清理通过。API 35 专项整体未通过：当前日志有系统短信应用 ANR，页面用例丢失 Compose 层级；历史 DropBox 条目不混作当前故障。其部分断言不算高版本通过。详情及精确 APK、失败记录见 `../evidence/sensitive-input-2026-11-03/README.md`（外部历史证据目录）。

`--suite account-ui` 在统一专用 AVD 管理器中运行既有真实 CIO/SQLite/SMTP 账号用例。此模式的输入和结果改用应用内部 `files/`、非 root `run-as`、base64 和设备/宿主 SHA-256；Android 11 上外部 Android/data 目录的访问失败已保留。其他账号/同步模式仍使用原传输路径，不能据此宣称它们已经迁移或在 API 30 全部通过。

API 30 `account-attempt2` 4/4 通过：主要账号流程 64.194 秒、进程恢复/生命周期 6.589 秒、flow 86.52 秒、AVD 总 170.42 秒。真实后端的注册/密码与邮箱码登录/恢复/改密等页面通过；另有 2 项延迟响应/损坏文件边界，不混称业务 E2E。应用 APK 与敏感输入/本地回归相同，测试 APK 因内部文件路径变更单独重建为 6b158770821181b3a3d8e7aa3e26eb20749e8462ba19082170300623ae80b0af。非 root、系统健康、自有后端/模拟器/ADB 清理和 reverse 移除通过；不代表真实外部邮件投递、云端同步或应用锁开启条件。

官方 AOSP API 35 revision 2 镜像新建 `xallor_api35_aosp`，首次/后续一次冷启动分别 115.31 秒、79.31 秒，均在应用安装前因当前 SystemUI 启动 ANR 被拒绝，应用测试数为零。自有进程清理通过，未清空事件或修改系统包；记录在 `api35-aosp-attempt1/2`。SDK Manager 安装成功，独立 avdmanager 推导 SDK 根目录错误，仅修正生成的相对镜像路径，前后配置和官方目录元数据见 `aosp35-environment`。此路径修正不代表解决设备健康问题，不对同配置继续盲目重试。

## 原生品牌图标与云端选择

```powershell
. ./scripts/dev.ps1
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite brand --output evidence/local/brands --reset-test-data
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite cloud-ui --output evidence/local/cloud-ui --reset-test-data
```

两条命令串行运行并使用新的空输出目录。`brand` 要求实际资源/原生编辑 2 项和 force-stop 后不同进程恢复 1 项全部通过；收集 13 × 2 主题图集、首页/详情及 3 份 JSON。`cloud-ui` 要求已经生成服务端 `deviceHarnessClasspath`，运行真实 Compose → CIO/SQLite 的云副本编辑/删除/清空/重新认证/明确恢复用例，新增图标选择远端重新加载断言。其夹具及报告与 account-ui 一样使用内部 files、非 root run-as、base64 和两端 SHA256；其他账号模式仍按各自脚本执行，不泛称已迁移。

2026-11-03 `attempt2` 图标 3/3（主要 instrumentation 17.571 秒，含冷进程 flow 35.14 秒，AVD 总 97.0 秒）及 `cloud-attempt1` 云副本 1/1（36.65 秒，flow 52.11 秒，AVD 总 125.28 秒）通过。两轮应用 APK 为 `6e95885d387454863cb3b082113ffa10f7b46fbd75ac264f104cb723a7ee1f9d`，测试 APK 为 `35dfb3f98017feb0cb8d16f0f4c660b84b32dcaf8e54683167cdfa6e00cd13ce`；非 root、系统健康、自有进程清理通过。图标资源图集不等于完整明暗 UI、TalkBack 或性能验收；云端流程只有一台 Android，应用锁关闭。后续本地回归与测试包修订单独记录，见 `../evidence/native-brands-2026-11-03/README.md`（外部历史证据目录）。

随后本地回归依次 12/15、14/15、14/15，均未验收。详情用例改为滚动后确认按钮可见；高级参数增加单击前/后状态及有界等待，不重试点击。最新测试包 `1c4e07a26b1c65315be1be221431d7f1e623d093d213df59b4febd6b267b1ae8` 的独立 `manual-transition` 2/2 与 force-stop 新进程通过（表单 34.047 秒、重开 3.725 秒、flow 61.3 秒、AVD 136.3 秒）；`local-transition` 仍在分组编辑的保存按钮可见性断言失败（instrumentation 232.317 秒、AVD 305.62 秒），未运行冷启动阶段。三轮失败均保留，系统健康/非 root/自有进程清理通过不代表业务通过。下一步应补实际窗口/语义/截图诊断，不能仅重复测试或删断言。


## 详情编辑的系统 IME 前置条件与原顺序回归

详情保存当前提供两种明确模式，见 [详情输入测试](android-detail-input.md)。`--suite local` 默认 settled：点击真实输入框、确认焦点和实际 IME 可见/窗口稳定，再替换文字、滚动并只点击一次可见且可用的保存按钮；JSON 记录前置条件，不代表整轮业务结果。`--suite groups --detail-input-mode immediate` 独立保留原来不等待 IME 的完整分组/搜索序列和冷启动。两模式没有隐藏键盘、清焦点、保存重试或业务断言删减，失败保留窗口/语义/截图诊断；immediate 并不保证触发某个特定 IME 动画时刻。

2026-11-03，原顺序仅加诊断的本地 15/15（instrumentation 217.96 秒、flow 229.36 秒、AVD 291.91 秒）通过，说明此前失败有间歇性，不能据此宣称修复。最终两模式测试包 3cf24f2fa2b4306374b83c6afa742dda13c377de15cb12b9f32870e13ed58ed0 的 settled 本地 15/15（162.566 秒、174.78 秒、234.61 秒）和 immediate 分组 1/1（37.865 秒、55.36 秒、124.94 秒）与各自冷启动均通过。生产 APK 6e95885d387454863cb3b082113ffa10f7b46fbd75ac264f104cb723a7ee1f9d 未改，本轮只重建测试，未新跑 JVM/lint。

三轮 UID 2000、当前系统健康、自有模拟器/私有 ADB 清理通过；21 个构建快照与 24 个设备文件摘要核对。API 30 CI 新增必需 immediate 分组步骤，远端未运行。历史失败原包和断言继续保留，唯一原因仍未确定；不把新普通输入前置条件当作所有待展开 IME、真机或完整视觉矩阵通过。详见 evidence/detail-viewport-2026-11-03。


## 两独立 Android 的恢复与冷启动同步

2026-11-03，真实 CIO/SQLite/SMTP 后端保持同一进程，A/B 独立 AVD 与 Keystore 交替冷启动，连续五阶段 5/5 通过，总 452.02 秒。实际 UI 完成 A 上传、B 邮箱认证但不可解密/错误密码拒绝/恢复钥解密与编辑回传、A 接收编辑并删除、B 接收删除，以及清空 B 后密码恢复。两端身份及密钥封装隔离、重开保持/新库改变、原令牌 ID 和参数、删除不复活均验证。

应用 APK 6e95885d387454863cb3b082113ffa10f7b46fbd75ac264f104cb723a7ee1f9d；测试 APK 239055607824c8a57b0c15aa5243325a60098f721261de38d8b652ad96bfa4e9。五阶段 UID 2000、当前系统健康、reverse/自有进程清理通过，11 份设备产物摘要匹配，六张截图已查看。详见 [双设备运行方式](android-two-device.md) 和 `../evidence/two-android-api30-2026-11-03/README.md`（外部历史证据目录）。

前轮分别有保存按钮不可见、受保护弹框截图和最后阶段输入传输失败，均保留。测试补实际 IME/视口准备、导航到达检查、弹框创建前的公开夹具截图范围、内部文件传输/错误回执。15 次独立合成字节传输通过，但未复现第三轮错误，不宣称唯一根因已修复。应用锁关闭；该结果不覆盖同时在线、在途强杀、系统锁组合、双设备备份文件、高版本/真机或外部邮件/TLS。CI 配置 API 30/35 必需矩阵，未远端执行。


## 宽度、字号与主题的真实原生页面

`--suite layout` 运行 [原生布局矩阵](android-layout.md)：360/390/412dp、浅深色、1.0/2.0 字号共 12 项，实际 Android 系统配置与正式 MainActivity，使用正式 ViewModel/加密库建立公开夹具。不是手动录入或后端 E2E 替代物。检查逐行文字/完整字符/节点边界、长账号/8 位/最长周期、详情按钮等宽等高、固定搜索、设置末项可达、分组和导航 Tab/Selected/48dp 语义；人工 TalkBack 另行验收。

2026-11-03 正式 APK 35f860f4a27544d342beda5d6232082590653d96f526ff807b641bb74e85e623，最终测试 APK d435a6cc385431c19af5d56db4a5a67565264f1b9fd3105748ceae15a5b44902：矩阵 12/12（flow 267.44 秒、AVD 331.89 秒）及独立本地 15/15（instrumentation 187.14 秒、flow 200.23 秒、AVD 275.77 秒）与 cold start 通过。UID 2000/系统健康/自有进程清理通过，矩阵恢复原配置。App UT 33/33，lint 0 错误/16 警告；测试检查器修订后仅重建测试，不算 JVM/lint 再跑。证据见 evidence/ui-layout-2026-11-03；前轮失败和检查器误报记录保留。

同版只验证上述范围；上一里程碑双 Android 后端 E2E 属于当时的 APK，未把它自动标记为本版重跑。完整全部页面、横屏/短屏、键盘、高版本/真机、1000 条性能与人工无障碍仍需完成。


## 2026-11-19 API 37 点击前提（当前候选，实际复验待执行）

API 37 的既有失败记录保留：一次 Backup 首页导航后等待 20 秒仍停在设置页，另一次 Local 首次保存后未出现首页。事后状态不能证明旧触点坐标，也不能证明具体产品根因。Compose 1.12.1 的标准触摸点击直接派发到目标 ViewRoot；它使用测试时钟并在派发时推进时钟，不把此路径描述成系统 InputDispatcher 的事件注入，也没有本轮“未来事件丢弃”的确认依据。

当前测试候选仅给 Local 首次保存和 Backup 的四次首页导航增加一个**新的、共用预算为 5 秒的点击前提**。实际主窗口焦点、无其他可聚焦自有窗口、预期 IME 阶段及裁剪触点几何须连续稳定 250 毫秒；保存按钮先等视口稳定，再调用一次原 performScrollTo，并在同一剩余预算内等待目标稳定。随后只执行一次原 performClick，不补点、不隐藏 IME、不改事件时间。现有首页 20 秒内容等待和业务/撤销原始期限保持，但不能笼统说全部测试没有新增等待。

IME 预期基于实际可编辑焦点、当前 IME 和受控 guest 设置；`--show-ime-with-hardware-keyboard` 只临时改变并恢复 guest 设置，不证明硬件键盘存在。固定名称的 physical-click 回执只记录实际就绪测量、scrollToCalls、clickAttempts 与 gestureInjectionReturned，不记录输入文本，也不把手势函数返回当成 App 回调或业务完成。重型逐阶段观察已从正常路径移除；原诊断运行仍留在独立证据目录，不用其通过结果证明修复成功。


## 2026-11-19 Release App 认证面板适配（当前候选）

API 37 的初始自有设备前提已到达未锁定状态（该次设备 PIN 输入为 0），随后真实 App 认证面板使用 SystemUI Compose 数字键盘，原 EditText 选择器失败；这不是 App 认证成功，也不代表初始设备 PIN 输入分支已实测。原失败和界面证据保留。

当前候选仅在 ReleaseAppLock／ReleaseBackup 共用 `AppCredentialSurface` 测试适配器。旧版唯一可见的 Settings／SystemUI EditText 分支保留；新分支必须在同一个 SystemUI compose_credential_view 内验证 Xallor 2FA 标识、源码允许的标题（解锁 Xallor／验证后导出备份）、唯一十个数字与 Enter／Cancel，并只点击容器内部的可点击按钮祖先。背景也含 Cancel，因此不使用全局 Cancel 选择器。未知、混合或不完整形状不输入公开 PIN。

认证仍可见的判断独立于完整键盘识别，覆盖旧编辑框和已知系统认证容器／标题；缺少 EditText 不能直接算面板关闭。错误 PIN 的原错误信息、敏感界面拒绝、两次取消、冷启动和 4／9 次成功 App PIN 校验保持；初始设备 Keyguard helper 与所有后续 start 不改。新增版本化回执仅记录界面模式、实际输入／Enter／取消动作数及可见性，不记录 PIN。纯 Python 校验只核对这些观察，不镜像 UI 检测逻辑；新驱动的原生正确／错误／取消及 backup 全流程仍须实际复验。
