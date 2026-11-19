# Android 云端副本

账号详情中的“云端副本”是对已同步快照的独立管理入口。它读取真实服务端快照并按卡片列出服务、账号和分组；编辑只修改云端展示资料，保留原始账号标签、密钥、TOTP 参数和未知扩展。删除只删除选中的云端令牌，清空会执行带当前 generation/epoch/revision 的明确清云操作。

每次写入或清空先在 `noBackupFilesDir/cloud-actions/<account>_<vault>/` 生成加密、可重开的操作记录，再发送精确的 `operationId` 与 CAS 版本。只有匹配的服务端回执才会清除记录。操作记录使用独立的 `SyncJournalStore`，不会直接修改本地令牌库。

云端管理页暂缓后台调度，以免界面操作和后台请求竞争；离开页面后仍按已保存的账号同步开关继续。关闭同步时，手动编辑或删除只改变云端，本地不变；开启同步时，这些变更参加正常三方合并，包括删除传播。清空整份云端副本始终保留本地，并由服务端 generation/epoch 阻止旧设备自动回传，后续必须重新认证并明确确认重建。没有新增隐式暂停状态或第二个同步开关。

## 未确认请求与恢复同步

账号页发现加密待处理记录后显示“处理未确认的云端操作”，关闭账号同步也能发现。该记录未解决时暂停自动合并，避免后台读写覆盖用户正在处理的结果。云端页展示“重试原操作”和“放弃待确认操作”；有待处理操作时禁止新建编辑、删除或清空请求。

- 重试发送原 operationId、密文和 CAS 版本。若服务器已提交，使用同一回执完成本地确认；若仍未写入且新会话缺同步授权，`CloudWriteRetry` 只在同一版本、已启用且无需重建的云库上授权，最多再发一次原请求。网络错误、版本变化和重置都保留记录，不偷偷换编号、合并或重建。
- 放弃前说明它只清理本机待确认记录，不撤销服务器可能已经执行的修改。之后重新读取实际云端状态；同步开启时按正常规则合并。
- 清云或服务端重置后，账号页提供“恢复同步”。`ResetRecovery.preview` 先持久化本地门控，再显示明确确认入口。旧会话不能重建；完成密码或邮件身份验证仅恢复身份，新设备仍须密码或恢复密钥解包根钥。
- “确认恢复同步”重新核对展示的完整云版本和状态，授权后才提交本地重置确认，并开启账号同步。基线和旧自动队列在此时重置，本地令牌保留，随后正常合并/上传。任何过期预览或失败都不能当作成功。
- 即使服务器已接受 recreate、但本地确认前中断，持久化门控仍在；必须再次预览并明确确认。核心故障测试模拟该边界，不等同于 Android 进程终止 E2E。

## 验证

```powershell
. ./scripts/dev.ps1
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :server:deviceHarnessClasspath
./gradlew.bat --stop
python scripts/android-account-http-tests.py --serial emulator-5554 --cloud --reset-test-data --output evidence/local/android-cloud-copies
python scripts/android-account-http-tests.py --serial emulator-5554 --cloud-recovery --reset-test-data --output evidence/local/android-cloud-recovery
```

`--cloud` 使用真实 Compose 界面、生产 HTTP 客户端、CIO/SQLite 服务和加密暂存记录，覆盖列出、编辑、删除、清空、关闭同步时逐项保留本地、清空后开启同步进入重置、旧会话拒绝以及重新认证后明确重建。`--cloud-recovery` 是受控边界：在真实服务提交后故意省略本地回执，使用生产加密记录和实际界面验证重试、Activity 重建与明确放弃；还覆盖关闭同步后重新登录、发送尚未发出的原请求。它不模拟真实断网，不代表进程被终止。

执行结果以本阶段证据和验收矩阵为准；仅实现测试或构建成功不能视为设备通过。2026-11-11新增[双Android清云与旧会话专项](android-cloud-reset.md)已验证清空保留本地、两端旧会话真实代次拒绝、重新登录不隐式恢复及明确确认后的冲突合并；范围为API30/应用锁关闭。进程终止恢复、系统锁组合、公开 TLS 与物理设备仍需独立验收。

2026-11-02 本阶段两条设备流程和自动同步/冲突回归已通过，范围、测试包差异及原始失败记录见 `../evidence/android-cloud-recovery-2026-11-02/README.md`（外部历史证据目录）。
