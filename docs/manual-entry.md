# 手动添加令牌

默认表单保留服务名称、账号名称、密钥和保存操作。“高级参数”默认折叠，并显示当前算法/位数/周期；展开后使用应用内下拉菜单选择 SHA‑1/SHA‑256/SHA‑512、6/8 位，周期输入支持 1–86400 秒整数。“恢复默认参数”只重置算法/位数/周期为 SHA‑1/6/30，不清空账号与密钥。折叠不丢失选择。粘贴 URI 仍由 URI 自身携带参数，不混入手动表单的参数状态。

`core:import/ManualToken` 负责输入校验及创建令牌，返回的密钥由调用方拥有。不构造含密钥的中间 URI、不建立扫码来源、不触发首次平台资料关联。服务与账号去除首尾空白，保留合法 Unicode、加号及其他 URI 特殊字符；拒绝冒号、控制字符、超长名称及空账号。Base32 支持小写、标准 padding 及手动分组用的空格/Tab/换行；拒绝标点、零宽字符、非规范尾位和不支持的长度。错误只返回安全类别，不携带输入或异常原因。

`VaultViewModel.addManual` 与 URI 添加共用现有去重和原子写入路径，创建的密钥在完成/失败/取消时由既有 cleanup 关闭。手动表单草稿只使用 `remember`，不写 saved-instance state；UI 的不可变字符串不能承诺被主动擦除。保存后的正式条目走既有加密保险库。

验证分层：

- `ManualTokenTest`：默认兼容、分组小写密钥、Unicode/特殊字符 URI 往返、独立 RFC 向量、三算法与两位数、自定义周期、无效参数拒绝及错误脱敏。
- `ManualPersistenceTest`：六种算法/位数组合经真实加密文件提交、关闭重开、参数/ID 保留与 URI 导出。属于 JVM 文件集成，不是 Android Keystore 或 UI 验收。
- `ManualEntryFlowTest`：正式 Compose 表单选择、折叠/重置/非法周期、加密提交、Activity 重建与 URI 核对。须在设备实际运行后才计验收；仅编译不能替代。

菜单选择后的编辑准备通过一次真实点击重新激活仍有焦点的输入框，再观察键盘与窗口稳定；不直接调用系统 IME 显示接口。回执记录 `imeReactivationClicks`，此路径不声明菜单关闭后键盘会自动恢复。参数选择、保存及加密重开断言保持独立。

```powershell
. ./scripts/dev.ps1
./gradlew.bat --max-workers=2 --no-parallel :core:import:check :core:import:jacocoTestReport :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

完整本地设备回归由 `scripts/android-device-tests.py` 调用，包含这个用例；使用专用模拟器及显式 `--reset-test-data`，不要重置个人设备。实际执行状态与构建包哈希见阶段证据。


2026-11-02：API 30 AOSP 上 `ManualEntryFlowTest` 与独立 instrumentation 的 `ManualEntryResumeTest` 共 2 项通过；后者不重置数据，重新读取真实加密文件并核对 SHA512/8 位/45 秒、原始账号、RFC OTP 和 URI。宿主另执行 force-stop、冷启动及首页 XML 检查。截图已核对设备/本地 SHA256并目视检查，系统事件门禁通过。证据见 `evidence/android-api30-2026-11-02/manual-attempt9/`。此结论限定应用锁关闭的单设备流程，不覆盖所有算法的 UI 组合或完整本地回归。
