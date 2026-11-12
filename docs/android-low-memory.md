# Android 测试环境与较低内存配置

API 35 Google APIs 镜像在当前 Windows 主机出现过系统及应用启动 ANR。保留原日志与验收失败，不通过清除 events、忽略系统崩溃或仅选成功断言来标记通过。API 30 AOSP 是最低支持版本的另一条验证路径，不能替代较新版本、Google 迁移真机或双设备矩阵。

## 安装

优先通过官方 SDK Manager 安装 `system-images;android-30;default;x86_64`。现有本地目录使用项目 `.tools/android-sdk`。SDK 许可需要先由用户审核，脚本不自动接受新条款。

如果 SDK Manager 整体下载一直没有字节进展，先检查其真实进程和网络等待状态，确认并结束自己启动的操作后再换下载方式。`scripts/install-api30-image.py` 提供固定版本的官方 HTTPS 分段下载，支持保留已完成分段；不替换现有完整镜像。当前固定 API 30 AOSP x86_64 revision 11，官方清单大小 676379777 字节、SHA1 `5e4de3946d46f88856c35efcc4d797b381456347`。最终校验完整文件才提取；检查 ZIP 路径和符号链接，在项目目录暂存，保留被中断安装的元信息。不修改已有 AVD。

```powershell
. ./scripts/dev.ps1
python scripts/install-api30-image.py --workers 4 --catalog evidence/android-api30-2026-11-02/environment/official-image-catalog.xml
& .tools/android-cli/cmdline-tools/bin/sdkmanager.bat "--sdk_root=$env:ANDROID_HOME" --list_installed
```

下载脚本完成不等于 SDK 识别或模拟器能启动；必须分别查看 SDK 列表、创建独立的 `xallor_` 测试 AVD，并完成启动/设备验收。

本次官方 revision 11 压缩包内部 `source.properties` 仍写 revision 10。保留原文件；以校验过的官方清单生成 SDK 的 `package.xml`，并核对所有 16 个解压文件的大小和 ZIP CRC。SDK 最终识别为 revision 11。原始元数据、清单、校验回执及 SDK 输出均留在 `evidence/android-api30-2026-11-02/environment/`，不改原文件掩盖差异。

使用外置 cmdline-tools 创建 AVD 时，检查 `config.ini` 的 `image.sysdir.1`：本机工具按自身位置推导 SDK 根目录，生成了多余的 `android-sdk/` 前缀。本次仅将新建专用 AVD 的镜像路径改为经核验的绝对路径，原配置留档；未修改既有 API 35 AVD。

## 运行已有构建

`scripts/android_emulator_tests.py` 管理一台专用 AVD 的冷启动、诊断与退出。默认不接触个人设备，只允许 `xallor_` 名称，使用明确数据重置；启动前不允许端口已被占用。`local` 调用完整本地套件，`manual` 聚焦高级参数和真正 force-stop 冷恢复，`profile` 显式访问公开 GitHub 并启动本地测试后端。

```powershell
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite manual --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/local/api30-manual-attempt1
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite local --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/local/api30-local-attempt1
```

内存/核心数是请求配置；实际 API、系统指纹、内存、系统事件及测试 APK 哈希分别记录。输出目录必须为空，保留失败尝试。要求非 root adb，安装前/测试后/冷启动后检查 ANR 与 crash，最后退出前再检查系统事件。不会清空日志来制造健康结果。旧 `android-profile-tests.py` 保留为 profile 默认模式的兼容入口。

当前 emulator 37.2.13 将 `-memory 1024` 自动上调到 2048 MiB，日志有明确记录；不能把请求值称为实际内存节约。回执另记 `/proc/meminfo` 的 `guestMemTotalKiB`。

API 30 对 shell 读取 `Android/data` 有限制，实测 `run-as` 读取外部目录也被拒绝，且 `exec-out` 将权限错误混入标准输出并返回 0。此诊断留在 `storage-probe/`。本地套件和手动用例的截图/公开向量报告现保存在 debug 应用 `files/test-evidence` 内，通过 `shell -T run-as com.xallor.app.debug base64` 传输，再严格解码并核对设备端 SHA-256、退出码及 PNG 文件头。本机 shell 即使用 `-T` 直接输出二进制仍出现换行转换，失败原字节保存在 `manual-attempt5/`；不能直接删除 CR 字节来“修复”图片。保持 adb UID 2000，不启用 root，也不改变正式应用目录权限。后端/认证/跨进程撤销专用脚本尚使用原有外部产物路径，不将本次修改描述为这些脚本已兼容 API 30。

`manual` 先执行真实表单用例，再由宿主 force-stop/cold-start 核对首页，最后通过独立 instrumentation 进程重新读取保存的算法、位数、周期、原始账号和 RFC OTP/URI；该模式总计 2 个设备测试。`local` 仍为原 15 个本地测试和冷启动检查，末尾数据为备份恢复用例，不能复用手动参数恢复断言。

冷启动 UI 树写到 shell 自有 `/data/local/tmp`，记录每次 `uiautomator dump` 输出，文件生成且标签真实存在才通过。独立参数测试不会替代此检查。

启动观察遵守固定 240 秒总期限。单次 `getprop sys.boot_completed` 查询超时只记入 `boot-observations.log`，继续观察同一模拟器；不据此认定进程退出、不重新启动，也不重置总期限。`scripts/tests/test_android_boot.py` 覆盖瞬时查询超时后成功、累计超时不延长期限、进程明确退出立即失败，3 项宿主单元测试通过并加入 CI 核心任务。

真实表单和保存后的等待以可交互页面为条件。`HomeReadiness` 同时要求首页搜索框与非输入框的目标账号，避免把尚未关闭的表单草稿当成保存成功。截图取消 FLAG_SECURE 后另等待合成器实际帧，最多 20 次采集、间隔 150 毫秒；所有使用此辅助方法的测试采用浅色主题，必须成功解码且中心像素非黑。截图门禁不替代功能断言和目视检查。

包装脚本通过 `android_adb.IsolatedAdb` 为每轮创建随机本地端口的 ADB 服务，子进程继承该连接；结束时只终止自己启动的服务进程，记录端口、PID 与退出状态。未使用 `-a`，服务仅监听回环地址。它不重启用户的 5037 服务，也不自动重发可能已经执行的 instrumentation。Windows ADB 不接受 `-L tcp:主机:端口`，此处使用已经实测的 `-L tcp:端口`。独立服务不构成主机负载或系统 ANR 已根治的保证。

编译与模拟器尽量分开。资源紧张时可临时选择一个 JVM、单 worker：

```powershell
./gradlew.bat '-Dorg.gradle.jvmargs=-Xmx1024m -Dfile.encoding=UTF-8' '-Pkotlin.compiler.execution.strategy=in-process' --max-workers=1 --no-parallel :app:assembleDebugAndroidTest
./gradlew.bat --stop
```

PowerShell 下含点的 `-P` 参数需要完整引号，否则可能被拆成 Gradle 任务名。此配置不构成性能保证；执行记录、失败和当前验收状态以 evidence 为准。
