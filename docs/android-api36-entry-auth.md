# Android 16 前台认证与正式构建验证

2026-11-14。此阶段新增完整 AOSP API36 revision 2 / extension 17 的隔离模拟器，不是 ATD。原 API35 Google APIs 的四轮失败与宿主 GPU P2 保留；新环境的结果不关闭它们。

## 已定位的问题

旧正式构建 `8a52374b…` 在 API36 的受保护备份导出及独立文件读取之后，从独立 UID 的文件探针回到 App 时，`onPostResume` 直接触发系统认证。实际系统日志顺序是 17:47:09.936 恢复、09.950 `Caller is not foreground`、09.951 获得 top-resumed。认证被系统立即拒绝，测试在原本应出现 PIN 的位置失败。原始证据 `evidence/api36-2026-11-14/api36-backup/` 保留。

`MainActivity` 现在将进入认证请求保留到 lifecycle RESUMED 且 Activity 获得 top-resumed。top 回调通过主线程队列重新检查条件，window-focus 与 post-resume 也会尝试；并非所有路径都延后一轮。请求在调用 unlock 前消费，避免认证窗口归属变化造成重复弹出。自有 Dialog 可以持有窗口焦点，因此没有强制要求主窗口焦点。原离开即锁定、取消行为及逐操作 Keystore 认证未改变。

四项纯门控测试覆盖归属先后次序、重复消费与离开后重新请求；debug/release 各 69 项通过。纯门控测试不替代系统认证、Dialog、旋转或快速离开验收。

## 测试环境与先决条件

镜像 `system-images;android-36;default;x86_64`，实际指纹 `Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys`。引擎 37.2.13，SwiftShader、4 核、540×1200、210dpi；请求 2048MiB 被引擎提升为 2560MiB，实际 guest MemTotal 2531840KiB。非 root adbd UID2000。没有禁用系统包、清理系统事件或放宽系统健康门禁。

默认配置连续四轮未满足“真实输入法窗口已打开”的原测试断言。输入服务的 shown 标志为 true，但 UIAutomation 中没有输入法窗口，设备 configuration 报告 QWERTY；不能仅据服务标志认定键盘可见。失败诊断只保存筛选后的布尔值、窗口类型/包名和配置，不保存编辑内容、原始输入服务转储或剪贴板。

新增显式 `--show-ime-with-hardware-keyboard` 测试选项，仅在自有模拟器设置系统偏好 `show_ime_with_hard_keyboard=1`。先落盘原值，最后恢复并即时读回原值；0、1、未设置与设置/恢复失败五项工程测试覆盖。默认模式保持原配置。原输入法可见断言与 5 秒期限保持，未用截图、服务标志或绕过断言替代实际窗口。每轮结果必须同时通过系统健康、PIN/锁屏状态、IME 即时读回、安装与自有进程清理。

**跨重启持久性尚未证明**：`final-api36-backup` 记录 original=0、结束即时读回0，但下一轮 `final-api36-lock` 捕获 original=1。之后各轮如实记录并保留1，没有假称恢复成0。SettingsProvider 异步持久化或模拟器停止可能有关，原因未确认，需独立诊断；当前结果只证明各轮即时读回，不能称跨冷启动配置恢复通过。所有选定业务测试的实际输入法窗口前置条件仍通过。

## 当前候选与失败保留

新 R8 临时签名 APK SHA256 `e07b6d9271b74732b3169cb2af5b1d7cb954d7ac6b7f51af9769b0a250d24e14`。严格依赖构建、debug/release 各 69 项及 lint 完成（0 errors / 18 warnings）；实际 APK 权限和 91 个组件 / 10 份许可证文本检查通过。临时测试密钥已删除，保留 546 个原始 payload entries，不是正式发布签名。未配置正式账号 origin。

首轮新包 `fixed-api36-backup` 完成受保护导出，但独立探针卡在系统 DocumentsUI 的 `1 selected / Select` 状态；没有获得 URI，也没执行到原失败的返回认证。该轮拒绝，外层 94.58 秒，健康/资源恢复通过。finally 的文件清理断言还覆盖了首个异常；此缺口已在测试驱动修正。

驱动现在只对系统 DocumentsUI、当前精确文件及 `1 selected` 状态下的 `action_menu_select` 确认，不把高亮视为获得授权；主异常保留，清理失败追加 suppressed。修改后驱动 SHA256 `0d96f3586a87c05ec96cb09a3ace4f0ebc4683983cb6588dedfd0931b61bb330`，产品 APK 不变。真实 URI、跨 UID 文件读取、独立 OpenSSL 解密及原 PIN 断言仍须通过。

## 最终定向回归

同一产品 `e07b6d92…` 的选定六项全部通过：

| 系统 / 路径 | 驱动 | native 秒 | 外层秒 |
|---|---|---:|---:|
| API30 备份/恢复，普通点选 | 5e98bd6e… | 84.612 | 137.69 |
| API36 备份/恢复，独立读取 Select | 5e98bd6e… | 84.406 | 133.66 |
| API36 应用锁 | 21ffd0e6… | 44.112 | 96.62 |
| API36 本地/跨 UID URI/PNG | 21ffd0e6… | 26.910 | 72.58 |
| API30 应用锁 | 5e98bd6e… | 42.935 | 86.53 |
| API30 本地/跨 UID URI/PNG | 5e98bd6e… | 27.460 | 66.47 |

六项外层共593.55秒、native共310.435秒，不含构建和其他尝试。两份驱动不同，结果逐项绑定，未声称最后驱动在API36重新执行了锁/复制两项。对应原前台失败路径的新包备份已在两系统通过；六项日志未出现 App 的 foreground fast-fail，不推广为所有竞态已关闭。

备份测试均9次真实系统PIN、三个不同PID；真实SAF导出、独立UID授权读取、OpenSSL scrypt/AES-GCM核对原账号/别名/组/图标与SHA512/8/45、删除撤销自然到期后冷缺失、错误密码/取消预览/重复拒绝、恢复冷OTP及完整URI通过。本轮成功文档均删除；没有读取生产私有文件或降低 FLAG_SECURE。锁测试包含错误/取消/前后台/冷PID及取消关闭后的持久保护；本地测试包含独立OTP、720px QR解码、只读接收、真实自动授权和删除撤销。

最终驱动 `5e98bd6e53b53577447c67f56a4fe42b85eae1bde8274e48cf63bea1fa944005` 的独立调用立即断言选择增量：API36必须1，API30普通tap必须0，后续恢复不能充数。21ff驱动此前在API36备份也通过1项，但该总计数不冒充局部覆盖。0d96驱动的早期通过亦独立保留。

第一轮强制长按的API30备份 `final-api30-backup` 被系统健康门禁拒绝：DocumentsUI closed-cursor `StaleDataException`，native43.18秒、外层93.53秒。崩溃发生在该测试路径，尚不能证明长按是唯一原因。改回普通tap收窄验收，不关闭该系统P2。失败轮未得到可校验URI、未清理其公开夹具，原报告的 fixtureDocumentRemoved=false 保留；另一个早期picker失败也有同类夹具残留，不进行目录清扫。

独立审查发现旧 finally 在名称校验失败后仍会删除 selected URI，存在误删其他文档的测试安全缺口；只读源审确认，并未实际制造误删。现仅在查询及本轮随机文件名校验成功后保存 ownedDocument，finally 仅清理此URI。原主异常保留，清理错误附 suppressed；后续两系统成功文档清理均通过。

阶段共19轮设备执行，12通过、7拒绝，原默认IME/foreground/picker/系统崩溃失败全部保留。`final-results.json` 的六项选择与 `allRuns` 区分，离线汇总核对JUnit、精确APK/driver摘要、健康、逐次选择、公开文件摘要与恢复记录；首汇总GBK读UTF8失败和首次错误aapt2工具路径日志也保留，不算原生失败或通过。工程脚本169项中168通过、1项因宿主不允许symlink跳过。

独立源审与终态证据审查均限定在实际读取范围，不是完整安全认证。完整源代码另冻结；没有冒充独立新机器重构建或远端CI成功。后端本阶段未改，沿用 `ff0efabe…` 分发包及其原51项测试范围。

## 范围

## 2026-11-16 高版本健康门禁复核

使用当前交付的9e5产品包和f89d驱动，创建新的 `xallor_current_api36` 并关闭硬件键盘/lid，按正式 `android_emulator_tests.py` 入口运行 release、应用锁和备份矩阵。三轮均在产品安装前被系统健康门禁拒绝：首轮记录 Phone 与 SystemUI ANR，第二轮记录 SystemUI 启动 ANR，第三轮使用既有 `xallor_api36_aosp_diag` 对照环境记录 SystemUI 与 Phone ANR。三轮均没有 Android 业务 instrumentation、没有安装产品或驱动，不能计作产品失败或通过；原始 `release-01`、`release-02`、`release-03` 目录保留。

本轮同时修复了测试工具的收尾证明边界：启动器退出后，`OwnedProcessTree` 按 PID+创建时间清理已观察的真实子进程；若跟踪器创建失败只清理原始 `Popen`，不宣称子进程已受控；新增只读宿主前后观察，仍可见模拟器、专用端口、未知进程或审计错误时报告强制失败，不对未知进程发信号。三项真实子进程回归、六项既有进程树回归和四项宿主审计回归通过，独立审查无阻断发现。这是测试基础设施治理，不改变产品功能或系统健康结论。

API36 首轮报告还暴露出一个真实环境收尾问题：启动器树退出后短时间内仍可见一个未被本轮观察树收录的 `emulator.exe`，因此新后验将该报告标为 `emulatorStopped=false`；随后只读轮询确认该进程自行消失，未按名称或未知PID终止。该范围不构成通用内核隔离证明。

由于同一 API36 系统镜像在三轮冷启动均未满足健康门禁，当前环境不足以继续验证产品锁/备份业务。更换健康高版本镜像或真机前，不应重复启动并把环境失败改写为 Android 功能结论。公网账号、真机、生物识别和物理相机仍未验收。

API30/36 的本地正式包、应用锁和独立备份是本阶段定向验收。IME偏好跨重启、API30 DocumentsUI长按路径崩溃、原API35与host GPU P2仍待诊断。完整 R8 网络/云恢复、更多系统/renderer/Provider、真机生物识别与物理相机、无障碍及性能仍独立待验。公网邮件按用户要求暂缓，账号注销列为后续功能。没有公开部署或发布商店。
