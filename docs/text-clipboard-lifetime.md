# 文本剪贴板寿命与进程边界

本轮限定验收已完成，证据位于`evidence/text-clipboard-2026-11-11/`（跨日至2026-11-12完成）。原173def…包的有效基线已在API30复现：独立UID确认URI被复制，生产者force-stop后31秒仍可读取，生产者新PID返回前台后也未清除。前两次仅UI定位失败，与这个有效反例分别保留。当前候选5b2181…的五组设备回归均通过；不是完整目标验收。

## 产品可实现的保护

复制OTP、迁移URI及账号恢复密钥仍使用原30秒期限，并在写入前标记敏感。新ClipDescription携带非敏感归属提示、版本、时钟代和创建/截止elapsed时间；不把复制内容、验证码、种子或URI写到磁盘。app私有prefs只有随机owner及提交确认代。每次发布都强制改变确认代并同步检查commit，失败不发布、不显示复制成功，防止内存缓存被误当作已持久化。

启动/返回前台及窗口焦点获得时，检查可识别的当前项。未到期只恢复剩余时间，不重新给30秒；到期、已回退的elapsed或不兼容时钟代清理；非本应用提示或缺少归属时不碰。没有有效owner时先返回，不读取外来剪贴板描述。onDestroy取消旧协调器任务，定时器只持applicationContext；离开应用不立即清除，保留切到网站粘贴的正常用途。

BOOT_COUNT可用时作为时钟代；不可用时使用同进程不确定标识，跨进程无法确认连续性则尽力清理。这不是“检测到重启”的证据。QR图片仍由非导出provider在原硬期限拒绝读取，图片文件discard仍独立执行；文本寿命不能替代该provider保护。

## 真实平台限制

Android 10以后限制后台剪贴板访问，Android 13起系统另有自动清理；它们不构成本应用30秒精确保证。强制停止时应用不能继续执行定时器，Android 15还取消其PendingIntent。因此不新增alarm、服务或权限流程来伪装停止期间的执行。参见[官方剪贴板安全说明](https://developer.android.com/privacy-and-security/risks/secure-clipboard-handling)、[Android 15 stopped state](https://developer.android.com/about/versions/15/behavior-changes-all)。

进程被停止、后台访问被拒绝、用户未重新进入前台时，文本可能在30秒后继续由系统保留；本功能在重新取得前台访问机会后补清理。敏感标记只隐藏预览，不是读取权限或加密。第三方接收应用保存的副本、系统/输入法历史、旧版本缺少元数据的项、元数据被移除或仿造，都不能由此保证抹除或可靠识别。归属提示不是不可伪造的OS写入者证明。

## 验证方式

8项JVM策略测试覆盖原截止/剩余时间、其他项不动、时钟代/回退、坏版本/溢出、旧timer不清新副本，以及commit失败但内存已更新的重试路径。独立self-instrumented接收包有真实前台焦点，在主应用真实UI复制后读取公开夹具，跨producer force-stop/新PID和同进程后台返回验证；报告只存时间/PID/布尔，不记录内容。先要求URI仍在才能归因返回清理，清理也只碰测试自身label+内容。

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :device-tests:assembleDebug :app:testDebugUnitTest :app:lintDebug --no-parallel --max-workers=1
python scripts/android_emulator_tests.py --avd xallor_regression_diag --suite clipboard-process --gpu host --memory 2048 --cores 4 --reset-test-data --output evidence/local/text-clipboard
```

最终同包结果如下；不是后台/停止期间的准时清除、真机/全部版本、当前release或全T05/安全认证。

| 套件 | 实际通过范围 | flow / 包含启动清理的总秒数 |
|---|---|---|
| final-local | 17业务、1诊断隐私检查及force-stop冷启动；实际OTP/URI/PNG与解码相等 | 166.06 / 219.44 |
| final-qr-expiry | 3阶段：provider夹具、独立UID跨实际进程终止后原期限拒绝/只读/权限、启动清理 | 47.84 / 104.55 |
| final-auth | 1项真实PIN/Keystore生命周期、扫码权限返回及导出再认证/SAF返回 | 90.23 / 137.69 |
| final-account-ui | 真实UI注册/密码和本地SMTP码/恢复密钥复制、冷进程恢复；2业务阶段+2生命周期边界 | 50.91 / 102.36 |
| final-clipboard-process | 1公开夹具准备+2独立UID驱动，实际31.006/31.015秒仍保留，返回才清理；death为新PID、background为相同PID；外来替换均保留 | 106.59 / 154.88 |

所有套件的实际APK SHA-256相同：产品`5b21812588446b493529e9d25ae20cd32ba688bcedd4d9e5c3c0787c7ad45333`，App测试`0b0179f097cac0e25798821786ea3be8eb4c1b6c60f8150acb465e1764a2ecad`；独立驱动`8b9343c68814b8a75415d4333624e40735a84efaf6fc8fc77011b2d07815e532`。五次系统健康、AVD/私有ADB清理通过；账号harness/reverse及临时PIN均清理，宿主剪贴板共享保持原true且未写注册表。各套件分层记账，不把夹具、诊断或生命周期边界混称业务E2E。

## QR复制回归与线程边界

加入协调器后，首次完整本地回归为16/17，QR图片复制没有成功提示。独立单项复现的错误提示及屏幕内控件位置排除了本次点击未命中的解释；随后仅记录异常类型、Looper布尔值和代码位置，实际得到`IllegalStateException / main=false / SensitiveClipboard.publish:26`，没有记录异常正文、URI或密钥。全部失败回执保留，不能计为通过。

独立窗口核对了实际Compose UI Test 1.9.4的官方源码：测试规则默认UnconfinedTestDispatcher，rememberCoroutineScope继承它；IO返回恢复原上下文，不保证真实主线程。这是本次设备异常的原因，不代表正式运行中每次IO都留在后台线程。修复在平台发布边界显式使用`Dispatchers.Main.immediate`，保留协调器的主线程检查、IO生成、发布失败discard、原30秒期限和真实PNG解码断言。依赖源码与审查快照随证据保留；审查本身没有运行设备或构建，也不是整体安全认证。

构建与lint通过（0错误、18警告；新增一项建议改用SharedPreferences KTX，当前显式commit用于确认持久写入）。App65项报告及8项寿命策略用例无失败。工程75项包含设备回执传输摘要、缺失/错误边界、失败清理、缺字段和真假字符串拒绝测试；CI经actionlint检查，未远端执行。
