# 删除与持久化撤销

令牌直接删除，主页保留 10 秒撤销入口，没有新增确认页。撤销时间由 Android `elapsedRealtime` 与 `Settings.Global.BOOT_COUNT` 标识的启动周期共同决定；修改日历时间不延长窗口。同一次手机启动期间，Activity 重建或应用进程重启可使用剩余时间；手机重启结束窗口。若系统无法读取启动计数，回退为本次 ViewModel 会话的随机标识，无法确认相同会话时保守结束窗口。

## 原子状态

删除在同一份加密保险库事务中移除有效条目、追加删除标记并保存一个本地撤销快照。删除标记包含稳定 token ID、随机操作 ID 和事件时间，不包含种子。快照保留完整原条目和单调时钟起点，只有最近一次删除可撤销；连续删除会结束前一个窗口。旧按钮带操作 ID，不允许撤销新的删除。

事件时间只用于描述发生时间，不是撤销计时器，也不能替代将来同步协议中的服务器版本与并发校验。

撤销在期限内恢复原 ID、种子、参数、别名与图标，同时原子移除对应标记和快照。分组已不存在时恢复到未分组。如果用户已显式重新添加同一凭据，撤销不再制造重复条目，旧删除标记仍保留。

窗口到期后，UI 不再提供撤销。解锁期间定时清理内存快照并尝试持久化清理；读取后的首次维护及后续任意变更同样先处理过期快照。应用被终止或锁定时无法解密清理，密文快照可能保留到下次解锁维护。写失败保留原加密文件；不会声称磁盘种子已按秒擦除，也不保证闪存历史块的取证擦除。

删除历史最多 10,000 条，达到限额时拒绝继续写入，不静默丢弃标记。将来需在云端 epoch/确认策略下安全压缩；目前没有实现服务端确认或历史压缩。

## 备份与同步边界

导出的 `.xallor` 文件只包含当前有效令牌、分组和扩展，不导出删除快照或删除历史。显式恢复备份时保留本地删除历史；遇到已删除的旧 ID，恢复条目使用新 ID，表达一次新的添加行为，不复用旧身份。

同步不调用旧的单条 `readyDeletions` 辅助；`SyncProjection.fromLocal` 在撤销窗口内持有完整批次，避免只隐藏一个 tombstone 导致未标记的删除传播。同步、tombstone 传播与清云 epoch 有独立契约和验收。

## 验证入口

核心 UT 覆盖时间边界、墙上时钟变化、重启标识变化、旧按钮、连续删除、分组变化、重新添加、文件关闭重开、格式迁移和备份隔离。

`PersistentUndoFlowTest` 验证真实 UI 删除、Activity 重建后撤销、期限结束清理及再次重建不恢复。独立脚本另外执行两个 instrumentation 进程，中间 force-stop 应用，不改生产时钟或窗口长度；第二个进程核对不同 PID、恢复原 ID，超过真实期限会失败。

```powershell
. ./scripts/dev.ps1
./gradlew.bat -PcoreOnly check jacocoTestReport
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :device-tests:assembleDebug :app:lintDebug
./gradlew.bat --stop
python scripts/android-device-tests.py --serial emulator-5554 --reset-test-data
python scripts/android-undo-tests.py --serial emulator-5554 --reset-test-data
```

测试使用专用模拟器和公开种子；结果以对应报告为准，不以用例存在代替通过。

2026-11-02：核心报告 130 条通过；API 35 本地套件 12 条与冷启动、系统 PIN 套件 1 条、独立跨进程撤销 2 条均通过。三套使用相同 APK，证据见 `evidence/android-undo-2026-11-02.json`、`android-undo-auth-2026-11-02.json`、`android-undo-restart-2026-11-02.json`。这仍不包含开启应用锁时的撤销组合矩阵、实际手机重启/壁钟修改、物理设备和跨设备云端验证。

时钟依据：[SystemClock](https://developer.android.com/reference/android/os/SystemClock)、[Settings.Global.BOOT_COUNT](https://developer.android.com/reference/android/provider/Settings.Global#BOOT_COUNT)。
