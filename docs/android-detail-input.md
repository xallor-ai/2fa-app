# 详情编辑与系统键盘的设备测试

生产界面继续使用既定详情布局，保存和删除并列。2026-11-03 的图标扩展后，本地回归出现过保存后等待首页超时、滚动后保存按钮不可见；不能只靠一次成功重跑宣称问题已解决。

## 两种可复现路径

`DetailInputReadiness.kt` 为本地令牌、分组、备份三个详情编辑用例提供共享测试动作，未进入正式 APK。

- `settled`：实际点击账号输入框，确认焦点；观察 Android 根窗口的 IME 可见性、IME 底部高度、窗口和可见区域尺寸，连续稳定至少 250ms 后才输入。最多等待 10 秒，不在超时后继续。随后滚动到保存按钮，保留可见/可用断言，确认键盘仍显示，只点击一次保存。各用例仍检查原有保存结果、加密数据、分组及备份行为。
- `immediate`：保留之前的 UI 动作顺序，直接替换账号文字、滚动、断言可见并点击一次保存，不先等待或观察 IME。这个名称只描述操作顺序；没有证明 IME 在某个特定动画阶段，不能称为已覆盖所有待展开键盘边界。

两种模式均不强制隐藏键盘、不清除焦点、不重试保存、不调用业务保存回调代替点击。每次详情动作输出 `detail-input-local/groups/backup.json`，区分输入准备/点击与整轮业务验收，失败不会被结果文件转为成功。

`GroupSearchFlowTest` 在失败后记录窗口尺寸、IME 状态、按钮位置，以及间隔至少 500ms 的语义树和截图。仅对专用 debug 包的公开测试夹具暂时解除截图保护，之后恢复；不修改生产安全设置。诊断异常附加到原异常，不掩盖原失败。

## 命令和 CI

先构建 APK，停止本项目 Gradle daemon；每轮使用新的空输出目录，串行启动专用 AVD：

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
./gradlew.bat --stop
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite local --detail-input-mode settled --reset-test-data --output evidence/local/detail-settled
python scripts/android_emulator_tests.py --avd xallor_api30_aosp --suite groups --detail-input-mode immediate --reset-test-data --output evidence/local/detail-immediate
```

`groups` 独立运行完整分组/搜索用例并检查强制停止后首页恢复，不代替本地 15 项或独立进程数据库参数检查。API 30 CI 保留完整常规模式和独立 immediate 分组模式；后者没有 `continue-on-error`，失败不能算成功。CI 尚未远端执行。

## 证据边界

仅加失败诊断、保持原动作的 `diagnostic-local` 已经 15/15 与冷启动通过；生产 APK 与此前 14/15 的版本相同，说明原失败并非每次复现，不证明已修复。源码分析确认 Compose 会在视口缩小时追踪焦点，测试库 `performScrollTo()` 本身已有重复计算逻辑；这是排查线索，不是设备上的因果证明。

新两模式结果及精确 APK 身份见 `../evidence/detail-viewport-2026-11-03/README.md`（外部历史证据目录）。真实 IME 稳定后的常规路径、立即操作路径和所有 IME 动画/机型/无障碍边界是不同范围；未验证内容继续保留在验收矩阵中，不用等待逻辑抹去历史失败。

最终常规模式本地 15/15 和冷启动通过，三处 IME 稳定等待 254/256/283ms，点击时键盘仍显示，按钮处于实际可见窗口内。独立立即模式分组 1/1 和冷启动通过。两轮均使用测试 APK `3cf24f2fa2b4306374b83c6afa742dda13c377de15cb12b9f32870e13ed58ed0`；生产 APK 未变。三轮设备运行的非 root、系统健康和自有进程清理通过。仍不声称历史间歇性的唯一根因已确定。
