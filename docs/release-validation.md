# Android 发布构建与设备验证

## 当前维护候选（2026-11-19）

当前构建声明为 minSdk30、compileSdk37、targetSdk37。依赖/测试框架升级、发布清单网络配置、API37平台策略、API30/API37定向设备结果和失败保留边界统一见[依赖与目标平台升级](dependency-target-upgrade-2026-11-18.md)。下方历史段落保留原候选范围，不自动继承到当前APK；本轮仍未完成正式签名、商店发布、真机/生物识别、远端CI和公网SMTP验收。

R8备份最新补充：8a5237…未改产品/228ebf…独立驱动在API30 SwiftShader完成真实SAF/系统PIN/导出文件独立解密/删除冷缺失/恢复冷OTP及完整字段；host配置发生GL native crash，仍P2待解。不以软件通过替代host/真机，详见[备份专项](release-backup-validation.md)。

2026-11-12应用锁补充：原8a5237…产品未重建/未改，新3d2a8d…独立UID驱动在API30真实PIN/错误/取消/两次强停（三PID）/取消关闭保护后持久认证门禁通过；原OFF剪贴板迁移及冷启动同包回归通过。范围与失败/RL1修正见[应用锁专项](release-lock-validation.md)。不将其扩大为完整release网络/恢复、正式签名或高版本通过。

这是工程验证流程，不是商店发布流程。正式包的版本、服务地址、签名归属和上线验收另行确认；测试签名不得用于正式分发。

## 工具与依赖

- JDK 17、Gradle Wrapper 9.3.1（固定发行包 SHA-256）、AGP 9.1.1、Kotlin 2.2.21。
- compile SDK 37.0、build-tools 36.0.0；minSdk 30、targetSdk 37。target37迁移见[依赖与平台升级](dependency-target-upgrade-2026-11-18.md)，不继承下方历史包的设备验收。
- Android 使用 AGP 内置 Kotlin；可选资料扩展的源码目录登记到 `AndroidSourceSet.kotlin`。
- 共享网络模块依赖 `com.squareup.okhttp3:okhttp:5.5.1`。Gradle 为 Android 选择 `okhttp-android`，为 JVM 选择 `okhttp-jvm`。不能在 Android 固定 JVM 包，也不能用应用级广泛 `dontwarn` 掩盖 R8 平台错误。
- 官方兼容说明：[AGP 9.1.1](https://developer.android.com/build/releases/agp-9-1-0-release-notes)、[内置 Kotlin](https://developer.android.com/build/migrate-to-built-in-kotlin)。

Windows：`python scripts/bootstrap-tools.py`，随后 `. ./scripts/dev.ps1` 和 `./scripts/setup-android.ps1`。固定的 CLI 23 使用斜杠包名，真实文件存在才算 SDK 安装成功。Linux CI 通过 `python3 scripts/bootstrap-tools.py --android-cli-only` 获取固定工具包，再调用 `.tools/android-cli-23/cmdline-tools/bin/android --no-metrics --sdk="$ANDROID_HOME" sdk install ...`。CLI 启动器管理其官方运行时；不将启动器 ZIP 校验扩大为所有后续下载的离线证明。

## 构建和静态包检查

在上述环境下运行（Windows 使用 `gradlew.bat`）：

```text
./gradlew thirdPartyInventory :app:assembleDebug :app:assembleDebugAndroidTest :device-tests:assembleDebug :app:assembleRelease :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease
python scripts/audit-release-apk.py --apk app/build/outputs/apk/release/app-release-unsigned.apk --aapt2 <SDK>/build-tools/36.0.0/aapt2 --output evidence/local/release-apk.json
python scripts/verify-packaged-notices.py --apk app/build/outputs/apk/release/app-release-unsigned.apk --apk-variant release --output evidence/local/release-notices.json
```

Windows 的 aapt2 路径以 `.exe` 结尾。低内存宿主使用 `--max-workers=1 --no-parallel` 与受限 Gradle 堆；构建期间不同时启动模拟器。

项目显式设置`android.onlyEnableUnitTestForTheTestedBuildType=false`，使debug和release都生成单元测试任务；AGP9默认只为tested build type（通常debug）创建组件，参见[官方默认行为变更](https://developer.android.com/build/releases/agp-9-0-0-release-notes#behavior_changes)。release JVM测试仍然不是R8后的Android运行时验证，因此不能代替下面的独立UID设备用例。

工作流发布前另运行`python scripts/check-workflows.py --output evidence/local/workflow-lint`。它下载SHA256固定的[actionlint 1.7.7](https://github.com/rhysd/actionlint/releases/tag/v1.7.7)，只提取并校验Windows/Linux x86_64的单个可执行文件；检查所有工作流语法/表达式，不执行工作流中的shell或远端job。`workflow-lint.yml`作为独立工作流，使主验证文件本身格式错误时也有单独检查入口。未启用shellcheck/pyflakes，静态通过不代表SDK下载、shell命令或远端CI执行通过。

实际 APK 检查读取二进制 manifest：生产包名、非调试、非 testOnly、关闭自动备份和明文网络、不带调试网络覆盖/测试 provider、QR provider 私有且只允许显式授权、启动入口与额外导出组件权限。许可证检查必须匹配 **release** 运行时图，而非拿 debug 图替代。保留 APK、R8 mapping、日志和哈希；通过静态检查不代表运行时、安全审查或正式签名已经完成。

## 实际设备回归

```text
./gradlew --stop
python scripts/prepare-release-test.py --output evidence/local/release-signing
python scripts/android_emulator_tests.py --avd xallor_ci_api30 --suite release --show-ime-with-hardware-keyboard --app-apk evidence/local/release-signing/app-release-local-test.apk --gpu swiftshader --memory 2048 --cores 4 --reset-test-data --output evidence/local/release-device
```

使用预先创建的专用 `xallor_` AVD。签名脚本只处理独立副本，生成短期测试证书并删除临时私钥，逐条核对原始 APK 的所有 ZIP 内容未改变，再验证签名。它不获取任何正式签名材料。

独立 UID 的 UiAutomator 驱动操作正式界面：关闭应用锁、手动添加公开 RFC 种子、独立计算并核对当前 OTP、编辑别名、真实 force-stop 后由新进程恢复、删除和撤销。不能 `run-as` 正式包，不能写它的私有配置或调用调试夹具。若设备已装生产包，脚本拒绝覆盖；测试新装的生产包在结束时卸载。设备异常和清理失败都使结果无效。

启动通过 `am start -W` 等待系统回执，要求 `Status: ok`，分别保存首次和冷启动的回执、耗时及 PID；确认 force-stop 后进程已退出，再验证新进程里的账号和独立 OTP。页面内容仍保留 15 秒有界查找，不重试启动。系统启动耗时与功能恢复分开记录：功能通过不代表启动性能合格。历史第二轮首次绘制 27.595 秒、先于绘制发生的页面查找超时均保留，不能因新驱动通过而删除该性能问题。

这项测试的应用锁关闭，未覆盖网络、账号恢复、同步、系统认证、物理相机或完整性能。另跑 Android HTTP 平台策略套件 `--suite network`、完整本地套件 `--suite local` 和真实后端/HTTPS 回归；旧 JVM 包可作为平台策略测试的失败对照。所有范围单独记录，不能互相替代。

## 当前证据

`evidence/release-build-2026-11-03` 保存最初 R8 失败、Android AAR 要求 SDK 37 的失败、工具安装问题和迁移日志。最终构建/设备状态以该目录的新回执和全量验收矩阵为准；本文描述流程，不预先宣告成功。

包含后台展示计算的更新发布证据见`evidence/background-release-2026-11-03`：release51项UT、R8与lint、实际manifest/许可、临时签名副本及独立UID本地操作/新进程恢复均通过。它不扩展为发布网络/系统认证/真机或完整性能通过。工作流结构错误原文件与actionlint修复前后结果也保存在该目录；原仅YAML解析的“结构通过”结论范围不足，远端CI还未执行。


## 2026-11-12独立源码目录与当前R8候选

修复后681文件源码包bdcbfd…解压到第二个初始无输出目录，禁用Gradle构建/配置缓存：14个JVM模块361项、全部90%覆盖率门禁、后端distZip通过（9m43s）；App debug/release各65项、两种lint均0错误18警告、R8和独立UID驱动构建通过（12m04s），构建期间源文件未变。Python112项通过。首轮Windows长路径读取失败保留，修复没有跳过类或降低门禁。

当前R8 unsigned cceb5c…，临时测试签名c4879f…、驱动c01663…，API30非root独立UID本地界面1项通过（flow21.66s/总78.81s）：独立OTP、编辑、force-stop新PID2229→2322、删除撤销；app非debuggable、未读生产私有文件，测试安装/AVD/ADB清理完成。实际manifest、release91依赖/10许可正文及后端26依赖/14正文/邮件对应源码核对通过；临时私钥删除、546个原包内容条目不变。后端重新构建ZIP与历史89e4f2…字节一致。

新目录debug c3f0e6…的11个DEX条目与上一五组通过的f46142…不同，故不继承其设备五组为新包实跑。当前release只验本地且应用锁OFF；正式账号origin未配置，公网账号/邮件、系统认证/恢复完整release、高版本真机、正式签名和远端CI仍未完成。源码目录独立但复用同一宿主/JDK/SDK/依赖缓存/TEMP，位于原工作区之下，不能当新机或独立Git检出验证。详情及精确归档/证据见[独立源码验证](independent-source-build.md)和 `evidence/source-release-refresh-2026-11-12/`。


## 2026-11-12 R8二维码/URI真实接收补充

包含首次完整二维码修复的R8产品unsigned469dac…、临时签名8a5237…和独立驱动ba7c26…，API30非root实际界面1项首次通过（flow38.23秒、总102.36秒）。手动添加RFC公开种子、独立OTP、编辑别名、force-stop冷PID2237→2328、首次QR完整及删除撤销均通过。实际URI复制保留原始账号标签；驱动Activity获焦点后读取，解析完整issuer/secret/algorithm/digits/period。真实图片复制后由系统自动授予URI读取权限（无手动grant、无debug夹具），不同UID10132/10133通过ContentResolver打开720px PNG并解码为同一URI；WRITE权限和写入被拒绝。读取发生在点击后1531ms，成功路径仅匹配本次URI才清剪贴板；测试安装、自有AVD/ADB与健康检查通过。

这次扩展不是二维码原始Bitmap对照或run-as读保险库。生产provider受授权读取其私有缓存图片，是公开导出接口；记录中的privateAppFilesRead=false指未直接访问生产私有目录/保险库，不否认该合法provider读取。生产FLAG_SECURE保留，未截图生产秘密。初始完整尺寸通过实际UiAutomator可见边界核对；PNG内容通过真实接收的图片解码，二者分别验证，不声称PNG解码证明截图可见。

Release严格构建13m28成功、65项release JVM单测、lint0错误18警告、工程125项与workflow语法通过；真实manifest及91依赖/10份许可正文、546原ZIP条目签名前后不变/临时私钥删除均核对。正式运行图不变，ZXing3.5.3仅加入测试驱动，enabled/disabled两种driver锁相应更新。CI现有release入口自动要求proofVersion2，不把旧smoke记录继承为新传递验收。未远端执行。

不保证异常路径总能清理剪贴板；本轮release只验正常授权与原期限内读取，不继承debug的SIGKILL/到期保护为release实跑。应用锁通过UI关闭，正式账号origin未配置；用户暂缓公网账号/SMTP验收，暂无真机。未验完整release账号/恢复/系统认证、高版本、物理相机、生物识别/TalkBack和正式签名。此前c4879f…包保留为历史，新验证候选另目录，不改写旧包。证据 `evidence/release-transfer-2026-11-12/`。
