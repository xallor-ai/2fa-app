# 关于应用、联系与社区

实现位于 `app/.../about`，由 `AboutScreen` 展示，`AboutAndroid` 处理 Android 剪贴板/Intent/图片，`AboutConfiguration` 解析随包配置并决定商店回退顺序。主页面只负责导航，不再拼接未经确认的商店包名。

## 当前行为

- 版本直接读取 `BuildConfig.VERSION_NAME`，版本行不可点击；不带“UI 原型”或目标平台。
- 联系作者使用单一弹框表面、轻量邮件图标、可选中邮箱、旁侧复制按钮和唯一全宽“发送邮件”主操作。复制成功原位显示“已复制邮箱”，预留反馈高度。公开邮箱 `support@xallor.com` 不作为敏感 OTP 写剪贴板，也不沿用 OTP 的 30 秒自动清理。
- 邮件使用 `ACTION_SENDTO` 和 `mailto:support@xallor.com`，不预填令牌、账户数据、正文或附件，不自动发送。由系统选择默认邮件处理程序；缺少客户端时显示内联错误，仍可复制邮箱。遵循 [Android 邮件 Intent 文档](https://developer.android.com/guide/components/intents-common#Email)。
- 加入社区使用弹框。目前微信群与抖音均待配置，禁用点击，不跳到平台首页冒充官方社区。配置后网页链接通过系统打开；群二维码只读取随包 PNG，不在打开页面时联网下载。
- 弹框支持关闭按钮、系统返回及点击外部关闭；Activity 重建返回主页面，不残留旧弹框。系统应用锁的外部跳转组合仍需独立设备验收。

## 商店评价

固定评价入口遵循已确认的 v0.28 交接规则：打开真实配置的商店页面。Google 明确建议固定按钮跳转商店，因为 In-App Review 受配额限制，无法保证每次展示，见 [官方说明](https://developer.android.com/guide/playcore/in-app-review#quotas)。当前没有已确认上架地址，配置为 `null`，点击提示“应用尚未上架，暂无法评价”，不生成虚假评分弹框或宣称评价成功。

提供真实上架资料后，先尝试配置的 `market://details?id=...`（可指定渠道包名），无处理程序或系统拒绝时回退到明确配置的 HTTPS 页面；两者都失败时内联提示。其他渠道专用评分 SDK、真实商店评价展示和提交仍需该渠道环境验证，此模块不假定 Android 有统一评分接口。

## 配置契约

文件：`app/src/main/assets/about/channels.json`。版本 1，最大 16 KiB，无远程配置拉取。未知字段/版本、重复 ID、无效类型组合、非 HTTPS/带用户凭据/非标准端口链接及资源路径穿越均拒绝。运行时异常回退到待配置状态，不打开未知目标；设备测试另外严格解析真实随包文件，防止把坏配置误认为正常配置。

`review` 为 `null` 或含 `applicationId`、`webUrl`、`storePackage` 的对象。前两项为真实上架包名与 HTTPS 页面，`storePackage` 可为 `null`。不默认用 debug 包名或猜测商店地址。

`communities` 最多 12 项，每项完整包含：

| 字段 | 规则 |
|---|---|
| `id` | 唯一小写字母/数字/短横线，最多 32 字符 |
| `title` | 展示名称，1–40 字符，无控制字符 |
| `kind` | `link` 或 `qr` |
| `link` | `link` 项的真实 HTTPS 地址；未配置为 `null` |
| `qrAsset` | `qr` 项的随包图片名，例如 `community-wechat.png`；未配置为 `null` |

二维码文件放在同一 `assets/about` 目录，只允许固定命名 PNG、压缩大小不超过 1 MiB、宽高各 21–2048 像素。先读尺寸再解码；不存在、无效或超限显示“二维码暂不可用”。这项技术校验不证明二维码对应的群真实、仍有效或能成功加入，实际资料必须另外确认。不同类型不能同时配置链接和图片。

## 验证边界

`AboutConfigurationTest` 验证纯配置与商店回退决策；回退测试的 launcher 是受控边界，不是 Android 商店 E2E。`AboutAssetsTest` 在 Android 上运行真实 Bitmap 解码和超限拒绝，不冒充已配置的社区二维码。

`AboutFlowTest` 在 API 30 AOSP 专用设备检查实际页面、版本、弹框、公开邮箱剪贴板、未配置禁用状态、无邮件应用的真实错误以及 Activity 重建。邮件按钮另用 Instrumentation monitor 检查发出的 Intent 后移除拦截，再运行无处理程序路径；前者只是路由契约，未启动真实邮件客户端，也不发送邮件。

执行入口：

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
./gradlew.bat --stop
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite about --gpu swiftshader --memory 2048 --cores 4 --reset-test-data --output evidence/local/android-about
```

当前脚本要求 7 项设备测试（1 项关于页面 UI、多步骤；2 项图片适配器边界；1 项实际许可资源完整性；1 项触摸与待展开键盘导航；2 项社区图片保存测试），不加入原有 15 项本地套件。每次使用新的空证据目录。许可页面加入前的 5 项在 `evidence/about-app-2026-11-02/community-save-attempt1` 全部通过，并通过冷启动与系统健康门禁。真实邮件客户端、商店与社区加入需要外部环境/资料，不以 Mock 或截图替代。隐私与许可页面已接入，构建及设备证据单列于 `evidence/legal-pages-2026-11-02`；正式政策资料及完整发布验收仍未完成。

## 社区图片保存

配置的群二维码展示后提供“保存二维码”按钮，异步写入系统 `Pictures/Xallor` 相册；写入时禁用重复点击，成功原位显示“已保存到相册”，失败显示内联提示并允许重试。每次使用随机文件名，不覆盖已有图片。通过 `MediaStore` 先插入 pending 记录，完整 PNG 编码并关闭流后才发布；编码、关闭或发布失败尝试删除本次记录。进程被系统强杀时无法保证立即执行清理，未发布记录由系统 pending 生命周期管理，不声称强杀清理已验。

保存只用于随包公开社区图片，不用于令牌密钥二维码。应用最低 API 30，无需新增存储权限，正式窗口保护不变；遵循 [Android 媒体库文档](https://developer.android.com/training/data-storage/shared/media)。真实资料未提供前仍保持社区入口未配置，不生成虚假社交链接。

`CommunityImageSaveTest` 使用生产保存面板与真实 MediaStore，输入公开 `example.com` 测试二维码，验证拒绝写入后的重试、实际 PNG 读回与 QR 解码、文件发布状态、无存储权限和残留记录清理。写入中断和编码失败为明确注入的边界，不是磁盘写满或进程终止。独立测试面板不证明真实随包社区图片、微信识别或成功入群。

### 已核对的基础版本证据

`evidence/about-app-2026-11-02/about-final` 的 3 项设备测试、冷启动和系统健康通过；同一 APK 的 `local-final` 本地 15 项与冷启动通过，应用锁关闭。17 项 App JVM 与 lint 通过（0 错误、15 警告）。关于页、联系和社区三张最终布局图片已查看；联系截图未显示已复制状态，该状态以 UI 断言及真实剪贴板读回为证，不把截图当成复制成功证明。精确 APK 哈希和后续保存能力版本分开记录。
