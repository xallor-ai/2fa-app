# 敏感输入与 Android 输入法边界

目标是减少密码、恢复密钥、OTP 种子与含密钥 URI 被输入法作为普通文本预测、学习或提取的机会，保持已确认的界面、密码显隐、粘贴和正常编辑流程。此处不是“任何第三方输入法都无法看到输入内容”的承诺：输入法必然知道自己提交的字符，平台隐私标志也不能强制恶意输入法遵守。

## 范围与实现

| 输入内容 | 生产入口 | 行为 |
|---|---|---|
| 登录、注册、新密码、云端解锁密码和恢复密钥 | `AccountField` 的 secret 模式 | 显示和隐藏状态均使用敏感策略 |
| 邮箱验证码 | 登录/注册的验证码字段 | 敏感策略，保留数字键盘和 6 位限制 |
| 备份密码、确认密码、恢复密码 | `PasswordField` | 敏感策略，保留原遮罩和长度限制 |
| 手动 OTP 种子、otpauth URI | `AddTokenForm` 中两个明确标记的 `Field` | 内容继续可见，输入法仍收到密码类输入配置 |
| 搜索、服务/账号名称、昵称、邮箱等 | 其他 `Field`/`AccountField` | 不套用本策略，保留普通编辑行为 |

`SensitiveInput` 使用 Compose 官方 [InterceptPlatformTextInput](https://developer.android.com/reference/kotlin/androidx/compose/ui/platform/InterceptPlatformTextInput.composable)，在现有输入请求生成 `EditorInfo` 后施加策略，并包装原 `InputConnection`。当前依赖 Compose 1.9.4 的 legacy TextField 也经此平台会话路径；没有替换系统输入法或用产品内假键盘代替正常输入。

- 文本统一为密码 variation + no-suggestions；数字验证码为数字密码 variation，去除纠错、自动完成、自动大写等输入类型标志。界面是否遮罩由原 `VisualTransformation` 决定，和传给 IME 的配置分开。
- 保留原 IME action/navigation，并请求 `NO_PERSONALIZED_LEARNING`、`NO_FULLSCREEN` 和 `NO_EXTRACT_UI`。这些是平台请求，不是对输入法行为的强制证明，见 [EditorInfo](https://developer.android.com/reference/android/view/inputmethod/EditorInfo)。
- 清除初始周围文本；包装连接不返回光标前后、选中文本或 extracted text，拒绝纠错、补全和光标锚点订阅。API 31+ 周围文本、API 33+ 原子快照与新增光标订阅重载也显式封闭；这些版本分支需要分别取得运行证据。
- 普通提交、组合输入、选区操作、删除、批量编辑和关闭仍委托原连接。未声称第三方输入法、手写、硬件键盘、所有语言/无障碍路径均已兼容；需要后续设备矩阵。

## 验证方式

3 项 JVM 策略测试验证标志转换、数字输入和原 IME action 的保留。Android 连接测试使用真实 `BaseInputConnection`/`Editable`，检查读取/纠错不会穿透包装，并验证 Unicode 提交、选区、组合和退格。

`device-tests` APK 包含仅供专用模拟器使用的 `ProbeIme`，由 Android 通过 `BIND_INPUT_METHOD` 实际绑定，和应用 UID 不同。该输入法仅对 `com.xallor.app.debug` 工作，报告只保存配置整数、长度和时间，不保存文本。测试从实际输入法按钮发起读回、提交及退格，系统原输入法在 finally 恢复。普通搜索/服务名称作为正对照，必须确实读到公开测试文本，防止把失效连接误认为保护成功。

生产页面流程覆盖搜索、手动种子、URI、登录密码显隐、邮箱验证码及备份密码。单独组件用例覆盖恢复密钥和新密码字段；它们使用生产组件，不把组件测试称为已完成后端登录、账号恢复或改密 E2E。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :device-tests:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew.bat --stop
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite ime --reset-test-data --output evidence/local/sensitive-input
```

`--suite ime-flow --app-apk <历史 debug APK>` 仅运行真实页面流程，可用于缺口对照；失败不得算验收通过。全部使用明确重置的专用模拟器，不能对用户手机开启该测试输入法或清理数据。

## 当前状态

30 项 App JVM 与构建通过，lint 0 错误/15 警告。旧 APK 对照在手动种子上实际暴露完整测试文本并缺少隐私标志，按预期失败；修复后 API 30 专项 4/4 通过，包含 14 次实际 IME 采样。原输入法、非 root、系统健康和自有进程清理均验证。API 35 Google 镜像运行出现当前系统短信应用 ANR，生产页面用例丢失 Compose 层级，整体未通过，不接受其部分断言作为高版本验收。同一应用 APK 的本地 15/15 与冷启动恢复通过；账号测试文件改为私有路径并单独重建测试 APK 后，真实后端账号套件 4/4 通过，含注册/密码与邮件码登录/恢复/改密、进程恢复及两项生命周期边界。应用锁关闭，邮件由本地 SMTP 验证，不代表真实外部投递或云端同步。详见 `../evidence/sensitive-input-2026-11-03/README.md`（外部历史证据目录）。

另建官方 AOSP API 35 revision 2 专用设备，首次和后续一次冷启动均在 Xallor 安装前发生当前 SystemUI 启动 ANR，被健康门禁拒绝。这两轮应用测试数为零，自有模拟器/ADB 均已清理；不归因为应用缺陷，也不算高版本通过。完整日志/镜像元数据/原始与修正的 AVD 路径配置均已归档，后续需要稳定环境补验。
